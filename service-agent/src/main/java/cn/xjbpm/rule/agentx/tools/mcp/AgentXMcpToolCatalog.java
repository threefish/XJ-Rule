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
package cn.xjbpm.rule.agentx.tools.mcp;

import cn.xjbpm.rule.agentx.kernel.AgentXTool;
import cn.xjbpm.rule.agentx.kernel.AgentXToolContext;
import cn.xjbpm.rule.chat.dto.OpenAiChatRequest;
import cn.xjbpm.rule.service.McpClientManager;
import cn.xjbpm.rule.service.UserContext;
import io.agentscope.core.tool.Toolkit;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 外部 MCP 工具目录。
 * <p>
 * 只对管理员开放。执行严格按 {@code serverId + 原始工具名} 路由，
 * 不用前缀推断；外部工具的副作用无法从声明判断，统一按写工具处理（计划模式下不放行）。
 * 本轮选择里的 mcpServerKeys 非空时只注册所选服务器的工具。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class AgentXMcpToolCatalog {

    private final McpClientManager mcpClientManager;

    public void register(Toolkit toolkit, AgentXToolContext context) {
        UserContext.CurrentUser user = context.snapshot().user();
        if (user == null || !user.admin()) {
            return;
        }
        List<OpenAiChatRequest.ToolDefinition> definitions = mcpClientManager.getAllExternalToolDefinitions();
        int registered = 0;
        for (OpenAiChatRequest.ToolDefinition definition : definitions) {
            String name = toolName(definition);
            if (name == null) {
                continue;
            }
            McpClientManager.ExternalToolRoute route = mcpClientManager.resolveExternalToolRoute(name);
            if (route == null || !context.selection().allowsMcpServer(route.serverKey())) {
                continue;
            }
            toolkit.registerAgentTool(new McpAgentXTool(context, mcpClientManager, name, definition));
            registered++;
        }
        if (registered > 0) {
            log.debug("AgentX 注册外部 MCP 工具 {} 个，sessionId={}", registered, context.sessionId());
        }
    }

    static String toolName(OpenAiChatRequest.ToolDefinition definition) {
        if (definition == null || definition.getFunction() == null) {
            return null;
        }
        Object name = definition.getFunction().get("name");
        return name == null ? null : String.valueOf(name);
    }

    static final class McpAgentXTool extends AgentXTool {

        private final McpClientManager mcpClientManager;

        McpAgentXTool(AgentXToolContext context, McpClientManager mcpClientManager,
                      String name, OpenAiChatRequest.ToolDefinition definition) {
            super(spec(name, definition), context);
            this.mcpClientManager = mcpClientManager;
        }

        @Override
        protected String execute(Map<String, Object> input) {
            McpClientManager.ExternalToolRoute route = mcpClientManager.resolveExternalToolRoute(getName());
            if (route == null) {
                throw new IllegalArgumentException("外部 MCP 工具不可用: " + getName());
            }
            return mcpClientManager.executeTool(route.serverId(), route.originalName(), input);
        }

        @SuppressWarnings("unchecked")
        private static Spec spec(String name, OpenAiChatRequest.ToolDefinition definition) {
            Map<String, Object> function = definition.getFunction();
            Object description = function.get("description");
            Object parameters = function.get("parameters");
            Map<String, Object> schema = parameters instanceof Map
                    ? (Map<String, Object>) parameters
                    : Map.of("type", "object",
                    "properties", new LinkedHashMap<String, Object>());
            return Spec.write(name, description == null ? name : String.valueOf(description), schema);
        }
    }
}
