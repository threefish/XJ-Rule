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

import cn.xjbpm.rule.error.NotFoundException;
import cn.xjbpm.rule.manager.DbConnectionPoolManager;
import cn.xjbpm.rule.properties.RuleDatasourceProperties;
import cn.xjbpm.rule.repository.DbConnectionRepository;
import cn.xjbpm.rule.repository.entity.DbConnectionEntity;
import cn.xjbpm.rule.repository.enums.DbType;
import cn.xjbpm.rule.utils.FieldUtil;
import cn.xjbpm.rule.vo.DbConnectionVO;
import jakarta.persistence.criteria.Predicate;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;

/**
 * AI 直连数据源管理服务。
 * <p>
 * 权限开关在每次工具调用时重新读取实体，关闭后立即生效；连接池重建只标记失效，不中断在途语句。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class DbConnectionService {

    private static final int DEFAULT_TEST_TIMEOUT_SECONDS = 10;

    private final DbConnectionRepository dbConnectionRepository;
    private final DbConnectionPoolManager poolManager;
    private final RuleDatasourceProperties datasourceProperties;

    public enum DbOperation {
        READ("查询") {
            @Override
            public boolean allowed(DbConnectionEntity connection) {
                return Boolean.TRUE.equals(connection.getAllowRead());
            }
        },
        WRITE("写入") {
            @Override
            public boolean allowed(DbConnectionEntity connection) {
                return Boolean.TRUE.equals(connection.getAllowWrite());
            }
        },
        DDL("结构变更") {
            @Override
            public boolean allowed(DbConnectionEntity connection) {
                return Boolean.TRUE.equals(connection.getAllowDdl());
            }
        };

        private final String label;

        DbOperation(String label) {
            this.label = label;
        }

        public String getLabel() {
            return label;
        }

        public abstract boolean allowed(DbConnectionEntity connection);
    }

    public DbConnectionVO.Meta meta() {
        int maxRows = Math.max(1, datasourceProperties.getMaxRows());
        int defaultRows = Math.min(Math.max(1, datasourceProperties.getDefaultMaxRows()), maxRows);
        int maxTimeout = Math.max(1, datasourceProperties.getMaxQueryTimeoutSeconds());
        int defaultTimeout = Math.min(Math.max(1, datasourceProperties.getDefaultQueryTimeoutSeconds()), maxTimeout);
        return DbConnectionVO.meta(DbType.MYSQL, defaultRows, maxRows, defaultTimeout, maxTimeout);
    }

    public Page<DbConnectionEntity> findPage(DbConnectionVO.ListQuery query, Pageable pageable) {
        return dbConnectionRepository.findAll((root, cq, cb) -> {
            List<Predicate> predicates = new ArrayList<>();
            if (query != null) {
                if (StringUtils.hasText(query.getName())) {
                    predicates.add(cb.like(FieldUtil.field(root, DbConnectionEntity::getName),
                            "%" + query.getName().trim() + "%"));
                }
                if (StringUtils.hasText(query.getDbType())) {
                    predicates.add(cb.equal(FieldUtil.field(root, DbConnectionEntity::getDbType),
                            DbType.parse(query.getDbType())));
                }
                if (query.getEnabled() != null) {
                    predicates.add(cb.equal(FieldUtil.field(root, DbConnectionEntity::getEnabled), query.getEnabled()));
                }
            }
            return cb.and(predicates.toArray(new Predicate[0]));
        }, pageable);
    }

    public DbConnectionVO.Detail detail(Long id) {
        return DbConnectionVO.Detail.fromEntity(require(id));
    }

    public Long save(DbConnectionVO.Save request) {
        boolean isNew = request.getId() == null;
        DbConnectionEntity entity = isNew ? new DbConnectionEntity() : require(request.getId());

        String name = request.getName() == null ? "" : request.getName().trim();
        if (name.isEmpty()) {
            throw new IllegalArgumentException("连接名称不能为空");
        }
        if (name.length() > 100) {
            throw new IllegalArgumentException("连接名称不能超过 100 个字符");
        }
        boolean nameTaken = isNew
                ? dbConnectionRepository.existsByName(name)
                : dbConnectionRepository.existsByNameAndIdNot(name, entity.getId());
        if (nameTaken) {
            throw new IllegalArgumentException("连接名称已存在");
        }

        DbType type = DbType.parse(request.getDbType());
        String jdbcUrl = DbJdbcUrls.validateForSave(request.getJdbcUrl(), type);

        entity.setName(name);
        entity.setDbType(type);
        entity.setJdbcUrl(jdbcUrl);
        entity.setUsername(trimToNull(request.getUsername()));
        applyPassword(entity, request.getPassword(), isNew);

        if (request.getAllowRead() != null) {
            entity.setAllowRead(request.getAllowRead());
        }
        if (request.getAllowWrite() != null) {
            entity.setAllowWrite(request.getAllowWrite());
        }
        if (request.getAllowDdl() != null) {
            entity.setAllowDdl(request.getAllowDdl());
        }
        if (request.getAllowUserAccess() != null) {
            entity.setAllowUserAccess(request.getAllowUserAccess());
        }
        if (request.getEnabled() != null) {
            entity.setEnabled(request.getEnabled());
        }
        if (request.getRemark() != null && request.getRemark().length() > 255) {
            throw new IllegalArgumentException("备注不能超过 255 个字符");
        }
        entity.setRemark(trimToNull(request.getRemark()));

        int maxRows = clampRows(request.getMaxRows() == null && !isNew
                ? entity.getMaxRows() : request.getMaxRows());
        int timeout = clampTimeout(request.getQueryTimeoutSeconds() == null && !isNew
                ? entity.getQueryTimeoutSeconds() : request.getQueryTimeoutSeconds());
        entity.setMaxRows(maxRows);
        entity.setQueryTimeoutSeconds(timeout);

        dbConnectionRepository.save(entity);
        // 连接参数、权限或启停变化后都换新池；旧池有在途语句时会等其结束后再关
        poolManager.invalidate(entity.getId(), isNew ? "created" : "updated");
        log.info("保存数据源: id={}, name={}, type={}, read={}, write={}, ddl={}, userAccess={}, enabled={}, maxRows={}, timeout={}s",
                entity.getId(), entity.getName(), entity.getDbType(), entity.getAllowRead(),
                entity.getAllowWrite(), entity.getAllowDdl(), entity.getAllowUserAccess(),
                entity.getEnabled(), entity.getMaxRows(), entity.getQueryTimeoutSeconds());
        return entity.getId();
    }

    public void delete(Long id) {
        DbConnectionEntity entity = require(id);
        dbConnectionRepository.delete(entity);
        poolManager.invalidate(id, "deleted");
        log.info("删除数据源: id={}, name={}", id, entity.getName());
    }

    public void toggle(Long id, Boolean enabled) {
        DbConnectionEntity entity = require(id);
        entity.setEnabled(enabled == null || enabled);
        dbConnectionRepository.save(entity);
        poolManager.invalidate(id, entity.getEnabled() ? "enabled" : "disabled");
        log.info("切换数据源状态: id={}, name={}, enabled={}", id, entity.getName(), entity.getEnabled());
    }

    public void updatePermissions(DbConnectionVO.PermissionRequest request) {
        DbConnectionEntity entity = require(request.getId());
        if (request.getAllowRead() != null) {
            entity.setAllowRead(request.getAllowRead());
        }
        if (request.getAllowWrite() != null) {
            entity.setAllowWrite(request.getAllowWrite());
        }
        if (request.getAllowDdl() != null) {
            entity.setAllowDdl(request.getAllowDdl());
        }
        if (request.getAllowUserAccess() != null) {
            entity.setAllowUserAccess(request.getAllowUserAccess());
        }
        dbConnectionRepository.save(entity);
        log.info("更新数据源权限: id={}, name={}, read={}, write={}, ddl={}, userAccess={}",
                entity.getId(), entity.getName(), entity.getAllowRead(), entity.getAllowWrite(),
                entity.getAllowDdl(), entity.getAllowUserAccess());
    }

    public DbConnectionVO.TestResult test(DbConnectionVO.TestRequest request) {
        DbConnectionVO.TestResult result = new DbConnectionVO.TestResult();
        try {
            TestTarget target = resolveTestTarget(request);
            int timeout = Math.min(Math.max(1, datasourceProperties.getDefaultQueryTimeoutSeconds()),
                    DEFAULT_TEST_TIMEOUT_SECONDS);
            DbConnectionPoolManager.TestOutcome outcome =
                    poolManager.test(target.jdbcUrl(), target.username(), target.password(), target.dbType(), timeout);
            result.setSuccess(outcome.success());
            result.setMessage(outcome.message());
            result.setProductName(outcome.productName());
            result.setProductVersion(outcome.productVersion());
            result.setCatalog(outcome.catalog());
            result.setElapsedMs(outcome.elapsedMs());
            log.info("测试数据源连接: id={}, success={}, elapsed={}ms",
                    request.getId(), outcome.success(), outcome.elapsedMs());
        } catch (IllegalArgumentException e) {
            result.setSuccess(false);
            result.setMessage(e.getMessage());
        } catch (Exception e) {
            result.setSuccess(false);
            result.setMessage("连接测试失败: " + e.getMessage());
        }
        return result;
    }

    public DbConnectionVO.TestResult testExisting(Long id) {
        DbConnectionVO.TestRequest request = new DbConnectionVO.TestRequest();
        request.setId(id);
        return test(request);
    }

    /**
     * 当前用户可访问的已启用数据源，供 list_db_connections 使用
     */
    public List<DbConnectionEntity> listForTool() {
        UserContext.CurrentUser currentUser = UserContext.current();
        boolean admin = currentUser != null && currentUser.admin();
        return dbConnectionRepository.findByEnabledTrue().stream()
                .filter(connection -> admin || Boolean.TRUE.equals(connection.getAllowUserAccess()))
                .sorted(Comparator.comparing(DbConnectionEntity::getName, String.CASE_INSENSITIVE_ORDER))
                .toList();
    }

    /**
     * 指定用户是否存在任一可用数据源（已启用，且管理员或已对普通用户开放），用于决定是否下发 DB 工具。
     * <p>
     * 身份缺失按不可用处理：工具在无归属的线程上执行只会失败，不应提前暴露给模型。
     */
    public boolean anyAccessible(UserContext.CurrentUser user) {
        if (user == null) {
            return false;
        }
        return dbConnectionRepository.findByEnabledTrue().stream()
                .anyMatch(connection -> user.admin() || Boolean.TRUE.equals(connection.getAllowUserAccess()));
    }

    /**
     * 工具调用前的硬校验：连接存在、启用、且当前用户有权使用
     */
    public DbConnectionEntity requireForTool(String name) {        if (name == null || name.isBlank()) {
            throw new IllegalArgumentException("缺少参数 connection（数据源名称）");
        }
        DbConnectionEntity connection = dbConnectionRepository.findByName(name.trim())
                .orElseThrow(() -> new IllegalArgumentException("数据源不存在: " + name));
        if (!Boolean.TRUE.equals(connection.getEnabled())) {
            throw new IllegalArgumentException("数据源已停用: " + name);
        }
        if (!UserContext.isAdmin() && !Boolean.TRUE.equals(connection.getAllowUserAccess())) {
            throw new IllegalArgumentException("数据源未对普通用户开放: " + name);
        }
        return connection;
    }

    public void requireCapability(DbConnectionEntity connection, DbOperation operation) {
        if (!operation.allowed(connection)) {
            throw new IllegalArgumentException("数据源 " + connection.getName()
                    + " 未开启「" + operation.getLabel() + "」权限");
        }
    }

    /**
     * 当前用户是否存在任一可执行该操作的连接；用于收敛工具列表，执行前仍会逐次校验
     */
    public boolean anyUsable(DbOperation operation) {
        UserContext.CurrentUser currentUser = UserContext.current();
        boolean admin = currentUser != null && currentUser.admin();
        for (DbConnectionEntity connection : dbConnectionRepository.findByEnabledTrue()) {
            if (!admin && !Boolean.TRUE.equals(connection.getAllowUserAccess())) {
                continue;
            }
            if (operation.allowed(connection)) {
                return true;
            }
        }
        return false;
    }

    private DbConnectionEntity require(Long id) {
        if (id == null) {
            throw new IllegalArgumentException("缺少数据源 ID");
        }
        return dbConnectionRepository.findById(id)
                .orElseThrow(() -> NotFoundException.of("数据源"));
    }

    private TestTarget resolveTestTarget(DbConnectionVO.TestRequest request) {
        DbConnectionEntity entity = request.getId() == null ? null
                : dbConnectionRepository.findById(request.getId()).orElse(null);
        String jdbcUrl = StringUtils.hasText(request.getJdbcUrl()) ? request.getJdbcUrl()
                : entity == null ? null : entity.getJdbcUrl();
        if (!StringUtils.hasText(jdbcUrl)) {
            throw new IllegalArgumentException("请填写 JDBC URL");
        }
        DbType dbType = DbType.parse(StringUtils.hasText(request.getDbType()) ? request.getDbType()
                : entity == null ? null : entity.getDbType().name());
        String username = StringUtils.hasText(request.getUsername()) ? request.getUsername()
                : entity == null ? null : entity.getUsername();
        boolean passwordProvided = StringUtils.hasText(request.getPassword())
                && !DbConnectionVO.PASSWORD_SENTINEL.equals(request.getPassword());
        String password = passwordProvided ? request.getPassword() : entity == null ? null : entity.getPassword();
        DbJdbcUrls.validateForSave(jdbcUrl, dbType);
        return new TestTarget(jdbcUrl, username, password, dbType);
    }

    private void applyPassword(DbConnectionEntity entity, String password, boolean isNew) {
        boolean provided = StringUtils.hasText(password) && !DbConnectionVO.PASSWORD_SENTINEL.equals(password);
        if (provided) {
            entity.setPassword(password);
        } else if (isNew) {
            entity.setPassword(null);
        }
    }

    private int clampRows(Integer requested) {
        int max = Math.max(1, datasourceProperties.getMaxRows());
        int defaultRows = Math.min(Math.max(1, datasourceProperties.getDefaultMaxRows()), max);
        return clamp(requested == null ? defaultRows : requested, 1, max);
    }

    private int clampTimeout(Integer requested) {
        int max = Math.max(1, datasourceProperties.getMaxQueryTimeoutSeconds());
        int defaultTimeout = Math.min(Math.max(1, datasourceProperties.getDefaultQueryTimeoutSeconds()), max);
        return clamp(requested == null ? defaultTimeout : requested, 1, max);
    }

    private static int clamp(int value, int min, int max) {
        return Math.max(min, Math.min(max, value));
    }

    private static String trimToNull(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    private record TestTarget(String jdbcUrl, String username, String password, DbType dbType) {
    }
}
