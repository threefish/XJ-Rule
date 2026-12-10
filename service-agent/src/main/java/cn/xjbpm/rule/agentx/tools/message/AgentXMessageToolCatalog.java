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
package cn.xjbpm.rule.agentx.tools.message;

import cn.xjbpm.rule.agentx.kernel.AgentXTool;
import cn.xjbpm.rule.agentx.kernel.AgentXToolContext;
import cn.xjbpm.rule.agentx.tools.platform.AgentXMcpBridge;
import cn.xjbpm.rule.constant.ToolNames;
import cn.xjbpm.rule.mcp.tool.MessageToolHandler;
import cn.xjbpm.rule.service.RuleFlowToolDefinitions;
import io.agentscope.core.tool.Toolkit;
import io.modelcontextprotocol.server.McpSyncServerExchange;
import io.modelcontextprotocol.spec.McpSchema;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.function.BiFunction;

/**
 * 消息通道工具目录。
 * <p>
 * 把「消息推送」页面里用户自己配置的通道交给 Agent 使用：通道归属、启用状态与附件
 * 校验全部由 {@link MessageToolHandler} 按当前用户校验。列出通道只读；发送消息有外部
 * 副作用，按写工具参与选择性审批。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class AgentXMessageToolCatalog {

    private static final Set<String> TOOL_NAMES = Set.of(ToolNames.LIST_MESSAGE_CHANNELS, ToolNames.SEND_MESSAGE);

    private final MessageToolHandler messageToolHandler;

    public void register(Toolkit toolkit, AgentXToolContext context) {
        Map<String, BiFunction<McpSyncServerExchange, Map<String, Object>, McpSchema.CallToolResult>> handlers =
                new LinkedHashMap<>();
        handlers.put(ToolNames.LIST_MESSAGE_CHANNELS, messageToolHandler::listChannels);
        handlers.put(ToolNames.SEND_MESSAGE, messageToolHandler::sendMessage);

        for (RuleFlowToolDefinitions.ToolDef def : RuleFlowToolDefinitions.allDefinitions(false)) {
            if (!TOOL_NAMES.contains(def.name())) {
                continue;
            }
            toolkit.registerAgentTool(new MessageAgentXTool(context, def, handlers.get(def.name())));
        }
    }

    static final class MessageAgentXTool extends AgentXTool {

        private static final Set<String> READ_ONLY = Set.of(ToolNames.LIST_MESSAGE_CHANNELS);

        private final BiFunction<McpSyncServerExchange, Map<String, Object>, McpSchema.CallToolResult> handler;

        MessageAgentXTool(AgentXToolContext context, RuleFlowToolDefinitions.ToolDef def,
                          BiFunction<McpSyncServerExchange, Map<String, Object>, McpSchema.CallToolResult> handler) {
            super(READ_ONLY.contains(def.name())
                    ? Spec.readOnly(def.name(), def.description(), schema(def))
                    : Spec.write(def.name(), def.description(), schema(def)), context);
            this.handler = handler;
        }

        @Override
        protected String execute(Map<String, Object> input) {
            return AgentXMcpBridge.call(handler, input);
        }

        private static Map<String, Object> schema(RuleFlowToolDefinitions.ToolDef def) {
            Map<String, Object> schema = new LinkedHashMap<>();
            schema.put("type", "object");
            schema.put("properties", def.properties());
            if (def.required() != null && !def.required().isEmpty()) {
                schema.put("required", def.required());
            }
            return schema;
        }
    }
}
