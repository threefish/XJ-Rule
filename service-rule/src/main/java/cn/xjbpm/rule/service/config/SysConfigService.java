/**
 * Copyright 2025 threefish.
 * <p>
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 * <p>
 * http://www.apache.org/licenses/LICENSE-2.0
 */
package cn.xjbpm.rule.service.config;

import cn.xjbpm.rule.repository.SysConfigRepository;
import cn.xjbpm.rule.repository.entity.SysConfigEntity;
import cn.xjbpm.rule.service.UserContext;
import jakarta.annotation.PostConstruct;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.core.env.Environment;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.locks.ReentrantLock;

/**
 * 系统配置服务：进程内不可变快照 + 原子替换。
 * <p>
 * 读路径（所有 getter、管理端列表）只读 {@link #snapshot}，不访问数据库；
 * 数据库只在四个场景被访问：启动加载、保存、重置、版本轮询。
 * 写路径用 {@link ReentrantLock} 串行化，读路径完全不受锁影响。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
@Slf4j
@Service
public class SysConfigService {

    private final SysConfigRepository repository;

    private final SysConfigRegistry registry;

    private final Environment environment;

    private final ApplicationEventPublisher eventPublisher;

    private final TransactionTemplate transactionTemplate;

    /**
     * 只保护写路径；读路径不加锁
     */
    private final ReentrantLock writeLock = new ReentrantLock();

    /**
     * 代码默认值 + 启动时 YAML/环境变量值；启动后不再变化
     */
    private volatile Map<String, Object> baseline = Map.of();

    /**
     * 当前生效快照；整体替换，读线程永远看到完整版本
     */
    private volatile SysConfigSnapshot snapshot = SysConfigSnapshot.baseline(Map.of(), true);

    public SysConfigService(SysConfigRepository repository,
                            SysConfigRegistry registry,
                            Environment environment,
                            ApplicationEventPublisher eventPublisher,
                            PlatformTransactionManager transactionManager) {
        this.repository = repository;
        this.registry = registry;
        this.environment = environment;
        this.eventPublisher = eventPublisher;
        this.transactionTemplate = new TransactionTemplate(transactionManager);
    }

    /**
     * 必须在任何覆盖值写回 bean 之前采集，否则会把上一次生效值误当成默认值
     */
    @PostConstruct
    public void captureBaseline() {
        Map<String, Object> captured = new LinkedHashMap<>();
        for (SysConfigKey key : registry.keys()) {
            Object value;
            try {
                value = key.getType().normalize(key, key.getReader().get());
            } catch (RuntimeException e) {
                throw new IllegalStateException("配置默认值不合法: " + key.getKey(), e);
            }
            captured.put(key.getKey(), value);
        }
        this.baseline = Collections.unmodifiableMap(captured);
        this.snapshot = SysConfigSnapshot.baseline(this.baseline, true);
    }

    /**
     * 启动加载：先把 YAML 中显式配置的值导入为覆盖项（仅一次），再全量加载库中覆盖值。
     * 数据库不可用时退化为 baseline 并标记 degraded，不阻塞应用启动。
     */
    public void initialize() {
        writeLock.lock();
        try {
            long imported = 0;
            boolean degraded = false;
            try {
                imported = importExplicitConfigValues();
            } catch (RuntimeException e) {
                degraded = true;
                log.error("导入 YAML 配置失败，继续使用默认值启动: {}", e.getMessage(), e);
            }
            SysConfigSnapshot next;
            try {
                next = buildSnapshot(repository.findAllByOrderByGroupNameAscSortOrderAsc());
            } catch (RuntimeException e) {
                degraded = true;
                log.error("加载系统配置失败，使用默认值启动: {}", e.getMessage(), e);
                next = SysConfigSnapshot.baseline(baseline, true);
            }
            if (degraded && !next.degraded()) {
                next = new SysConfigSnapshot(next.effective(), next.raw(), next.audits(), next.invalid(),
                        next.version(), next.loadedAt(), true);
            }
            applyToBeans(next);
            this.snapshot = next;
            publishChanged(allKeys(), next.version());
            log.info("系统配置加载完成: 注册键={}, 覆盖行={}, 非法行={}, version={}, degraded={}, 导入YAML={}",
                    registry.keys().size(), next.raw().size(), next.invalid().size(), next.version(),
                    next.degraded(), imported);
        } finally {
            writeLock.unlock();
        }
    }

    /**
     * 批量保存覆盖值；值为 null/空白表示恢复默认。所有项先整体校验，任一失败不落库。
     */
    public SysConfigSnapshot save(Map<String, String> values) {
        if (values == null || values.isEmpty()) {
            throw new IllegalArgumentException("没有需要保存的配置项");
        }
        Map<String, String> validated = validate(values);
        writeLock.lock();
        try {
            transactionTemplate.executeWithoutResult(status -> writeOverrides(validated));
            SysConfigSnapshot next = buildSnapshot(repository.findAllByOrderByGroupNameAscSortOrderAsc());
            applyToBeans(next);
            this.snapshot = next;
            publishChanged(validated.keySet(), next.version());
            log.info("系统配置已保存: keys={}, version={}", validated.keySet(), next.version());
            return next;
        } finally {
            writeLock.unlock();
        }
    }

    /**
     * 恢复单项默认值；未知/已废弃键也允许清理，避免历史行永远留在库里
     */
    public SysConfigSnapshot reset(String key) {
        if (key == null || key.isBlank()) {
            throw new IllegalArgumentException("配置键不能为空");
        }
        if (registry.find(key) != null) {
            return save(Collections.singletonMap(key, null));
        }
        writeLock.lock();
        try {
            transactionTemplate.executeWithoutResult(status -> repository.findByConfigKey(key).ifPresent(entity -> {
                entity.setConfigValue(null);
                entity.setVersion(nextVersion());
                entity.setUpdatedBy(UserContext.stamp());
                entity.setUpdatedAt(LocalDateTime.now());
                repository.save(entity);
            }));
            SysConfigSnapshot next = buildSnapshot(repository.findAllByOrderByGroupNameAscSortOrderAsc());
            applyToBeans(next);
            this.snapshot = next;
            publishChanged(Set.of(key), next.version());
            log.info("已清理废弃配置项: key={}, version={}", key, next.version());
            return next;
        } finally {
            writeLock.unlock();
        }
    }

    /**
     * 强制从数据库重建快照；失败时保留旧快照
     */
    public SysConfigSnapshot reload() {
        writeLock.lock();
        try {
            SysConfigSnapshot next = buildSnapshot(repository.findAllByOrderByGroupNameAscSortOrderAsc());
            applyToBeans(next);
            this.snapshot = next;
            publishChanged(allKeys(), next.version());
            log.info("系统配置已重新加载: version={}, invalid={}", next.version(), next.invalid().size());
            return next;
        } finally {
            writeLock.unlock();
        }
    }

    /**
     * 跨实例收敛：只查 max(version)，变化时才全量重建
     */
    @Scheduled(initialDelayString = "${service.config-refresh-initial-delay-ms:60000}",
            fixedDelayString = "${service.config-refresh-ms:30000}")
    public void pollVersion() {
        try {
            Long max = repository.findMaxVersion();
            long version = max == null ? 0L : max;
            if (!snapshot.degraded() && version == snapshot.version()) {
                return;
            }
            reload();
        } catch (RuntimeException e) {
            log.warn("系统配置版本轮询失败，保留当前快照: {}", e.getMessage());
        }
    }

    public SysConfigSnapshot snapshot() {
        return snapshot;
    }

    public Map<String, Object> baseline() {
        return baseline;
    }

    public int getInt(String key) {
        Object value = snapshot.effectiveValue(key);
        if (value instanceof Number number) {
            return number.intValue();
        }
        throw new IllegalArgumentException("配置键不是整数类型: " + key);
    }

    public long getLong(String key) {
        Object value = snapshot.effectiveValue(key);
        if (value instanceof Number number) {
            return number.longValue();
        }
        throw new IllegalArgumentException("配置键不是整数类型: " + key);
    }

    public boolean getBoolean(String key) {
        Object value = snapshot.effectiveValue(key);
        if (value instanceof Boolean bool) {
            return bool;
        }
        throw new IllegalArgumentException("配置键不是布尔类型: " + key);
    }

    public BigDecimal getDecimal(String key) {
        Object value = snapshot.effectiveValue(key);
        if (value instanceof BigDecimal decimal) {
            return decimal;
        }
        if (value instanceof Number number) {
            return new BigDecimal(number.toString());
        }
        throw new IllegalArgumentException("配置键不是数字类型: " + key);
    }

    public String getString(String key) {
        return String.valueOf(snapshot.effectiveValue(key));
    }

    @SuppressWarnings("unchecked")
    public List<String> getCsv(String key) {
        Object value = snapshot.effectiveValue(key);
        if (value instanceof List<?> list) {
            return (List<String>) list;
        }
        throw new IllegalArgumentException("配置键不是列表类型: " + key);
    }

    private Map<String, String> validate(Map<String, String> values) {
        Map<String, String> validated = new LinkedHashMap<>();
        for (Map.Entry<String, String> entry : values.entrySet()) {
            String rawKey = entry.getKey();
            if (rawKey == null || rawKey.isBlank()) {
                throw new IllegalArgumentException("配置键不能为空");
            }
            SysConfigKey key = registry.require(rawKey.trim());
            if (!key.isEditable()) {
                throw new IllegalArgumentException("配置项不允许修改: " + key.getKey());
            }
            String value = entry.getValue();
            if (value == null || value.isBlank()) {
                validated.put(key.getKey(), null);
                continue;
            }
            try {
                key.getType().parse(key, value);
            } catch (IllegalArgumentException e) {
                throw new IllegalArgumentException("配置项 " + key.getKey() + " 不合法: " + e.getMessage());
            }
            validated.put(key.getKey(), value.trim());
        }
        return validated;
    }

    private void writeOverrides(Map<String, String> values) {
        long version = nextVersion();
        String operator = UserContext.stamp();
        LocalDateTime now = LocalDateTime.now();
        for (Map.Entry<String, String> entry : values.entrySet()) {
            SysConfigKey key = registry.require(entry.getKey());
            SysConfigEntity entity = repository.findByConfigKey(key.getKey()).orElse(null);
            if (entry.getValue() == null) {
                if (entity == null) {
                    continue;
                }
                // 清空而非物理删除：否则 max(version) 轮询无法感知“最大版本行被删除”
                entity.setConfigValue(null);
                entity.setVersion(version);
                entity.setUpdatedBy(operator);
                entity.setUpdatedAt(now);
                repository.save(entity);
                continue;
            }
            if (entity == null) {
                entity = new SysConfigEntity();
                entity.setConfigKey(key.getKey());
                entity.setCreatedAt(now);
            }
            fillMetadata(entity, key);
            entity.setConfigValue(entry.getValue());
            entity.setVersion(version);
            entity.setUpdatedBy(operator);
            entity.setUpdatedAt(now);
            repository.save(entity);
        }
    }

    private long importExplicitConfigValues() {
        Long imported = transactionTemplate.execute(status -> {
            long version = nextVersion();
            LocalDateTime now = LocalDateTime.now();
            long count = 0;
            for (SysConfigKey key : registry.keys()) {
                if (!environment.containsProperty(key.getKey())) {
                    continue;
                }
                if (repository.existsByConfigKey(key.getKey())) {
                    continue;
                }
                String raw = environment.getProperty(key.getKey());
                if (raw == null || raw.isBlank()) {
                    continue;
                }
                String normalized;
                try {
                    normalized = key.getType().format(key.getType().parse(key, raw));
                } catch (IllegalArgumentException e) {
                    log.warn("YAML 配置值不合法，跳过导入: key={}, reason={}", key.getKey(), e.getMessage());
                    continue;
                }
                SysConfigEntity entity = new SysConfigEntity();
                entity.setConfigKey(key.getKey());
                fillMetadata(entity, key);
                entity.setConfigValue(normalized);
                entity.setVersion(version);
                entity.setUpdatedBy("system-init");
                entity.setUpdatedAt(now);
                entity.setCreatedAt(now);
                repository.save(entity);
                count++;
            }
            return count;
        });
        return imported == null ? 0L : imported;
    }

    private long nextVersion() {
        Long max = repository.findMaxVersion();
        long current = max == null ? 0L : max;
        return Math.max(System.currentTimeMillis(), current + 1);
    }

    private void fillMetadata(SysConfigEntity entity, SysConfigKey key) {
        entity.setValueType(key.getType().name());
        entity.setGroupName(key.getGroup());
        entity.setDisplayName(key.getDisplayName());
        entity.setDescription(key.getDescription());
        entity.setMinValue(key.getMin());
        entity.setMaxValue(key.getMax());
        entity.setEnumValues(key.getEnumValues() == null ? null : String.join(",", key.getEnumValues()));
        entity.setEditable(key.isEditable());
        entity.setRestartRequired(key.isRestartRequired());
        entity.setSortOrder(key.getSortOrder());
    }

    private SysConfigSnapshot buildSnapshot(List<SysConfigEntity> rows) {
        Map<String, Object> effective = new LinkedHashMap<>(baseline);
        Map<String, String> raw = new LinkedHashMap<>();
        Map<String, SysConfigSnapshot.Audit> audits = new LinkedHashMap<>();
        Map<String, String> invalid = new LinkedHashMap<>();
        long version = 0L;
        for (SysConfigEntity row : rows) {
            version = Math.max(version, row.getVersion() == null ? 0L : row.getVersion());
            if (row.getConfigValue() == null || row.getConfigValue().isBlank()) {
                continue;
            }
            SysConfigKey key = registry.find(row.getConfigKey());
            if (key == null) {
                invalid.put(row.getConfigKey(), "配置键已废弃，请清理该行");
                continue;
            }
            raw.put(key.getKey(), row.getConfigValue());
            audits.put(key.getKey(), new SysConfigSnapshot.Audit(row.getUpdatedBy(), row.getUpdatedAt()));
            try {
                effective.put(key.getKey(), key.getType().parse(key, row.getConfigValue()));
            } catch (IllegalArgumentException e) {
                invalid.put(key.getKey(), e.getMessage());
            }
        }
        return new SysConfigSnapshot(effective, raw, audits, invalid, version, Instant.now(), false);
    }

    private void applyToBeans(SysConfigSnapshot target) {
        for (SysConfigKey key : registry.keys()) {
            Object value = target.effectiveValue(key.getKey());
            try {
                key.getApplier().accept(value);
            } catch (RuntimeException e) {
                throw new IllegalStateException("应用配置失败: " + key.getKey(), e);
            }
        }
    }

    private Set<String> allKeys() {
        Set<String> keys = new LinkedHashSet<>();
        for (SysConfigKey key : registry.keys()) {
            keys.add(key.getKey());
        }
        return Collections.unmodifiableSet(keys);
    }

    private void publishChanged(Set<String> keys, long version) {
        eventPublisher.publishEvent(new SysConfigChangedEvent(Set.copyOf(keys), version));
    }
}
