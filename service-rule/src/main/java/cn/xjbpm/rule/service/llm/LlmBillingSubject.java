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

import cn.xjbpm.rule.service.UserContext;

/**
 * 一次 LLM 调用链路的计费归属。
 * <p>
 * 必须在发起执行的线程上解析后随任务传递，不能在流式回调线程里读 {@link UserContext}
 * （该线程没有 ThreadLocal 上下文）。
 *
 * @param userId       计费归属用户；无归属时为 {@code system}
 * @param source       调用来源
 * @param sessionId    聊天会话 ID，可为 null
 * @param automationId 自动化 ID，可为 null
 * @param requestId    外部请求 ID，可为 null
 * @author 黄川 huchuc@vip.qq.com
 */
public record LlmBillingSubject(String userId, LlmUsageSource source,
                                String sessionId, Long automationId, String requestId) {

    public LlmBillingSubject {
        if (userId == null || userId.isBlank()) {
            userId = "system";
        }
        if (source == null) {
            throw new IllegalArgumentException("source 不能为空");
        }
    }

    /**
     * 交互聊天：归属当前登录用户
     */
    public static LlmBillingSubject chat(String sessionId) {
        return new LlmBillingSubject(currentUser(), LlmUsageSource.CHAT, sessionId, null, null);
    }

    /**
     * 自动化：归属任务创建者（调用方需已设置执行身份）
     */
    public static LlmBillingSubject automation(String sessionId, Long automationId) {
        return new LlmBillingSubject(currentUser(), LlmUsageSource.AUTOMATION, sessionId, automationId, null);
    }

    public static LlmBillingSubject system(LlmUsageSource source) {
        return new LlmBillingSubject("system", source, null, null, null);
    }

    public LlmBillingSubject withSource(LlmUsageSource newSource) {
        return new LlmBillingSubject(userId, newSource, sessionId, automationId, requestId);
    }

    public LlmBillingSubject withRequestId(String newRequestId) {
        return new LlmBillingSubject(userId, source, sessionId, automationId, newRequestId);
    }

    private static String currentUser() {
        String username = UserContext.getUsername();
        return username == null || username.isBlank() ? "system" : username;
    }
}
