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
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

/**
 * LLM 配额入口：每用户并发名额 + 每日预算预检。
 * <p>
 * 所有判断都基于 {@link LlmUsageCache} 的进程内计数，预检不访问数据库；
 * 单实例下准确，多实例下各实例独立计算，属于已知的近似（允许少量超用）。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class LlmQuotaService {

    public static final String QUOTA_EXCEEDED_CODE = "LLM_QUOTA_EXCEEDED";

    public static final String CONCURRENCY_EXCEEDED_CODE = "LLM_CONCURRENCY_EXCEEDED";

    public static final String QUOTA_EXCEEDED_MESSAGE = "今日 AI 用量已达上限，请联系管理员或明天再试";

    private final LlmUsageCache usageCache;

    private final LlmProperties llmProperties;

    private final LlmConcurrencyLimiter concurrencyLimiter;

    /**
     * 拒绝原因；为 null 表示允许
     */
    public record Rejection(String code, String message) {
    }

    /**
     * 聊天入口：占一个每用户并发名额，并做一次预算预检。
     * 返回非 null 时没有占用名额，调用方无需 release。
     */
    public Rejection tryStartChat(String userId) {
        int limit = intValue(llmProperties.getPerUserConcurrentChats());
        if (!concurrencyLimiter.tryAcquire(LlmConcurrencyLimiter.Scope.CHAT, userId, limit)) {
            log.warn("每用户聊天并发已达上限: user={}, limit={}", userId, limit);
            return new Rejection(CONCURRENCY_EXCEEDED_CODE,
                    "当前账号同时进行的对话数已达上限（" + limit + "），请等待当前对话结束");
        }
        Rejection rejection = checkBudget(userId);
        if (rejection != null) {
            concurrencyLimiter.release(LlmConcurrencyLimiter.Scope.CHAT, userId);
        }
        return rejection;
    }

    public void releaseChat(String userId) {
        concurrencyLimiter.release(LlmConcurrencyLimiter.Scope.CHAT, userId);
    }

    public Rejection tryStartAutomation(String userId) {
        int limit = intValue(llmProperties.getPerUserConcurrentAutomations());
        if (!concurrencyLimiter.tryAcquire(LlmConcurrencyLimiter.Scope.AUTOMATION, userId, limit)) {
            log.warn("每用户自动化并发已达上限: user={}, limit={}", userId, limit);
            return new Rejection(CONCURRENCY_EXCEEDED_CODE,
                    "当前账号同时运行的自动化数已达上限（" + limit + "），本次运行已跳过");
        }
        Rejection rejection = checkBudget(userId);
        if (rejection != null) {
            concurrencyLimiter.release(LlmConcurrencyLimiter.Scope.AUTOMATION, userId);
        }
        return rejection;
    }

    public void releaseAutomation(String userId) {
        concurrencyLimiter.release(LlmConcurrencyLimiter.Scope.AUTOMATION, userId);
    }

    /**
     * 预算预检（只读）：当日请求数或 token 已用尽时返回拒绝原因
     */
    public Rejection checkBudget(String userId) {
        LlmUsageCache.BudgetView view = usageCache.view(userId);
        if (view.remainingRequests() <= 0) {
            log.warn("LLM 日请求次数已用尽: user={}, used={}, budget={}",
                    userId, view.requestCount(), view.dailyRequestBudget());
            return new Rejection(QUOTA_EXCEEDED_CODE, QUOTA_EXCEEDED_MESSAGE);
        }
        if (view.remainingTokens() <= 0) {
            log.warn("LLM 日 token 预算已用尽: user={}, used={}, reserved={}, budget={}",
                    userId, view.totalTokens(), view.reservedTokens(), view.dailyTokenBudget());
            return new Rejection(QUOTA_EXCEEDED_CODE, QUOTA_EXCEEDED_MESSAGE);
        }
        return null;
    }

    /**
     * 为一次即将发起的模型调用预占额度（请求数 + 输出 token）。
     * 与 {@link #checkBudget} 不同，这里在进程内原子地预留，避免同用户并发流同时通过。
     *
     * @return true 表示已预留，调用方必须在流结束后 {@link #releaseReservation}
     */
    public boolean tryReserve(String userId, Integer maxTokens) {
        long tokens = maxTokens == null ? 0L : Math.max(0L, maxTokens);
        LlmUsageCache.ReservationResult result = usageCache.tryReserve(userId, tokens);
        if (result == LlmUsageCache.ReservationResult.OK) {
            return true;
        }
        log.warn("LLM 预算预检拒绝调用: user={}, reason={}", userId, result);
        return false;
    }

    public void releaseReservation(String userId, Integer maxTokens) {
        usageCache.releaseReservation(userId, maxTokens == null ? 0L : Math.max(0L, maxTokens));
    }

    private static int intValue(Integer value) {
        return value == null ? 0 : value;
    }
}
