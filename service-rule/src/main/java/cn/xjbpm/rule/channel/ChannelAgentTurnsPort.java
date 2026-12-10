/**
 * Copyright 2025 threefish.
 * <p>
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 * <p>
 * http://www.apache.org/licenses/LICENSE-2.0
 */
package cn.xjbpm.rule.channel;

import cn.xjbpm.rule.dispatcher.RouteSubscriber;

/**
 * 命中「智能助手」路由后的无头执行入口，由 service-agent 提供实现。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
public interface ChannelAgentTurnsPort {

    /**
     * 开一轮。本方法立刻返回：入站回调线程不能抱着长连接等几分钟。
     *
     * @param onFinish 轮次结束时执行的动作（释放会话轮次占位）；挂起时也会执行一次
     */
    void start(ChannelTurnContext context, RouteSubscriber route, ChannelReplyPort port, Runnable onFinish);

    /**
     * 通道侧停止：按会话直接取消。
     */
    void stopSession(String sessionId);

    boolean isBusy(String sessionId);
}
