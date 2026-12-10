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
import cn.xjbpm.rule.mcp.converter.McpResponseConverter;
import cn.xjbpm.rule.mcp.tool.ExcuteLogToolHandler;
import cn.xjbpm.rule.mcp.tool.RuleFlowExecuteToolHandler;
import cn.xjbpm.rule.mcp.tool.RuleFlowManageToolHandler;
import cn.xjbpm.rule.service.UserContext;
import io.agentscope.core.message.ContentBlock;
import io.agentscope.core.message.TextBlock;
import io.agentscope.core.message.ToolResultBlock;
import io.agentscope.core.message.ToolResultState;
import io.agentscope.core.message.ToolUseBlock;
import io.agentscope.core.permission.PermissionBehavior;
import io.agentscope.core.permission.PermissionContextState;
import io.agentscope.core.permission.PermissionDecision;
import io.agentscope.core.tool.ToolCallParam;
import io.agentscope.core.tool.Toolkit;
import io.modelcontextprotocol.spec.McpSchema;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 规则流工具：注册项、只读标记、内部调用桥接与错误透传。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
class AgentXRuleFlowToolCatalogTest {

    private static final List<String> READ_ONLY_TOOLS = List.of(
            "query_ruleflow_result", "list_ruleflows", "get_ruleflow_definition",
            "validate_ruleflow_json", "query_execute_logs", "get_execute_log_detail");

    private static final List<String> WRITE_TOOLS = List.of("execute_ruleflow", "retry_ruleflow");

    @AfterEach
    void clearContext() {
        UserContext.clear();
    }

    @Test
    void registersRuleFlowToolsWithExplicitReadOnlyFlags() {
        Toolkit toolkit = toolkit(newCatalog(mock(RuleFlowExecuteToolHandler.class)));

        for (String name : READ_ONLY_TOOLS) {
            assertNotNull(toolkit.getTool(name), "缺少工具: " + name);
            assertTrue(toolkit.getTool(name).isReadOnly(), "查询类工具必须只读: " + name);
        }
        for (String name : WRITE_TOOLS) {
            assertNotNull(toolkit.getTool(name), "缺少工具: " + name);
            assertFalse(toolkit.getTool(name).isReadOnly(), "执行类工具不能标只读: " + name);
        }
    }

    @Test
    void executeRuleFlowDeclaresNoMandatoryApproval() {
        Toolkit toolkit = toolkit(newCatalog(mock(RuleFlowExecuteToolHandler.class)));

        PermissionDecision decision = ((AgentXTool) toolkit.getTool("execute_ruleflow"))
                .checkPermissions(Map.of("key", "FLOW"), PermissionContextState.builder().build())
                .block();

        assertEquals(PermissionBehavior.PASSTHROUGH, decision.getBehavior(),
                "内部 Agent 执行规则流不逐次审批");
    }

    @Test
    void executeBridgesHandlerWithInternalExchange() {
        UserContext.setCurrent(new UserContext.CurrentUser("alice", "USER", false));
        RuleFlowExecuteToolHandler handler = mock(RuleFlowExecuteToolHandler.class);
        when(handler.executeRuleFlow(isNull(), anyMap()))
                .thenReturn(McpResponseConverter.success(Map.of("status", "COMPLETED", "id", "1")));
        Toolkit toolkit = toolkit(newCatalog(handler));

        ToolResultBlock result = ((AgentXTool) toolkit.getTool("execute_ruleflow"))
                .callAsync(param("execute_ruleflow", Map.of("key", "FLOW", "variables", Map.of("orderNo", "X"))))
                .block();

        assertEquals(ToolResultState.SUCCESS, result.getState());
        assertTrue(text(result).contains("COMPLETED"), text(result));
        verify(handler).executeRuleFlow(isNull(),
                eq(Map.of("key", "FLOW", "variables", Map.of("orderNo", "X"))));
    }

    @Test
    void handlerErrorSurfacesAsToolError() {
        UserContext.setCurrent(new UserContext.CurrentUser("alice", "USER", false));
        RuleFlowExecuteToolHandler handler = mock(RuleFlowExecuteToolHandler.class);
        when(handler.executeRuleFlow(any(), any())).thenReturn(McpResponseConverter.error("规则流不存在: FLOW"));
        Toolkit toolkit = toolkit(newCatalog(handler));

        ToolResultBlock result = ((AgentXTool) toolkit.getTool("execute_ruleflow"))
                .callAsync(param("execute_ruleflow", Map.of("key", "FLOW")))
                .block();

        assertEquals(ToolResultState.ERROR, result.getState());
        assertTrue(text(result).contains("TOOL_ERROR"), text(result));
        assertTrue(text(result).contains("规则流不存在: FLOW"), text(result));
    }

    private static AgentXRuleFlowToolCatalog newCatalog(RuleFlowExecuteToolHandler executeHandler) {
        return new AgentXRuleFlowToolCatalog(executeHandler,
                mock(RuleFlowManageToolHandler.class), mock(ExcuteLogToolHandler.class));
    }

    private static Toolkit toolkit(AgentXRuleFlowToolCatalog catalog) {
        Toolkit toolkit = new Toolkit();
        catalog.register(toolkit, AgentXToolContext.capture("s1", "t1"));
        return toolkit;
    }

    private static ToolCallParam param(String name, Map<String, Object> input) {
        return ToolCallParam.builder()
                .toolUseBlock(new ToolUseBlock("call-1", name, input, "{}", null))
                .input(input)
                .build();
    }

    private static String text(ToolResultBlock block) {
        StringBuilder text = new StringBuilder();
        for (ContentBlock output : block.getOutput()) {
            if (output instanceof TextBlock textBlock) {
                text.append(textBlock.getText());
            }
        }
        return text.toString();
    }
}
