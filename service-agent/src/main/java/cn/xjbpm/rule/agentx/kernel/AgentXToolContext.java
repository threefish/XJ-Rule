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
package cn.xjbpm.rule.agentx.kernel;

import cn.xjbpm.rule.agentx.knowledge.AgentXKnowledgeCitations;
import cn.xjbpm.rule.service.tool.ToolExecutionContext;

/**
 * 单轮工具执行上下文。
 * <p>
 * 必须在 HTTP 请求线程（登录态仍在）上捕获；工具在 reactor / 工具池线程执行时由
 * {@link ToolExecutionContext#callWith} 恢复身份、会话与计费归属。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
public record AgentXToolContext(String sessionId, String turnId, AgentXSelection selection,
                                ToolExecutionContext.Snapshot snapshot,
                                AgentXKnowledgeCitations knowledgeCitations) {

    /** 旧调用点只关心身份与选择，引用注册器按轮新建即可。 */
    public AgentXToolContext(String sessionId, String turnId, AgentXSelection selection,
                             ToolExecutionContext.Snapshot snapshot) {
        this(sessionId, turnId, selection, snapshot, new AgentXKnowledgeCitations());
    }

    public static AgentXToolContext capture(String sessionId, String turnId) {
        return capture(sessionId, turnId, AgentXSelection.empty());
    }

    public static AgentXToolContext capture(String sessionId, String turnId, AgentXSelection selection) {
        return new AgentXToolContext(sessionId, turnId,
                selection == null ? AgentXSelection.empty() : selection,
                ToolExecutionContext.capture(sessionId),
                new AgentXKnowledgeCitations());
    }
}
