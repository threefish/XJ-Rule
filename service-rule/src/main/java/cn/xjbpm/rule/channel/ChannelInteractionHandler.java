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

/**
 * 把 IM 里的一条文字答复翻译成智能助手侧交互的结果。
 * <p>
 * 入站路由只依赖该接口：没有智能助手模块时不会装配实现，路由在命中前就会因缺少依赖而不可用。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
public interface ChannelInteractionHandler {

    /**
     * @return 需要回到 IM 的话；null 表示本条消息已安静地答完，等智能助手后续给结论
     */
    String resolve(PendingInteraction pending, String text);

    /**
     * 用户要求停止本轮：审批改为拒绝、提问回填停止指令，让挂起的轮次自行收尾。
     */
    void stop(PendingInteraction pending);
}
