/**
 * Copyright 2025 threefish.
 * <p>
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 * <p>
 * http://www.apache.org/licenses/LICENSE-2.0
 * <p>
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package cn.xjbpm.rule.service;

import cn.xjbpm.rule.vo.ApprovalMode;

/**
 * 渠道（IM 消息通道）审批模式归一化。
 * <p>
 * 渠道路由未配置审批模式时按 {@link ApprovalMode#SELECTIVE} 处理，
 * 避免“默认全自动”被提示注入直接利用；AgentX 的三档权限模式见
 * {@code cn.xjbpm.rule.agentx.permission.AgentXPermissionPolicy}。
 */
public final class ApprovalPolicy {

    private ApprovalPolicy() {
    }

    /**
     * 服务端最终审批模式：显式指定的模式原样生效，未指定时按 SELECTIVE 处理。
     *
     * @param requested 调用方请求的模式
     */
    public static ApprovalMode effectiveMode(ApprovalMode requested) {
        return requested == null ? ApprovalMode.SELECTIVE : requested;
    }
}
