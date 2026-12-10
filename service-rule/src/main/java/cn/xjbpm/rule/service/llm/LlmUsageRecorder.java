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

import cn.xjbpm.rule.chat.client.OpenAiCompatibleClient.ChatCompletionResult;
import cn.xjbpm.rule.chat.dto.OpenAiChatRequest;
import cn.xjbpm.rule.chat.dto.OpenAiChatResponse;
import cn.xjbpm.rule.common.utils.TokenEstimator;
import cn.xjbpm.rule.repository.entity.LlmUsageEntity;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;

/**
 * LLM 用量记账：先更新进程内计数，再交给 {@link LlmUsageFlusher} 异步落盘。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class LlmUsageRecorder {

    private final LlmUsageCache usageCache;

    private final LlmUsageFlusher flusher;

    /**
     * 使用上游返回的真实 usage 记账
     */
    public void record(LlmBillingSubject subject, Long providerId, String providerName, String model,
                       OpenAiChatResponse.Usage usage) {
        int prompt = safe(usage == null ? null : usage.getPromptTokens());
        int completion = safe(usage == null ? null : usage.getCompletionTokens());
        int total = usage == null ? 0 : safe(usage.getTotalTokens());
        record(subject, providerId, providerName, model, prompt, completion, total, false);
    }

    /**
     * 上游未返回 usage 时按估算值记账
     */
    public void recordEstimated(LlmBillingSubject subject, Long providerId, String providerName,
                                String model, int promptTokens, int completionTokens) {
        record(subject, providerId, providerName, model, promptTokens, completionTokens,
                promptTokens + completionTokens, true);
    }

    /**
     * 内部子调用（压缩/循环诊断/视觉）记账：上游返回 usage 时用真实值，
     * 否则按调用方给出的 prompt 估算 + 响应文本估算计入，失败调用不记。
     */
    public void recordInternal(LlmBillingSubject subject, LlmUsageSource source,
                               Long providerId, String providerName, String model,
                               ChatCompletionResult result, int estimatedPromptTokens) {
        if (subject == null || result == null) {
            return;
        }
        LlmBillingSubject scoped = subject.withSource(source);
        if (result.usage() != null) {
            record(scoped, providerId, providerName, model, result.usage());
            return;
        }
        String content = result.content();
        if (result.error() || content == null || content.isBlank()) {
            return;
        }
        recordEstimated(scoped, providerId, providerName, model,
                Math.max(0, estimatedPromptTokens), TokenEstimator.estimate(content));
    }

    /**
     * 估算消息列表的 prompt token，仅用于上游未返回 usage 的内部调用
     */
    public static int estimatePromptTokens(List<OpenAiChatRequest.ChatMessage> messages) {
        if (messages == null) {
            return 0;
        }
        int total = 0;
        for (OpenAiChatRequest.ChatMessage message : messages) {
            Object content = message.getContent();
            total += TokenEstimator.estimate(content == null ? null : content.toString());
        }
        return total;
    }

    public void record(LlmBillingSubject subject, Long providerId, String providerName, String model,
                       int promptTokens, int completionTokens, int totalTokens, boolean estimated) {
        if (subject == null) {
            return;
        }
        int prompt = Math.max(0, promptTokens);
        int completion = Math.max(0, completionTokens);
        int total = totalTokens > 0 ? totalTokens : prompt + completion;
        LocalDate day = usageCache.currentDay();
        usageCache.record(subject.userId(), day, prompt, completion, total);

        LlmUsageEntity entity = new LlmUsageEntity();
        entity.setUserId(subject.userId());
        entity.setSource(subject.source().name());
        entity.setProviderId(providerId);
        entity.setProviderName(providerName);
        entity.setModel(model);
        entity.setPromptTokens(prompt);
        entity.setCompletionTokens(completion);
        entity.setTotalTokens(total);
        entity.setEstimated(estimated);
        entity.setSessionId(subject.sessionId());
        entity.setAutomationId(subject.automationId());
        entity.setRequestId(subject.requestId());
        entity.setUsageDay(day);
        entity.setCreateTime(LocalDateTime.now());
        flusher.enqueue(entity);
    }

    private static int safe(Integer value) {
        return value == null ? 0 : value;
    }
}
