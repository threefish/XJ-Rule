/**
 * Copyright 2025 threefish.
 * <p>
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 * <p>
 * http://www.apache.org/licenses/LICENSE-2.0
 */
package cn.xjbpm.rule.init;

import cn.xjbpm.rule.properties.DeploymentProperties;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.InitializingBean;
import org.springframework.stereotype.Component;

/**
 * 多实例声明守卫。
 * <p>
 * 当前版本的状态分布是“单实例优先”：
 * <ul>
 *     <li>Quartz 使用 RAM JobStore，定时任务在每个实例各触发一次；</li>
 *     <li>聊天会话连接、SSE 缓冲、交互等待、取消标记都在进程内，重连必须落到同一实例；</li>
 *     <li>登录失败计数、LLM 用量预算、每用户并发限制都是进程内计数；</li>
 *     <li>系统配置表跨实例最多 30 秒收敛（版本轮询）。</li>
 * </ul>
 * 声明 {@code cluster} 但没有显式确认时直接启动失败，避免运维误以为已经具备多实例能力。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class DeploymentGuard implements InitializingBean {

    private final DeploymentProperties deploymentProperties;

    @Override
    public void afterPropertiesSet() {
        if (!deploymentProperties.isCluster()) {
            return;
        }
        if (!deploymentProperties.isAllowUnsafeCluster()) {
            throw new IllegalStateException("""
                    rule.deployment.mode=cluster 但当前版本没有外置分布式状态：
                    Quartz 调度、会话连接、SSE 缓冲、交互等待、取消标记与本地锁都在进程内，
                    多实例会导致定时任务重复触发、会话串线、SSE 重连失败。
                    若已自行外置这些状态并接受风险，请显式设置 rule.deployment.allow-unsafe-cluster=true。""");
        }
        log.error("以 rule.deployment.allow-unsafe-cluster=true 启动："
                + "必须使用粘性会话；系统配置表跨实例最多 30 秒收敛；SSE 不能跨实例重连；"
                + "登录失败计数、LLM 预算与并发限制按实例独立计算；"
                + "企业微信智能机器人协议上每个机器人只允许一条有效长连接，多实例会互相顶号（被顶的一侧停止重连，只有一台能收消息）");
    }
}
