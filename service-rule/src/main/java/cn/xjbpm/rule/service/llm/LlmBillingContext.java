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

/**
 * 计费归属的线程上下文。
 * <p>
 * 由 Agent 执行线程在入口设置、finally 清理；工具处理器（如 vision_understand）
 * 在同线程执行时借此拿到准确的归属与来源，无需把 subject 透传到每个工具签名里。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
public final class LlmBillingContext {

    private static final ThreadLocal<LlmBillingSubject> CURRENT = new ThreadLocal<>();

    private LlmBillingContext() {
    }

    public static void set(LlmBillingSubject subject) {
        if (subject == null) {
            CURRENT.remove();
        } else {
            CURRENT.set(subject);
        }
    }

    public static LlmBillingSubject current() {
        return CURRENT.get();
    }

    public static void clear() {
        CURRENT.remove();
    }
}
