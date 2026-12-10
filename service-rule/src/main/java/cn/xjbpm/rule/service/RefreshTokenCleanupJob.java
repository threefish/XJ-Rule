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
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;

/**
 * 清理已过期的 Refresh Token 使用登记，避免表无限增长。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class RefreshTokenCleanupJob {

    private final UsedRefreshTokenRepository repository;

    @Scheduled(cron = "${service.auth.used-refresh-clean-cron:0 20 4 * * ?}")
    @Transactional
    public void cleanup() {
        long removed = repository.deleteExpired(LocalDateTime.now());
        if (removed > 0) {
            log.info("清理过期 Refresh Token 登记 {} 条", removed);
        }
    }
}
