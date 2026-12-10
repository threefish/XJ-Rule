/**
 * Copyright 2025 threefish.
 * <p>
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 * <p>
 * http://www.apache.org/licenses/LICENSE-2.0
 */
package cn.xjbpm.rule.mcp.tool;

import cn.xjbpm.rule.constant.ToolNames;
import cn.xjbpm.rule.manager.DbConnectionPoolManager;
import cn.xjbpm.rule.mcp.converter.McpResponseConverter;
import cn.xjbpm.rule.properties.RuleDatasourceProperties;
import cn.xjbpm.rule.repository.entity.DbConnectionEntity;
import cn.xjbpm.rule.service.DbConnectionService;
import cn.xjbpm.rule.service.DbJdbcUrls;
import cn.xjbpm.rule.service.DbSchemaService;
import cn.xjbpm.rule.service.DbStatementGuard;
import cn.xjbpm.rule.service.UserContext;
import io.modelcontextprotocol.server.McpSyncServerExchange;
import io.modelcontextprotocol.spec.McpSchema;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.sql.Blob;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.sql.Statement;
import java.sql.Types;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * AI 直连数据库工具集。
 * <p>
 * 每次调用实时校验连接状态与操作开关；写/DDL 只允许单条语句，DDL 在审批层面强制人工确认。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class DbToolHandler {

    private static final int MAX_CELL_CHARS = 500;

    private static final int MAX_RESULT_CHARS = 50_000;

    private static final int MAX_AUDIT_SQL_CHARS = 500;

    private final DbConnectionService connectionService;

    private final DbSchemaService schemaService;

    private final DbConnectionPoolManager poolManager;

    private final RuleDatasourceProperties properties;

    /**
     * 列出当前用户可访问且已启用的数据源；不回传 URL、账号、密码
     */
    public McpSchema.CallToolResult listConnections(McpSyncServerExchange exchange, Map<String, Object> args) {
        try {
            List<DbConnectionEntity> connections = connectionService.listForTool();
            List<Map<String, Object>> items = new ArrayList<>(connections.size());
            for (DbConnectionEntity connection : connections) {
                Map<String, Object> item = new LinkedHashMap<>();
                item.put("name", connection.getName());
                item.put("type", connection.getDbType().getLabel());
                item.put("target", safeTarget(connection));
                item.put("read", Boolean.TRUE.equals(connection.getAllowRead()));
                item.put("write", Boolean.TRUE.equals(connection.getAllowWrite()));
                item.put("ddl", Boolean.TRUE.equals(connection.getAllowDdl()));
                item.put("remark", connection.getRemark() == null ? "" : connection.getRemark());
                items.add(item);
            }
            Map<String, Object> result = new LinkedHashMap<>();
            result.put("total", items.size());
            result.put("items", items);
            return McpResponseConverter.success(result);
        } catch (Exception e) {
            return McpResponseConverter.error(e);
        }
    }

    public McpSchema.CallToolResult listTables(McpSyncServerExchange exchange, Map<String, Object> args) {
        try {
            String connectionName = McpResponseConverter.getStringParam(args, "connection");
            DbConnectionEntity connection = requireReadable(connectionName);
            String keyword = McpResponseConverter.getStringParam(args, "keyword");
            int limit = Math.min(resolveRows(connection, args), 200);

            DbSchemaService.TableList tableList = schemaService.listTables(connection, keyword, limit);
            List<Map<String, Object>> items = new ArrayList<>(tableList.tables().size());
            for (DbSchemaService.TableInfo table : tableList.tables()) {
                Map<String, Object> item = new LinkedHashMap<>();
                item.put("name", table.name());
                item.put("type", table.type());
                item.put("comment", table.remark() == null ? "" : table.remark());
                items.add(item);
            }
            Map<String, Object> result = new LinkedHashMap<>();
            result.put("connection", connection.getName());
            result.put("total", items.size());
            result.put("truncated", tableList.truncated());
            result.put("tables", items);
            log.debug("db tool 列出表: connection={}, keyword={}, total={}", connection.getName(), keyword, items.size());
            return McpResponseConverter.success(result);
        } catch (IllegalArgumentException e) {
            return McpResponseConverter.error(e.getMessage());
        } catch (Exception e) {
            return McpResponseConverter.error(e);
        }
    }

    public McpSchema.CallToolResult describeTable(McpSyncServerExchange exchange, Map<String, Object> args) {
        try {
            String connectionName = McpResponseConverter.getStringParam(args, "connection");
            DbConnectionEntity connection = requireReadable(connectionName);
            String table = McpResponseConverter.getStringParam(args, "table");

            DbSchemaService.TableDetail detail = schemaService.describeTable(connection, table);
            Map<String, Object> result = new LinkedHashMap<>();
            result.put("connection", connection.getName());
            result.put("name", detail.name());
            result.put("type", detail.type());
            result.put("comment", detail.remark() == null ? "" : detail.remark());
            result.put("columns", detail.columns());
            result.put("primaryKeys", detail.primaryKeys());
            result.put("indexes", detail.indexes());
            result.put("foreignKeys", detail.foreignKeys());
            if (!detail.warnings().isEmpty()) {
                result.put("warnings", detail.warnings());
            }
            log.debug("db tool 查看表结构: connection={}, table={}, columns={}",
                    connection.getName(), detail.name(), detail.columns().size());
            return McpResponseConverter.success(result);
        } catch (IllegalArgumentException e) {
            return McpResponseConverter.error(e.getMessage());
        } catch (Exception e) {
            return McpResponseConverter.error(e);
        }
    }

    public McpSchema.CallToolResult query(McpSyncServerExchange exchange, Map<String, Object> args) {
        try {
            String connectionName = McpResponseConverter.getStringParam(args, "connection");
            DbConnectionEntity connection = requireReadable(connectionName);
            String sql = DbStatementGuard.validateQuery(McpResponseConverter.getStringParam(args, "sql"));
            int rows = resolveRows(connection, args);
            int timeout = resolveTimeout(connection, args);

            long start = System.currentTimeMillis();
            Map<String, Object> page = poolManager.withStatement(connection, timeout, true,
                    (jdbcConnection, statement) -> executeQuery(statement, sql, rows));
            long elapsed = System.currentTimeMillis() - start;

            log.debug("db tool 查询: user={}, connection={}, rows={}, truncated={}, elapsed={}ms, sql={}",
                    UserContext.getUsername(), connection.getName(), page.get("rowCount"), page.get("truncated"),
                    elapsed, truncateForLog(sql));
            Map<String, Object> result = new LinkedHashMap<>();
            result.put("connection", connection.getName());
            result.putAll(page);
            result.put("elapsedMs", elapsed);
            return McpResponseConverter.success(result);
        } catch (IllegalArgumentException e) {
            return McpResponseConverter.error(e.getMessage());
        } catch (Exception e) {
            return McpResponseConverter.error(e);
        }
    }

    public McpSchema.CallToolResult executeWrite(McpSyncServerExchange exchange, Map<String, Object> args) {
        try {
            String connectionName = McpResponseConverter.getStringParam(args, "connection");
            DbConnectionEntity connection = connectionService.requireForTool(connectionName);
            connectionService.requireCapability(connection, DbConnectionService.DbOperation.WRITE);
            String sql = DbStatementGuard.validateWrite(McpResponseConverter.getStringParam(args, "sql"));
            int timeout = resolveTimeout(connection, args);

            long start = System.currentTimeMillis();
            Map<String, Object> outcome = poolManager.withStatement(connection, timeout, false,
                    (jdbcConnection, statement) -> executeUpdate(statement, sql));
            long elapsed = System.currentTimeMillis() - start;

            log.info("[DB-WRITE] user={}, connection={}, affected={}, elapsed={}ms, sql={}",
                    UserContext.getUsername(), connection.getName(), outcome.get("affectedRows"),
                    elapsed, truncateForLog(sql));
            Map<String, Object> result = new LinkedHashMap<>();
            result.put("connection", connection.getName());
            result.putAll(outcome);
            result.put("elapsedMs", elapsed);
            return McpResponseConverter.success(result);
        } catch (IllegalArgumentException e) {
            return McpResponseConverter.error(e.getMessage());
        } catch (Exception e) {
            return McpResponseConverter.error(e);
        }
    }

    public McpSchema.CallToolResult executeDdl(McpSyncServerExchange exchange, Map<String, Object> args) {
        try {
            String connectionName = McpResponseConverter.getStringParam(args, "connection");
            DbConnectionEntity connection = connectionService.requireForTool(connectionName);
            connectionService.requireCapability(connection, DbConnectionService.DbOperation.DDL);
            String sql = DbStatementGuard.validateDdl(McpResponseConverter.getStringParam(args, "sql"));
            int timeout = resolveTimeout(connection, args);

            long start = System.currentTimeMillis();
            Map<String, Object> outcome = poolManager.withStatement(connection, timeout, false,
                    (jdbcConnection, statement) -> {
                        Map<String, Object> map = new LinkedHashMap<>();
                        map.put("executed", statement.execute(sql));
                        map.put("updateCount", statement.getUpdateCount());
                        return map;
                    });
            long elapsed = System.currentTimeMillis() - start;

            log.info("[DB-DDL] user={}, connection={}, executed={}, elapsed={}ms, sql={}",
                    UserContext.getUsername(), connection.getName(), outcome.get("executed"),
                    elapsed, truncateForLog(sql));
            Map<String, Object> result = new LinkedHashMap<>();
            result.put("connection", connection.getName());
            result.putAll(outcome);
            result.put("elapsedMs", elapsed);
            return McpResponseConverter.success(result);
        } catch (IllegalArgumentException e) {
            return McpResponseConverter.error(e.getMessage());
        } catch (Exception e) {
            return McpResponseConverter.error(e);
        }
    }

    /**
     * 当前用户可见的 DB 工具：没有可用连接就不下发任何 DB 工具；未开启对应开关的操作也不下发。
     * 这里只影响工具列表，执行时仍会逐次校验开关。
     */
    public Set<String> visibleToolNames() {
        List<DbConnectionEntity> connections = connectionService.listForTool();
        Set<String> names = new HashSet<>();
        if (connections.isEmpty()) {
            return names;
        }
        names.add(ToolNames.LIST_DB_CONNECTIONS);
        if (connections.stream().anyMatch(c -> Boolean.TRUE.equals(c.getAllowRead()))) {
            names.add(ToolNames.LIST_DB_TABLES);
            names.add(ToolNames.DESCRIBE_DB_TABLE);
            names.add(ToolNames.QUERY_DB);
        }
        if (connections.stream().anyMatch(c -> Boolean.TRUE.equals(c.getAllowWrite()))) {
            names.add(ToolNames.EXECUTE_DB_WRITE);
        }
        if (connections.stream().anyMatch(c -> Boolean.TRUE.equals(c.getAllowDdl()))) {
            names.add(ToolNames.EXECUTE_DB_DDL);
        }
        return names;
    }

    private DbConnectionEntity requireReadable(String connectionName) {        DbConnectionEntity connection = connectionService.requireForTool(connectionName);
        connectionService.requireCapability(connection, DbConnectionService.DbOperation.READ);
        return connection;
    }

    private Map<String, Object> executeQuery(Statement statement, String sql, int maxRows) throws SQLException {
        statement.setMaxRows(maxRows);
        boolean hasResultSet = statement.execute(sql);
        if (!hasResultSet) {
            throw new IllegalArgumentException("查询语句没有返回结果集");
        }
        try (ResultSet resultSet = statement.getResultSet()) {
            return readResultSet(resultSet, maxRows);
        }
    }

    private Map<String, Object> executeUpdate(Statement statement, String sql) throws SQLException {
        Map<String, Object> outcome = new LinkedHashMap<>();
        int affected = statement.executeUpdate(sql, Statement.RETURN_GENERATED_KEYS);
        outcome.put("affectedRows", affected);
        List<Object> generatedKeys = new ArrayList<>();
        try (ResultSet keys = statement.getGeneratedKeys()) {
            if (keys != null) {
                while (keys.next() && generatedKeys.size() < 50) {
                    generatedKeys.add(keys.getObject(1));
                }
            }
        } catch (SQLException e) {
            log.debug("读取自增主键失败（忽略）: {}", e.getMessage());
        }
        if (!generatedKeys.isEmpty()) {
            outcome.put("generatedKeys", generatedKeys);
        }
        return outcome;
    }

    private Map<String, Object> readResultSet(ResultSet resultSet, int maxRows) throws SQLException {
        ResultSetMetaData metaData = resultSet.getMetaData();
        int columnCount = metaData.getColumnCount();
        List<String> columns = uniqueColumnLabels(metaData, columnCount);
        List<Map<String, Object>> rows = new ArrayList<>();
        boolean truncated = false;
        int charCount = 0;
        while (resultSet.next()) {
            if (rows.size() >= maxRows) {
                truncated = true;
                break;
            }
            Map<String, Object> row = new LinkedHashMap<>();
            for (int i = 1; i <= columnCount; i++) {
                Object value = readCell(resultSet, metaData, i);
                row.put(columns.get(i - 1), value);
                charCount += value == null ? 8 : estimateChars(value);
            }
            rows.add(row);
            if (charCount >= MAX_RESULT_CHARS) {
                truncated = true;
                break;
            }
        }
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("columns", columns);
        result.put("rows", rows);
        result.put("rowCount", rows.size());
        result.put("truncated", truncated);
        return result;
    }

    private static List<String> uniqueColumnLabels(ResultSetMetaData metaData, int columnCount) throws SQLException {
        List<String> columns = new ArrayList<>(columnCount);
        Set<String> used = new HashSet<>();
        for (int i = 1; i <= columnCount; i++) {
            String label = metaData.getColumnLabel(i);
            if (label == null || label.isBlank()) {
                label = metaData.getColumnName(i);
            }
            if (label == null || label.isBlank()) {
                label = "column_" + i;
            }
            String unique = label;
            int suffix = 2;
            while (!used.add(unique)) {
                unique = label + "_" + suffix++;
            }
            columns.add(unique);
        }
        return columns;
    }

    private static Object readCell(ResultSet resultSet, ResultSetMetaData metaData, int index) throws SQLException {
        int type = metaData.getColumnType(index);
        switch (type) {
            case Types.BLOB: {
                Blob blob = resultSet.getBlob(index);
                return blob == null ? null : "<binary " + blob.length() + " bytes>";
            }
            case Types.BINARY:
            case Types.VARBINARY:
            case Types.LONGVARBINARY:
            case Types.CLOB:
            case Types.NCLOB: {
                byte[] bytes = resultSet.getBytes(index);
                if (bytes == null) {
                    return null;
                }
                if (type == Types.CLOB || type == Types.NCLOB) {
                    return McpResponseConverter.truncate(new String(bytes, java.nio.charset.StandardCharsets.UTF_8),
                            MAX_CELL_CHARS);
                }
                return "<binary " + bytes.length + " bytes>";
            }
            default: {
                String value = resultSet.getString(index);
                if (value == null || resultSet.wasNull()) {
                    return null;
                }
                return McpResponseConverter.truncate(value, MAX_CELL_CHARS);
            }
        }
    }

    private static int estimateChars(Object value) {
        return value instanceof String text ? text.length() + 8 : 32;
    }

    private int resolveRows(DbConnectionEntity connection, Map<String, Object> args) {
        int configured = connection.getMaxRows() == null ? properties.getDefaultMaxRows() : connection.getMaxRows();
        int globalMax = Math.max(1, properties.getMaxRows());
        int requested = McpResponseConverter.getIntParam(args, "limit", configured);
        return Math.max(1, Math.min(Math.min(requested, configured), globalMax));
    }

    private int resolveTimeout(DbConnectionEntity connection, Map<String, Object> args) {
        int configured = connection.getQueryTimeoutSeconds() == null
                ? properties.getDefaultQueryTimeoutSeconds() : connection.getQueryTimeoutSeconds();
        int globalMax = Math.max(1, properties.getMaxQueryTimeoutSeconds());
        int requested = McpResponseConverter.getIntParam(args, "timeoutSeconds", configured);
        return Math.max(1, Math.min(Math.min(requested, configured), globalMax));
    }

    private static String safeTarget(DbConnectionEntity connection) {
        try {
            return DbJdbcUrls.target(connection.getJdbcUrl());
        } catch (Exception e) {
            return "";
        }
    }

    private static String truncateForLog(String sql) {
        return McpResponseConverter.truncate(sql, MAX_AUDIT_SQL_CHARS);
    }
}
