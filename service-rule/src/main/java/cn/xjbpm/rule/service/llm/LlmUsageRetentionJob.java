/**
 * Copyright 2025 threefish.
 * <p>
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 * <p>
 * http://www.apache.org/licenses/LICENSE-2.0
 */
package cn.xjbpm.rule.service.llm;

import cn.xjbpm.rule.properties.LlmProperties;
import cn.xjbpm.rule.repository.LlmUsageDailyRepository;
import cn.xjbpm.rule.repository.LlmUsageRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;

/**
 * 按配置的保留天数清理 LLM 用量明细与日汇总。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class LlmUsageRetentionJob {

    private final LlmUsageRepository usageRepository;

    private final LlmUsageDailyRepository dailyRepository;

    private final LlmUsageCache usageCache;

    private final LlmProperties llmProperties;

    @Scheduled(cron = "${service.llm.usage-clean-cron:0 40 3 * * ?}")
    @Transactional
    public void cleanup() {
        LocalDate today = usageCache.currentDay();
        int ledgerDays = days(llmProperties.getUsageLedgerRetentionDays(), 90);
        int dailyDays = days(llmProperties.getUsageDailyRetentionDays(), 730);
        long details = usageRepository.deleteByCreateTimeBefore(today.minusDays(ledgerDays).atStartOfDay());
        long daily = dailyRepository.deleteByUsageDayBefore(today.minusDays(dailyDays));
        usageCache.evictBefore(today);
        log.info("LLM 用量清理完成: 明细删除 {} 条（保留 {} 天）, 日汇总删除 {} 条（保留 {} 天）",
                details, ledgerDays, daily, dailyDays);
    }

    private static int days(Integer configured, int fallback) {
        return configured == null || configured < 1 ? fallback : configured;
    }
}
