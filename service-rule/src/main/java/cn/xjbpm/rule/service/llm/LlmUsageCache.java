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
import cn.xjbpm.rule.constant.TimeFormats;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.time.LocalDate;
import java.time.ZoneId;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.LongAdder;

/**
 * 进程内 LLM 用量缓存。
 * <p>
 * 预算预检与记账都只读内存；每个用户当天第一次访问时从日汇总表回填一次基线，
 * 之后不再查库。写入采用 {@link LongAdder} + 原子预留量，适合高频自增。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class LlmUsageCache {

    private final LlmUsageDailyRepository dailyRepository;

    private final LlmProperties llmProperties;

    private final ConcurrentHashMap<DayUserKey, DayCounters> counters = new ConcurrentHashMap<>();

    public record DayUserKey(LocalDate day, String userId) {
    }

    public record BudgetView(LocalDate day, String userId,
                             long requestCount, long promptTokens, long completionTokens, long totalTokens,
                             long reservedTokens, long reservedRequests,
                             long dailyRequestBudget, long dailyTokenBudget) {

        public boolean tokenBudgetEnabled() {
            return dailyTokenBudget > 0;
        }

        public long remainingTokens() {
            return dailyTokenBudget <= 0 ? Long.MAX_VALUE
                    : dailyTokenBudget - totalTokens - reservedTokens;
        }

        public long remainingRequests() {
            return dailyRequestBudget <= 0 ? Long.MAX_VALUE
                    : dailyRequestBudget - requestCount - reservedRequests;
        }
    }

    /**
     * 预留结果：区分“请求数超限”和“token 超限”，便于页面给出准确提示
     */
    public enum ReservationResult {
        OK, REQUEST_BUDGET_EXCEEDED, TOKEN_BUDGET_EXCEEDED
    }

    /**
     * 按配置时区计算“今天”；时区非法时退回 Asia/Shanghai，保证用量统计不中断
     */
    public LocalDate currentDay() {
        String configured = llmProperties.getUsageTimezone();
        ZoneId zone;
        try {
            zone = ZoneId.of(configured == null ? TimeFormats.ZONE_ASIA_SHANGHAI : configured);
        } catch (RuntimeException e) {
            log.warn("用量时区非法，回退 Asia/Shanghai: {}", configured);
            zone = ZoneId.of(TimeFormats.ZONE_ASIA_SHANGHAI);
        }
        return LocalDate.now(zone);
    }

    /**
     * 记一次调用：更新进程内计数（同实例后续预检立即可见）
     */
    public void record(String userId, LocalDate day, long promptTokens, long completionTokens, long totalTokens) {
        DayCounters c = counters(userId, day);
        c.requests.increment();
        c.promptTokens.add(promptTokens);
        c.completionTokens.add(completionTokens);
        c.totalTokens.add(totalTokens);
    }

    public BudgetView view(String userId) {
        LocalDate day = currentDay();
        DayCounters c = counters(userId, day);
        return new BudgetView(day, userId,
                c.requests.sum(), c.promptTokens.sum(), c.completionTokens.sum(), c.totalTokens.sum(),
                c.reservedTokens.get(), c.reservedRequests.get(),
                safe(llmProperties.getDailyRequestBudget()), safe(llmProperties.getDailyTokenBudget()));
    }

    /**
     * 在进程内原子地“检查预算 + 预留额度”，避免同用户并发流同时通过预检。
     * <p>
     * 预算关闭时直接放行且不做任何预留，因此不会因此多查一次库。
     */
    public ReservationResult tryReserve(String userId, long tokens) {
        long requestBudget = safe(llmProperties.getDailyRequestBudget());
        long tokenBudget = safe(llmProperties.getDailyTokenBudget());
        if (requestBudget <= 0 && tokenBudget <= 0) {
            return ReservationResult.OK;
        }
        DayCounters c = counters(userId, currentDay());
        long tokensToReserve = Math.max(0L, tokens);
        synchronized (c) {
            if (requestBudget > 0 && c.requests.sum() + c.reservedRequests.get() >= requestBudget) {
                return ReservationResult.REQUEST_BUDGET_EXCEEDED;
            }
            if (tokenBudget > 0
                    && c.totalTokens.sum() + c.reservedTokens.get() + tokensToReserve > tokenBudget) {
                return ReservationResult.TOKEN_BUDGET_EXCEEDED;
            }
            c.reservedRequests.incrementAndGet();
            c.reservedTokens.addAndGet(tokensToReserve);
            return ReservationResult.OK;
        }
    }

    /**
     * 释放一次 {@link #tryReserve}；预算在期间被关闭时同样安全（只会把预留量减到 0）
     */
    public void releaseReservation(String userId, long tokens) {
        String user = userId == null || userId.isBlank() ? "system" : userId;
        DayCounters c = counters.get(new DayUserKey(currentDay(), user));
        if (c == null) {
            return;
        }
        long tokensToRelease = Math.max(0L, tokens);
        c.reservedRequests.updateAndGet(v -> Math.max(0L, v - 1));
        c.reservedTokens.updateAndGet(v -> Math.max(0L, v - tokensToRelease));
    }

    /**
     * 清理历史日期的缓存条目，避免长期运行后无界增长
     */
    public void evictBefore(LocalDate day) {
        counters.keySet().removeIf(key -> key.day().isBefore(day));
    }

    public void evict(String userId) {
        counters.keySet().removeIf(key -> key.userId().equals(userId));
    }

    private DayCounters counters(String userId, LocalDate day) {
        String user = userId == null || userId.isBlank() ? "system" : userId;
        DayCounters c = counters.computeIfAbsent(new DayUserKey(day, user), key -> new DayCounters());
        if (!c.initialized) {
            initialize(user, day, c);
        }
        return c;
    }

    private void initialize(String userId, LocalDate day, DayCounters c) {
        synchronized (c) {
            if (c.initialized) {
                return;
            }
            try {
                dailyRepository.findByUserIdAndUsageDay(userId, day).ifPresent(row -> {
                    c.requests.add(safe(row.getRequestCount()));
                    c.promptTokens.add(safe(row.getPromptTokens()));
                    c.completionTokens.add(safe(row.getCompletionTokens()));
                    c.totalTokens.add(safe(row.getTotalTokens()));
                });
            } catch (RuntimeException e) {
                // 数据库不可用时继续用进程内计数：预算可能偏松，但不阻塞对话
                log.warn("LLM 用量首次回填失败，暂以进程内计数为准: user={}, day={}, err={}",
                        userId, day, e.getMessage());
            } finally {
                c.initialized = true;
            }
        }
    }

    private static long safe(Long value) {
        return value == null ? 0L : value;
    }

    private static long safe(Integer value) {
        return value == null ? 0L : value;
    }

    private static final class DayCounters {
        final LongAdder requests = new LongAdder();
        final LongAdder promptTokens = new LongAdder();
        final LongAdder completionTokens = new LongAdder();
        final LongAdder totalTokens = new LongAdder();
        final AtomicLong reservedTokens = new AtomicLong();
        final AtomicLong reservedRequests = new AtomicLong();
        volatile boolean initialized;
    }
}
