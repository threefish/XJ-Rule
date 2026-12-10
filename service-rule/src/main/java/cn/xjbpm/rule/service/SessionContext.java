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

/**
 * 会话上下文（基于 ThreadLocal）
 * <p>
 * 在 Agent 执行期间持有当前会话 ID，
 * 供工具处理器（如 ChatFileToolHandler）读取以实现会话级数据隔离。
 */
public final class SessionContext {

    private static final ThreadLocal<String> SESSION_ID = new ThreadLocal<>();

    private SessionContext() {
    }

    public static void setSessionId(String sessionId) {
        SESSION_ID.set(sessionId);
    }

    public static String getSessionId() {
        return SESSION_ID.get();
    }

    public static void clear() {
        SESSION_ID.remove();
    }
}
