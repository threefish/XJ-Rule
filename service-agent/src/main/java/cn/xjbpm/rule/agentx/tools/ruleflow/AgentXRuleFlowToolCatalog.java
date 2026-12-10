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
package cn.xjbpm.rule.agentx.tools.ruleflow;

import cn.xjbpm.rule.agentx.kernel.AgentXTool;
import cn.xjbpm.rule.agentx.kernel.AgentXToolContext;
import cn.xjbpm.rule.agentx.tools.platform.AgentXMcpBridge;
import cn.xjbpm.rule.agentx.tools.platform.AgentXPlatformTool;
import cn.xjbpm.rule.constant.ToolNames;
import cn.xjbpm.rule.mcp.tool.ExcuteLogToolHandler;
import cn.xjbpm.rule.mcp.tool.RuleFlowExecuteToolHandler;
import cn.xjbpm.rule.mcp.tool.RuleFlowManageToolHandler;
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
 * 规则流工具目录：发现、执行、结果查询、重试与执行日志。
 * <p>
 * 复用 {@link RuleFlowExecuteToolHandler}、{@link RuleFlowManageToolHandler} 与
 * {@link ExcuteLogToolHandler}：授权（内部调用为全量主体）、节点白名单校验、产出文件注册都由
 * 处理器按当前身份完成，这里只声明只读属性并按共享定义注册。
 * 执行与重试声明为写工具，计划模式下由权限引擎自动拒绝，不逐次要求人工审批。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class AgentXRuleFlowToolCatalog {

    private static final Set<String> READ_ONLY = Set.of(
            ToolNames.QUERY_RULEFLOW_RESULT, ToolNames.LIST_RULEFLOWS, ToolNames.GET_RULEFLOW_DEFINITION,
            ToolNames.VALIDATE_RULEFLOW_JSON, ToolNames.QUERY_EXECUTE_LOGS, ToolNames.GET_EXECUTE_LOG_DETAIL);

    private static final Set<String> WRITE = Set.of(ToolNames.EXECUTE_RULEFLOW, ToolNames.RETRY_RULEFLOW);

    private static final Map<String, RuleFlowToolDefinitions.ToolDef> DEFINITIONS = definitions();

    private final RuleFlowExecuteToolHandler executeHandler;
    private final RuleFlowManageToolHandler manageHandler;
    private final ExcuteLogToolHandler logHandler;

    public void register(Toolkit toolkit, AgentXToolContext context) {
        Map<String, BiFunction<McpSyncServerExchange, Map<String, Object>, McpSchema.CallToolResult>> handlers =
                handlers();
        for (Map.Entry<String, RuleFlowToolDefinitions.ToolDef> entry : DEFINITIONS.entrySet()) {
            BiFunction<McpSyncServerExchange, Map<String, Object>, McpSchema.CallToolResult> handler =
                    handlers.get(entry.getKey());
            if (handler == null) {
                continue;
            }
            RuleFlowToolDefinitions.ToolDef def = entry.getValue();
            toolkit.registerAgentTool(new AgentXPlatformTool(
                    spec(def, READ_ONLY.contains(entry.getKey())), context,
                    input -> AgentXMcpBridge.call(handler, input)));
        }
        log.debug("AgentX 注册规则流工具 {} 个, sessionId={}", DEFINITIONS.size(), context.sessionId());
    }

    private Map<String, BiFunction<McpSyncServerExchange, Map<String, Object>, McpSchema.CallToolResult>> handlers() {
        Map<String, BiFunction<McpSyncServerExchange, Map<String, Object>, McpSchema.CallToolResult>> handlers =
                new LinkedHashMap<>();
        handlers.put(ToolNames.EXECUTE_RULEFLOW, executeHandler::executeRuleFlow);
        handlers.put(ToolNames.QUERY_RULEFLOW_RESULT, executeHandler::queryResult);
        handlers.put(ToolNames.RETRY_RULEFLOW, executeHandler::retryFlow);
        handlers.put(ToolNames.LIST_RULEFLOWS, manageHandler::listRuleFlows);
        handlers.put(ToolNames.GET_RULEFLOW_DEFINITION, manageHandler::getRuleFlowDefinition);
        handlers.put(ToolNames.VALIDATE_RULEFLOW_JSON, manageHandler::validateRuleFlowJson);
        handlers.put(ToolNames.QUERY_EXECUTE_LOGS, logHandler::queryLogs);
        handlers.put(ToolNames.GET_EXECUTE_LOG_DETAIL, logHandler::getLogDetail);
        return handlers;
    }

    private static Map<String, RuleFlowToolDefinitions.ToolDef> definitions() {
        Map<String, RuleFlowToolDefinitions.ToolDef> result = new LinkedHashMap<>();
        for (RuleFlowToolDefinitions.ToolDef def : RuleFlowToolDefinitions.allDefinitions(false)) {
            if (READ_ONLY.contains(def.name()) || WRITE.contains(def.name())) {
                result.put(def.name(), def);
            }
        }
        return Map.copyOf(result);
    }

    private static AgentXTool.Spec spec(RuleFlowToolDefinitions.ToolDef def, boolean readOnly) {
        Map<String, Object> schema = new LinkedHashMap<>();
        schema.put("type", "object");
        schema.put("properties", def.properties());
        if (def.required() != null && !def.required().isEmpty()) {
            schema.put("required", def.required());
        }
        return readOnly
                ? AgentXTool.Spec.readOnly(def.name(), def.description(), schema)
                : AgentXTool.Spec.write(def.name(), def.description(), schema);
    }
}
