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

import cn.xjbpm.rule.repository.UsedRefreshTokenRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;

/**
 * Refresh Token 一次性使用登记（数据库）
 * <p>
 * 旧 Token 被重放时直接拒绝；登记落库后重启与多实例同样生效。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
@Component
@RequiredArgsConstructor
public class RefreshTokenRegistry {

    private final UsedRefreshTokenRepository repository;

    /**
     * 标记 jti 已使用；返回 false 表示该 jti 已被使用（重放）
     */
    @Transactional
    public boolean useOnce(String jti, Instant expiresAt) {
        if (jti == null || jti.isBlank()) {
            return false;
        }
        LocalDateTime now = LocalDateTime.now();
        LocalDateTime expiry = expiresAt == null
                ? now.plusHours(1)
                : LocalDateTime.ofInstant(expiresAt, ZoneId.systemDefault());
        return repository.insertIfAbsent(jti, expiry, now) > 0;
    }
}
