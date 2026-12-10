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
package cn.xjbpm.rule.agentx.tools.platform;

import cn.xjbpm.rule.agentx.kernel.AgentXTool;
import cn.xjbpm.rule.agentx.kernel.AgentXToolContext;
import io.agentscope.core.permission.PermissionContextState;
import io.agentscope.core.permission.PermissionDecision;
import reactor.core.publisher.Mono;

import java.util.Map;
import java.util.function.Function;

/**
 * 以委托方式实现的平台工具，避免为每个处理器单独建类。
 * <p>
 * {@code approvalReason} 非空表示每次调用都必须人工审批（数据库写/DDL）。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
public class AgentXPlatformTool extends AgentXTool {

    private final Function<Map<String, Object>, String> body;
    private final String approvalReason;

    public AgentXPlatformTool(Spec spec, AgentXToolContext context, Function<Map<String, Object>, String> body) {
        this(spec, context, body, null);
    }

    public AgentXPlatformTool(Spec spec, AgentXToolContext context,
                              Function<Map<String, Object>, String> body, String approvalReason) {
        super(spec, context);
        this.body = body;
        this.approvalReason = approvalReason;
    }

    @Override
    protected String execute(Map<String, Object> input) {
        return body.apply(input);
    }

    @Override
    protected Mono<PermissionDecision> permissionDecision(Map<String, Object> toolInput,
                                                          PermissionContextState context) {
        if (approvalReason == null) {
            return super.permissionDecision(toolInput, context);
        }
        return Mono.just(PermissionDecision.ask(approvalReason));
    }
}
