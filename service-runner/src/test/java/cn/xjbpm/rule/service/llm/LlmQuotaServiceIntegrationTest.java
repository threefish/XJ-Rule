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

import cn.xjbpm.rule.RuleEngineApplication;
import cn.xjbpm.rule.properties.LlmProperties;
import jakarta.persistence.EntityManagerFactory;
import org.hibernate.SessionFactory;
import org.hibernate.stat.Statistics;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * LLM 配额集成测试：并发名额与预算预留都走进程内计数，使用真实数据库验证首次回填行为。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
@SpringBootTest(classes = RuleEngineApplication.class, properties = {
        "rule.knowledge.enabled=false",
        "rule.plugin.worker-probe=false",
        "service.config-refresh-initial-delay-ms=3600000",
        "service.llm.usage-flush-interval-ms=60000",
        "spring.jpa.properties.hibernate.generate_statistics=true"
})
class LlmQuotaServiceIntegrationTest {

    @Autowired
    private LlmQuotaService quotaService;

    @Autowired
    private LlmUsageCache usageCache;

    @Autowired
    private LlmProperties llmProperties;

    @Autowired
    private EntityManagerFactory entityManagerFactory;

    private final String userId = "test-quota-" + UUID.randomUUID();

    private final String otherUserId = "test-quota-other-" + UUID.randomUUID();

    private Integer originalConcurrentChats;

    private Integer originalConcurrentAutomations;

    private Long originalTokenBudget;

    private Long originalRequestBudget;

    @AfterEach
    void cleanup() {
        quotaService.releaseChat(userId);
        quotaService.releaseChat(otherUserId);
        quotaService.releaseAutomation(userId);
        usageCache.evict(userId);
        usageCache.evict(otherUserId);
        if (originalConcurrentChats != null) {
            llmProperties.setPerUserConcurrentChats(originalConcurrentChats);
        }
        if (originalConcurrentAutomations != null) {
            llmProperties.setPerUserConcurrentAutomations(originalConcurrentAutomations);
        }
        if (originalTokenBudget != null) {
            llmProperties.setDailyTokenBudget(originalTokenBudget);
        }
        if (originalRequestBudget != null) {
            llmProperties.setDailyRequestBudget(originalRequestBudget);
        }
    }

    @Test
    void chatConcurrencyIsLimitedPerUser() {
        originalConcurrentChats = llmProperties.getPerUserConcurrentChats();
        llmProperties.setPerUserConcurrentChats(1);

        assertNull(quotaService.tryStartChat(userId), "第一个会话应被允许");
        LlmQuotaService.Rejection rejection = quotaService.tryStartChat(userId);
        assertNotNull(rejection);
        assertEquals(LlmQuotaService.CONCURRENCY_EXCEEDED_CODE, rejection.code());

        assertNull(quotaService.tryStartChat(otherUserId), "并发上限按用户隔离");

        quotaService.releaseChat(userId);
        assertNull(quotaService.tryStartChat(userId), "释放后应重新可用");
    }

    @Test
    void tokenBudgetIsReservedAndReleasedAtomically() {
        originalTokenBudget = llmProperties.getDailyTokenBudget();
        llmProperties.setDailyTokenBudget(100L);

        assertTrue(quotaService.tryReserve(userId, 60));
        assertFalse(quotaService.tryReserve(userId, 60), "预留后剩余额度不足以再发起一次调用");

        quotaService.releaseReservation(userId, 60);
        assertTrue(quotaService.tryReserve(userId, 60), "释放预留后应重新可用");
        quotaService.releaseReservation(userId, 60);
    }

    @Test
    void requestBudgetCountsInFlightReservations() {
        originalRequestBudget = llmProperties.getDailyRequestBudget();
        llmProperties.setDailyRequestBudget(2L);

        assertTrue(quotaService.tryReserve(userId, 1));
        assertTrue(quotaService.tryReserve(userId, 1));
        assertFalse(quotaService.tryReserve(userId, 1), "在途预留计入每日请求数");

        quotaService.releaseReservation(userId, 1);
        assertTrue(quotaService.tryReserve(userId, 1));
        quotaService.releaseReservation(userId, 1);
        quotaService.releaseReservation(userId, 1);
        quotaService.releaseReservation(userId, 1);
    }

    @Test
    void checkBudgetRejectsAfterUsageReachesDailyLimit() {
        originalTokenBudget = llmProperties.getDailyTokenBudget();
        llmProperties.setDailyTokenBudget(100L);

        usageCache.record(userId, usageCache.currentDay(), 60, 40, 100);

        LlmQuotaService.Rejection rejection = quotaService.checkBudget(userId);
        assertNotNull(rejection);
        assertEquals(LlmQuotaService.QUOTA_EXCEEDED_CODE, rejection.code());
        assertFalse(quotaService.tryReserve(userId, 1));
    }

    @Test
    void reservationDoesNotQueryDatabaseAfterBackfill() {
        originalTokenBudget = llmProperties.getDailyTokenBudget();
        llmProperties.setDailyTokenBudget(1000L);

        usageCache.view(userId);
        Statistics statistics = entityManagerFactory.unwrap(SessionFactory.class).getStatistics();
        statistics.clear();

        assertTrue(quotaService.tryReserve(userId, 10));
        quotaService.releaseReservation(userId, 10);

        assertEquals(0L, statistics.getPrepareStatementCount(), "预算预留与释放不允许访问数据库");
    }
}
