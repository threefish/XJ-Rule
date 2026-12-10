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

import cn.xjbpm.rule.repository.entity.AutomationEntity;
import cn.xjbpm.rule.repository.entity.AutomationRunEntity;

/**
 * 自动化在智能助手上跑一轮的入口。
 * <p>
 * 规则侧只负责抢占、状态流转与预算；真正开轮次、等待终态的实现由 service-agent 提供。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
public interface AutomationAgentRunner {

    /**
     * 同步跑完一轮并返回终态摘要；wait_for 挂起也算本轮成功。
     */
    RunOutcome run(AutomationEntity automation, AutomationRunEntity run, String sessionId, String owner);

    /**
     * @param iterations 父级模型调用次数，对外呈现为迭代轮次
     * @param waiting    本轮是否以挂起收尾
     */
    record RunOutcome(int iterations, boolean waiting) {
    }
}
