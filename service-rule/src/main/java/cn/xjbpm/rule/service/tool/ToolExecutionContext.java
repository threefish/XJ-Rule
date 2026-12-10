/**
 * Copyright 2025 threefish.
 * <p>
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 * <p>
 * http://www.apache.org/licenses/LICENSE-2.0
 */
package cn.xjbpm.rule.service.tool;

import cn.xjbpm.rule.service.SessionContext;
import cn.xjbpm.rule.service.UserContext;
import cn.xjbpm.rule.service.llm.LlmBillingContext;
import cn.xjbpm.rule.service.llm.LlmBillingSubject;
import lombok.extern.slf4j.Slf4j;
import org.slf4j.MDC;

import java.util.Map;
import java.util.Objects;
import java.util.function.Supplier;

/**
 * 并发工具执行的线程上下文快照与注入。
 * <p>
 * 工具处理器普遍通过 ThreadLocal 读取身份（{@link UserContext}）、会话（{@link SessionContext}）
 * 与计费归属（{@link LlmBillingContext}）。在池线程上执行前必须由主线程捕获并注入，
 * 执行后必须全量清理：池线程会被复用，残留的身份会把权限与归属带给下一个用户。
 * <p>
 * 用户身份缺失时拒绝执行（fail-closed）。{@link UserContext#stamp()} 在缺上下文时会回退
 * {@code "system"}，若放行会让缓存、附件、站点数据的归属静默错乱，因此不能依赖各工具自行判空。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
@Slf4j
public final class ToolExecutionContext {

    public static final String MISSING_USER_MESSAGE = "执行失败: 用户上下文缺失，已拒绝执行（线程上下文注入异常）";

    public record Snapshot(String sessionId, UserContext.CurrentUser user,
                           LlmBillingSubject billing, Map<String, String> mdc) {
    }

    private ToolExecutionContext() {
    }

    /**
     * 在主线程捕获当前线程上下文。sessionId 允许为 null（无人值守场景不伪造会话）。
     */
    public static Snapshot capture(String sessionId) {
        return new Snapshot(sessionId, UserContext.current(), LlmBillingContext.current(),
                MDC.getCopyOfContextMap());
    }

    /**
     * 注入快照后执行 body，并在 finally 中清理全部线程上下文。
     *
     * @param label 工具名，仅用于日志定位
     * @throws MissingUserContextException 快照缺少用户身份或注入校验失败
     */
    public static <T> T callWith(Snapshot snapshot, String label, Supplier<T> body) {
        if (snapshot == null || snapshot.user() == null) {
            log.error("工具执行缺少用户上下文，已拒绝执行: tool={}, sessionId={}",
                    label, snapshot == null ? null : snapshot.sessionId());
            throw new MissingUserContextException(MISSING_USER_MESSAGE);
        }
        UserContext.setCurrent(snapshot.user());
        try {
            UserContext.CurrentUser injected = UserContext.current();
            if (injected == null || !Objects.equals(injected.username(), snapshot.user().username())) {
                log.error("用户上下文注入校验失败，已拒绝执行: tool={}, expected={}, actual={}",
                        label, snapshot.user().username(), injected == null ? null : injected.username());
                throw new MissingUserContextException(MISSING_USER_MESSAGE);
            }
            if (snapshot.sessionId() != null) {
                SessionContext.setSessionId(snapshot.sessionId());
            } else {
                SessionContext.clear();
            }
            LlmBillingContext.set(snapshot.billing());
            if (snapshot.mdc() != null) {
                MDC.setContextMap(snapshot.mdc());
            } else {
                MDC.clear();
            }
            return body.get();
        } finally {
            UserContext.clear();
            SessionContext.clear();
            LlmBillingContext.clear();
            MDC.clear();
        }
    }

    /**
     * 上下文缺失或注入异常，调用方应回灌 {@link #MISSING_USER_MESSAGE} 而不是执行工具。
     */
    public static class MissingUserContextException extends RuntimeException {
        public MissingUserContextException(String message) {
            super(message);
        }
    }
}
