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

import cn.xjbpm.rule.agentx.artifact.AgentXArtifactService;
import cn.xjbpm.rule.agentx.config.AgentXProperties;
import cn.xjbpm.rule.agentx.memory.AgentXMemoryService;
import cn.xjbpm.rule.agentx.skill.AgentXSkillService;
import cn.xjbpm.rule.agentx.tools.mcp.AgentXMcpToolCatalog;
import cn.xjbpm.rule.agentx.tools.platform.AgentXPlatformToolCatalog;
import cn.xjbpm.rule.agentx.tools.plugin.AgentXPluginToolCatalog;
import cn.xjbpm.rule.agentx.tools.site.AgentXSiteToolCatalog;
import cn.xjbpm.rule.constant.ToolNames;
import cn.xjbpm.rule.service.UserContext;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.agentscope.core.message.ContentBlock;
import io.agentscope.core.message.TextBlock;
import io.agentscope.core.message.ToolResultBlock;
import io.agentscope.core.message.ToolResultState;
import io.agentscope.core.message.ToolUseBlock;
import io.agentscope.core.tool.ToolBase;
import io.agentscope.core.tool.ToolCallParam;
import io.agentscope.core.tool.Toolkit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.Map;
import java.util.function.Function;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;

/**
 * 工具适配基类：只读标记、身份注入、错误码。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
class AgentXToolTest {

    @AfterEach
    void clearContext() {
        UserContext.clear();
    }

    @Test
    void readOnlyFlagIsDeclaredExplicitly() {
        AgentXToolContext context = AgentXToolContext.capture("s1", "t1");

        assertTrue(new StubTool("read-tool", AgentXTool.Spec.readOnly("read-tool", "只读", schema()),
                context, input -> "ok").isReadOnly());
        assertFalse(new StubTool("write-tool", AgentXTool.Spec.write("write-tool", "写入", schema()),
                context, input -> "ok").isReadOnly());
    }

    @Test
    void builtinToolsDeclareReadOnlyExplicitly() {
        Toolkit toolkit = new AgentXToolkitFactory(new ObjectMapper(),
                mock(AgentXMemoryService.class), mock(AgentXSkillService.class),
                mock(AgentXPlatformToolCatalog.class),
                mock(cn.xjbpm.rule.agentx.tools.ruleflow.AgentXRuleFlowToolCatalog.class),
                mock(AgentXSiteToolCatalog.class),
                mock(cn.xjbpm.rule.agentx.tools.message.AgentXMessageToolCatalog.class),
                mock(AgentXPluginToolCatalog.class), mock(AgentXMcpToolCatalog.class),
                mock(AgentXArtifactService.class), mock(cn.xjbpm.rule.agentx.schedule.AgentXScheduleService.class),
                new AgentXProperties())
                .build(AgentXToolContext.capture("s1", "t1"));

        assertNotNull(toolkit.getTool("get_current_time"));
        assertTrue(toolkit.getTool("get_current_time").isReadOnly(),
                "计划模式只按 readOnly 放行，内置时间工具必须显式只读");
        assertNotNull(toolkit.getTool(ToolNames.REPEAT_TOOL));
        assertTrue(toolkit.getTool(ToolNames.REPEAT_TOOL).isReadOnly(),
                "重复调用只执行只读目标，自身必须只读");
        assertFalse(((ToolBase) toolkit.getTool(ToolNames.REPEAT_TOOL)).isConcurrencySafe(),
                "重复调用长时间占用轮次，不能让模型并行发起多份");
    }

    @Test
    void executesWithCapturedUserContext() {
        UserContext.setCurrent(new UserContext.CurrentUser("alice", "USER", false));
        AgentXToolContext context = AgentXToolContext.capture("s1", "t1");
        StubTool tool = new StubTool("who", AgentXTool.Spec.readOnly("who", "who", schema()),
                context, input -> UserContext.getUsername() + "@" + input.get("x"));

        ToolResultBlock result = tool.callAsync(param("call-1", "who", Map.of("x", "1"))).block();

        assertEquals(ToolResultState.SUCCESS, result.getState());
        assertEquals("alice@1", text(result));
    }

    @Test
    void missingUserContextFailsClosed() {
        AgentXToolContext context = AgentXToolContext.capture("s1", "t1");
        StubTool tool = new StubTool("who", AgentXTool.Spec.readOnly("who", "who", schema()),
                context, input -> {
                    throw new AssertionError("缺少用户上下文时不应执行工具体");
                });

        ToolResultBlock result = tool.callAsync(param("call-1", "who", Map.of())).block();

        assertEquals(ToolResultState.ERROR, result.getState());
        assertTrue(text(result).contains("TOOL_CONTEXT_MISSING"), text(result));
    }

    @Test
    void illegalArgumentMapsToBadArgument() {
        UserContext.setCurrent(new UserContext.CurrentUser("alice", "USER", false));
        StubTool tool = new StubTool("bad", AgentXTool.Spec.write("bad", "bad", schema()),
                AgentXToolContext.capture("s1", "t1"), input -> {
                    throw new IllegalArgumentException("缺少参数 x");
                });

        ToolResultBlock result = tool.callAsync(param("call-1", "bad", Map.of())).block();

        assertEquals(ToolResultState.ERROR, result.getState());
        assertTrue(text(result).contains("TOOL_BAD_ARGUMENT"), text(result));
    }

    @Test
    void unexpectedErrorMapsToToolError() {
        UserContext.setCurrent(new UserContext.CurrentUser("alice", "USER", false));
        StubTool tool = new StubTool("boom", AgentXTool.Spec.write("boom", "boom", schema()),
                AgentXToolContext.capture("s1", "t1"), input -> {
                    throw new IllegalStateException("数据库连接失败");
                });

        ToolResultBlock result = tool.callAsync(param("call-1", "boom", Map.of())).block();

        assertEquals(ToolResultState.ERROR, result.getState());
        assertTrue(text(result).contains("TOOL_ERROR"), text(result));
        assertTrue(text(result).contains("数据库连接失败"), text(result));
    }

    private static Map<String, Object> schema() {
        return Map.of("type", "object", "properties", Map.of());
    }

    private static ToolCallParam param(String id, String name, Map<String, Object> input) {
        return ToolCallParam.builder()
                .toolUseBlock(new ToolUseBlock(id, name, input, "{}", null))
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

    static final class StubTool extends AgentXTool {

        private final Function<Map<String, Object>, String> body;

        StubTool(String name, Spec spec, AgentXToolContext context,
                 Function<Map<String, Object>, String> body) {
            super(spec, context);
            this.body = body;
        }

        @Override
        protected String execute(Map<String, Object> input) {
            return body.apply(input);
        }
    }
}
