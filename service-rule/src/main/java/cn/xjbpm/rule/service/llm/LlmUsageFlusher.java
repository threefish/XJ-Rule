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
import cn.xjbpm.rule.repository.entity.LlmUsageEntity;
import jakarta.annotation.PreDestroy;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentLinkedDeque;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

/**
 * LLM 用量 write-behind 落盘器。
 * <p>
 * 调用方只把明细放进内存队列，由每秒一次的 tick 按配置间隔/批量大小合并落盘；
 * 明细批量 insert，日汇总用增量 upsert，避免每次调用同步写库。
 * <p>
 * 队列容量在入队时按当前配置判断，因此 {@code service.llm.usage-queue-capacity}
 * 可热改，不需要重建队列。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class LlmUsageFlusher {

    private final LlmUsageRepository usageRepository;

    private final LlmUsageDailyRepository dailyRepository;

    private final LlmProperties llmProperties;

    private final PlatformTransactionManager transactionManager;

    private final ConcurrentLinkedDeque<LlmUsageEntity> queue = new ConcurrentLinkedDeque<>();

    private final AtomicInteger queueSize = new AtomicInteger();

    private final AtomicBoolean flushing = new AtomicBoolean();

    private final AtomicBoolean flushRequested = new AtomicBoolean();

    private final AtomicLong lastFlushAt = new AtomicLong(System.currentTimeMillis());

    /**
     * 入队一条明细；队列满时先同步落盘，仍超限则丢弃最旧记录并记 ERROR。
     */
    public void enqueue(LlmUsageEntity entity) {
        int capacity = capacity();
        if (queueSize.incrementAndGet() > capacity) {
            flushNow("queue-full");
            if (queueSize.get() > capacity) {
                LlmUsageEntity dropped = queue.pollFirst();
                if (dropped != null) {
                    queueSize.decrementAndGet();
                    log.error("LLM 用量待落盘队列已满({})，丢弃最旧记录: user={}, day={}",
                            capacity, dropped.getUserId(), dropped.getUsageDay());
                }
            }
        }
        queue.offerLast(entity);
        if (queueSize.get() >= batchSize()) {
            requestFlush();
        }
    }

    /**
     * 标记需要尽快落盘；实际写入由 tick 在固定线程执行，避免阻塞调用线程。
     */
    public void requestFlush() {
        flushRequested.set(true);
    }

    /** 1 秒固定 tick：间隔到期、批量已满或有显式请求时落盘 */
    @Scheduled(fixedDelay = 1000)
    public void tick() {
        if (queueSize.get() == 0) {
            return;
        }
        boolean requested = flushRequested.compareAndSet(true, false);
        boolean batchFull = queueSize.get() >= batchSize();
        boolean intervalDue = System.currentTimeMillis() - lastFlushAt.get() >= flushIntervalMs();
        if (requested || batchFull || intervalDue) {
            flushNow(requested ? "requested" : (batchFull ? "batch-full" : "interval"));
        }
    }

    /**
     * 立即落盘；并发调用时只有一个线程执行，其余直接返回。
     *
     * @return 本次落盘条数
     */
    public int flushNow(String reason) {
        if (!flushing.compareAndSet(false, true)) {
            return 0;
        }
        try {
            TransactionTemplate transactionTemplate = new TransactionTemplate(transactionManager);
            int total = 0;
            while (true) {
                List<LlmUsageEntity> batch = drain(batchSize());
                if (batch.isEmpty()) {
                    break;
                }
                try {
                    transactionTemplate.executeWithoutResult(status -> persist(batch));
                } catch (RuntimeException e) {
                    requeue(batch);
                    log.error("LLM 用量落盘失败，已回队等待下次重试: {} 条, reason={}, err={}",
                            batch.size(), reason, e.getMessage());
                    break;
                }
                total += batch.size();
                if (batch.size() < batchSize()) {
                    break;
                }
            }
            lastFlushAt.set(System.currentTimeMillis());
            if (total > 0) {
                log.info("LLM 用量落盘 {} 条（{}）", total, reason);
            }
            return total;
        } finally {
            flushing.set(false);
        }
    }

    /**
     * 最近一次落盘距今的毫秒数，用于管理端标注“数据可能滞后”
     */
    public long millisSinceLastFlush() {
        return Math.max(0L, System.currentTimeMillis() - lastFlushAt.get());
    }

    /**
     * 关闭时尽力落盘；仍失败的记录随进程退出丢弃（最多一个 flush 周期）
     */
    @PreDestroy
    public void shutdown() {
        for (int i = 0; i < 3 && queueSize.get() > 0; i++) {
            flushNow("shutdown");
        }
        int remaining = queueSize.get();
        if (remaining > 0) {
            log.warn("进程退出时仍有 {} 条 LLM 用量未落盘", remaining);
        }
    }

    private void persist(List<LlmUsageEntity> batch) {
        usageRepository.saveAll(batch);

        Map<DailyKey, DailyDelta> aggregates = new LinkedHashMap<>();
        for (LlmUsageEntity usage : batch) {
            DailyKey key = new DailyKey(usage.getUserId(), usage.getUsageDay());
            DailyDelta delta = aggregates.computeIfAbsent(key, k -> new DailyDelta());
            delta.requests++;
            delta.promptTokens += usage.getPromptTokens() == null ? 0 : usage.getPromptTokens();
            delta.completionTokens += usage.getCompletionTokens() == null ? 0 : usage.getCompletionTokens();
            delta.totalTokens += usage.getTotalTokens() == null ? 0 : usage.getTotalTokens();
        }
        LocalDateTime now = LocalDateTime.now();
        for (Map.Entry<DailyKey, DailyDelta> entry : aggregates.entrySet()) {
            DailyKey key = entry.getKey();
            DailyDelta delta = entry.getValue();
            dailyRepository.upsertIncrement(key.userId(), key.day(),
                    delta.requests, delta.promptTokens, delta.completionTokens, delta.totalTokens, now);
        }
    }

    private List<LlmUsageEntity> drain(int max) {
        List<LlmUsageEntity> batch = new ArrayList<>(max);
        for (int i = 0; i < max; i++) {
            LlmUsageEntity entity = queue.pollFirst();
            if (entity == null) {
                break;
            }
            queueSize.decrementAndGet();
            batch.add(entity);
        }
        return batch;
    }

    private void requeue(List<LlmUsageEntity> batch) {
        for (int i = batch.size() - 1; i >= 0; i--) {
            queue.offerFirst(batch.get(i));
            queueSize.incrementAndGet();
        }
    }

    private int batchSize() {
        Integer configured = llmProperties.getUsageFlushBatchSize();
        return configured == null || configured < 1 ? 200 : configured;
    }

    private int capacity() {
        Integer configured = llmProperties.getUsageQueueCapacity();
        return configured == null || configured < 1 ? 5000 : configured;
    }

    private long flushIntervalMs() {
        Integer configured = llmProperties.getUsageFlushIntervalMs();
        return configured == null || configured < 1 ? 2000 : configured;
    }

    private record DailyKey(String userId, LocalDate day) {
    }

    private static final class DailyDelta {
        long requests;
        long promptTokens;
        long completionTokens;
        long totalTokens;
    }
}
