/**
 * Copyright 2025 threefish.
 * <p>
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 * <p>
 * http://www.apache.org/licenses/LICENSE-2.0
 */

package cn.xjbpm.rule.listener.event;

import org.springframework.context.ApplicationEvent;

/**
 * 本地 Embedding 模型初始化就绪事件
 * <p>
 * /embedding-retry 可反复触发初始化，每次成功都会发布一次，监听方必须按幂等写法处理。
 */
public class EmbeddingReadyEvent extends ApplicationEvent {

    public EmbeddingReadyEvent(Object source) {
        super(source);
    }

    public static EmbeddingReadyEvent create() {
        return new EmbeddingReadyEvent("embedding-ready");
    }
}
