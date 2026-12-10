/**
 * Copyright 2025 threefish.
 * <p>
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 * <p>
 * http://www.apache.org/licenses/LICENSE-2.0
 */
package cn.xjbpm.rule.service;

import cn.xjbpm.rule.manager.DbConnectionPoolManager;
import cn.xjbpm.rule.repository.entity.DbConnectionEntity;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.sql.DatabaseMetaData;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;

/**
 * 数据源元数据读取。
 * <p>
 * 统一走 {@link DatabaseMetaData}，并在 URL 中强制 useInformationSchema=true，
 * 这样 MySQL 的表注释与字段注释才能出现在 REMARKS 里。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class DbSchemaService {

    private static final int MAX_TABLES = 200;

    private static final String[] TABLE_TYPES = {"TABLE", "VIEW"};

    private final DbConnectionPoolManager poolManager;

    public TableList listTables(DbConnectionEntity connection, String keyword, int limit) {
        int cap = Math.max(1, Math.min(limit, MAX_TABLES));
        String normalizedKeyword = keyword == null ? "" : keyword.trim().toLowerCase(Locale.ROOT);
        return poolManager.withConnection(connection, jdbcConnection -> {
            DatabaseMetaData metaData = jdbcConnection.getMetaData();
            String catalog = jdbcConnection.getCatalog();
            List<TableInfo> tables = new ArrayList<>();
            try (ResultSet resultSet = metaData.getTables(catalog, null, "%", TABLE_TYPES)) {
                while (resultSet.next()) {
                    String name = resultSet.getString("TABLE_NAME");
                    if (!normalizedKeyword.isEmpty()
                            && !name.toLowerCase(Locale.ROOT).contains(normalizedKeyword)) {
                        continue;
                    }
                    tables.add(new TableInfo(name, resultSet.getString("TABLE_TYPE"),
                            resultSet.getString("REMARKS")));
                }
            }
            tables.sort(Comparator.comparing(TableInfo::name, String.CASE_INSENSITIVE_ORDER));
            boolean truncated = tables.size() > cap;
            if (truncated) {
                tables = new ArrayList<>(tables.subList(0, cap));
            }
            return new TableList(tables, truncated);
        });
    }

    public TableDetail describeTable(DbConnectionEntity connection, String table) {
        if (table == null || table.isBlank()) {
            throw new IllegalArgumentException("缺少参数 table（表名）");
        }
        String tableName = table.trim();
        return poolManager.withConnection(connection, jdbcConnection -> {
            DatabaseMetaData metaData = jdbcConnection.getMetaData();
            String catalog = jdbcConnection.getCatalog();
            TableInfo tableInfo = findTable(metaData, catalog, tableName);
            if (tableInfo == null) {
                throw new IllegalArgumentException("表或视图不存在: " + tableName);
            }
            List<String> warnings = new ArrayList<>();
            List<String> primaryKeys = readPrimaryKeys(metaData, catalog, tableName, warnings);
            List<ColumnInfo> columns = readColumns(metaData, catalog, tableName, primaryKeys, warnings);
            List<IndexInfo> indexes = readIndexes(metaData, catalog, tableName, warnings);
            List<ForeignKeyInfo> foreignKeys = readForeignKeys(metaData, catalog, tableName, warnings);
            return new TableDetail(tableInfo.name(), tableInfo.type(), tableInfo.remark(),
                    columns, primaryKeys, indexes, foreignKeys, warnings);
        });
    }

    /**
     * 精确匹配表名：metadata 的 pattern 支持 %/_ 通配，这里转义后再逐行比对，避免把通配符带进来
     */
    private TableInfo findTable(DatabaseMetaData metaData, String catalog, String tableName) throws SQLException {
        String pattern = tableName.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_");
        try (ResultSet resultSet = metaData.getTables(catalog, null, pattern, TABLE_TYPES)) {
            while (resultSet.next()) {
                String name = resultSet.getString("TABLE_NAME");
                if (tableName.equalsIgnoreCase(name)) {
                    return new TableInfo(name, resultSet.getString("TABLE_TYPE"),
                            resultSet.getString("REMARKS"));
                }
            }
        }
        return null;
    }

    private List<String> readPrimaryKeys(DatabaseMetaData metaData, String catalog,
                                         String tableName, List<String> warnings) {
        Map<Short, String> ordered = new TreeMap<>();
        try (ResultSet resultSet = metaData.getPrimaryKeys(catalog, null, tableName)) {
            while (resultSet.next()) {
                ordered.put(resultSet.getShort("KEY_SEQ"), resultSet.getString("COLUMN_NAME"));
            }
        } catch (SQLException e) {
            warnings.add("读取主键失败: " + oneLine(e));
        }
        return new ArrayList<>(ordered.values());
    }

    private List<ColumnInfo> readColumns(DatabaseMetaData metaData, String catalog, String tableName,
                                         List<String> primaryKeys, List<String> warnings) {
        List<ColumnInfo> columns = new ArrayList<>();
        try (ResultSet resultSet = metaData.getColumns(catalog, null, tableName, "%")) {
            while (resultSet.next()) {
                String name = resultSet.getString("COLUMN_NAME");
                Integer size = nullableInt(resultSet, "COLUMN_SIZE");
                Integer decimals = nullableInt(resultSet, "DECIMAL_DIGITS");
                boolean nullable = resultSet.getInt("NULLABLE") == DatabaseMetaData.columnNullable;
                String autoIncrement = resultSet.getString("IS_AUTOINCREMENT");
                columns.add(new ColumnInfo(
                        name,
                        resultSet.getString("TYPE_NAME"),
                        size,
                        decimals,
                        nullable,
                        resultSet.getString("COLUMN_DEF"),
                        "YES".equalsIgnoreCase(autoIncrement),
                        resultSet.getString("REMARKS"),
                        primaryKeys.contains(name)));
            }
        } catch (SQLException e) {
            warnings.add("读取字段失败: " + oneLine(e));
        }
        return columns;
    }

    private List<IndexInfo> readIndexes(DatabaseMetaData metaData, String catalog,
                                        String tableName, List<String> warnings) {
        Map<String, Boolean> uniqueByName = new LinkedHashMap<>();
        Map<String, List<String>> columnsByName = new LinkedHashMap<>();
        try (ResultSet resultSet = metaData.getIndexInfo(catalog, null, tableName, false, false)) {
            while (resultSet.next()) {
                if (resultSet.getShort("TYPE") == DatabaseMetaData.tableIndexStatistic) {
                    continue;
                }
                String indexName = resultSet.getString("INDEX_NAME");
                String columnName = resultSet.getString("COLUMN_NAME");
                if (indexName == null || columnName == null) {
                    continue;
                }
                uniqueByName.putIfAbsent(indexName, !resultSet.getBoolean("NON_UNIQUE"));
                columnsByName.computeIfAbsent(indexName, key -> new ArrayList<>()).add(columnName);
            }
        } catch (SQLException e) {
            warnings.add("读取索引失败: " + oneLine(e));
        }
        List<IndexInfo> indexes = new ArrayList<>();
        uniqueByName.forEach((name, unique) ->
                indexes.add(new IndexInfo(name, unique, columnsByName.getOrDefault(name, List.of()))));
        return indexes;
    }

    private List<ForeignKeyInfo> readForeignKeys(DatabaseMetaData metaData, String catalog,
                                                 String tableName, List<String> warnings) {
        List<ForeignKeyInfo> foreignKeys = new ArrayList<>();
        try (ResultSet resultSet = metaData.getImportedKeys(catalog, null, tableName)) {
            while (resultSet.next()) {
                foreignKeys.add(new ForeignKeyInfo(
                        resultSet.getString("FK_NAME"),
                        resultSet.getString("FKCOLUMN_NAME"),
                        resultSet.getString("PKTABLE_NAME"),
                        resultSet.getString("PKCOLUMN_NAME")));
            }
        } catch (SQLException e) {
            warnings.add("读取外键失败: " + oneLine(e));
        }
        return foreignKeys;
    }

    private static Integer nullableInt(ResultSet resultSet, String column) throws SQLException {
        int value = resultSet.getInt(column);
        return resultSet.wasNull() ? null : value;
    }

    private static String oneLine(SQLException e) {
        String message = e.getMessage();
        if (message == null || message.isBlank()) {
            return e.getClass().getSimpleName();
        }
        return message.replaceAll("\\s+", " ").trim();
    }

    public record TableInfo(String name, String type, String remark) {
    }

    public record ColumnInfo(String name, String type, Integer size, Integer decimals, boolean nullable,
                             String defaultValue, boolean autoIncrement, String remark, boolean primaryKey) {
    }

    public record IndexInfo(String name, boolean unique, List<String> columns) {
    }

    public record ForeignKeyInfo(String name, String column, String referencedTable, String referencedColumn) {
    }

    public record TableDetail(String name, String type, String remark, List<ColumnInfo> columns,
                              List<String> primaryKeys, List<IndexInfo> indexes,
                              List<ForeignKeyInfo> foreignKeys, List<String> warnings) {
    }

    public record TableList(List<TableInfo> tables, boolean truncated) {
    }
}
