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

import java.time.Instant;
import java.time.LocalDateTime;
import java.util.Map;

/**
 * 不可变的系统配置快照。
 * <p>
 * 读路径只做一次 volatile 读拿到整个快照，不查库、不加锁；写路径构建新快照后原子替换，
 * 读线程永远看到某一个完整版本，不会出现部分键已更新、部分键仍是旧值的中间态。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
public record SysConfigSnapshot(
        Map<String, Object> effective,
        Map<String, String> raw,
        Map<String, Audit> audits,
        Map<String, String> invalid,
        long version,
        Instant loadedAt,
        boolean degraded) {

    public SysConfigSnapshot {
        effective = Map.copyOf(effective);
        raw = Map.copyOf(raw);
        audits = Map.copyOf(audits);
        invalid = Map.copyOf(invalid);
    }

    /**
     * 只含代码/YAML 默认值，用于 DB 不可用时降级启动
     */
    public static SysConfigSnapshot baseline(Map<String, Object> baseline, boolean degraded) {
        return new SysConfigSnapshot(baseline, Map.of(), Map.of(), Map.of(), 0L, Instant.now(), degraded);
    }

    public Object effectiveValue(String key) {
        Object value = effective.get(key);
        if (value == null) {
            throw new IllegalArgumentException("未注册的配置键: " + key);
        }
        return value;
    }

    public record Audit(String updatedBy, LocalDateTime updatedAt) {
    }
}
