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
import cn.xjbpm.rule.repository.LlmUsageDailyRepository;
import cn.xjbpm.rule.repository.LlmUsageRepository;
import jakarta.persistence.EntityManagerFactory;
import org.hibernate.SessionFactory;
import org.hibernate.stat.Statistics;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.LocalDate;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * LLM 用量账本集成测试：使用真实数据库（application.yml 中的数据源），不使用 H2 或 mock。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
@SpringBootTest(classes = RuleEngineApplication.class, properties = {
        "rule.knowledge.enabled=false",
        "rule.plugin.worker-probe=false",
        "service.config-refresh-initial-delay-ms=3600000",
        "service.llm.usage-flush-interval-ms=60000",
        "service.llm.usage-flush-batch-size=5000",
        "spring.jpa.properties.hibernate.generate_statistics=true"
})
class LlmUsagePersistenceIntegrationTest {

    @Autowired
    private LlmUsageRecorder recorder;

    @Autowired
    private LlmUsageFlusher flusher;

    @Autowired
    private LlmUsageCache usageCache;

    @Autowired
    private LlmUsageRepository usageRepository;

    @Autowired
    private LlmUsageDailyRepository dailyRepository;

    @Autowired
    private EntityManagerFactory entityManagerFactory;

    @Autowired
    private PlatformTransactionManager transactionManager;

    private final String userId = "test-llm-" + UUID.randomUUID();

    @AfterEach
    void cleanup() {
        flusher.flushNow("test-cleanup");
        new TransactionTemplate(transactionManager).executeWithoutResult(status -> {
            usageRepository.deleteByUserId(userId);
            dailyRepository.findByUserIdAndUsageDay(userId, usageCache.currentDay())
                    .ifPresent(dailyRepository::delete);
        });
        usageCache.evict(userId);
    }

    @Test
    void recordsThenFlushesDetailsAndDailyAggregateOnce() {
        LocalDate day = usageCache.currentDay();
        recorder.record(subject(), 1L, "provider", "model-x", 10, 5, 15, false);

        LlmUsageCache.BudgetView view = usageCache.view(userId);
        assertEquals(1, view.requestCount());
        assertEquals(15, view.totalTokens());

        assertEquals(1, flusher.flushNow("test"));
        var details = usageRepository.findByUserIdOrderByIdAsc(userId);
        assertEquals(1, details.size());
        assertEquals("CHAT", details.get(0).getSource());
        assertEquals(15, details.get(0).getTotalTokens());
        assertEquals(false, details.get(0).getEstimated());

        var daily = dailyRepository.findByUserIdAndUsageDay(userId, day).orElseThrow();
        assertEquals(1L, daily.getRequestCount());
        assertEquals(10L, daily.getPromptTokens());
        assertEquals(15L, daily.getTotalTokens());

        assertEquals(0, flusher.flushNow("test-again"));
        assertEquals(1, usageRepository.findByUserIdOrderByIdAsc(userId).size());
        assertEquals(15L, dailyRepository.findByUserIdAndUsageDay(userId, day).orElseThrow().getTotalTokens());
    }

    @Test
    void estimatedUsageIsMarked() {
        recorder.recordEstimated(subject(), 1L, "provider", "model-x", 7, 3);

        flusher.flushNow("test");
        var details = usageRepository.findByUserIdOrderByIdAsc(userId);
        assertEquals(1, details.size());
        assertTrue(details.get(0).getEstimated());
        assertEquals(10, details.get(0).getTotalTokens());
    }

    @Test
    void budgetReadsOnlyHitDatabaseOnFirstBackfill() {
        Statistics statistics = entityManagerFactory.unwrap(SessionFactory.class).getStatistics();
        statistics.clear();

        usageCache.view(userId);
        assertEquals(1L, statistics.getPrepareStatementCount(), "首次访问只允许一次回填查询");

        statistics.clear();
        for (int i = 0; i < 100; i++) {
            usageCache.view(userId);
        }
        assertEquals(0L, statistics.getPrepareStatementCount(), "回填后的预算读取不允许访问数据库");
    }

    @Test
    void recordUpdatesCacheWithoutDatabaseAccess() {
        usageCache.view(userId);
        Statistics statistics = entityManagerFactory.unwrap(SessionFactory.class).getStatistics();
        statistics.clear();

        recorder.record(subject(), 1L, "provider", "model-x", 4, 6, 10, false);

        assertEquals(10, usageCache.view(userId).totalTokens());
        assertEquals(0L, statistics.getPrepareStatementCount(), "记账只更新内存，不允许同步写库");
    }

    private LlmBillingSubject subject() {
        return new LlmBillingSubject(userId, LlmUsageSource.CHAT, "session-1", null, null);
    }
}
