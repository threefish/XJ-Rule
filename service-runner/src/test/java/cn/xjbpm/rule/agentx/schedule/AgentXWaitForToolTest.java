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
package cn.xjbpm.rule.agentx.schedule;

import cn.xjbpm.rule.agentx.config.AgentXProperties;
import cn.xjbpm.rule.agentx.kernel.AgentXSelection;
import cn.xjbpm.rule.agentx.kernel.AgentXToolContext;
import cn.xjbpm.rule.agentx.kernel.AgentXToolkitFactory;
import cn.xjbpm.rule.repository.entity.AgentXJobEntity;
import cn.xjbpm.rule.service.UserContext;
import cn.xjbpm.rule.service.tool.ToolExecutionContext;
import io.agentscope.core.message.ContentBlock;
import io.agentscope.core.message.TextBlock;
import io.agentscope.core.message.ToolResultBlock;
import io.agentscope.core.message.ToolUseBlock;
import io.agentscope.core.tool.ToolBase;
import io.agentscope.core.tool.ToolCallParam;
import io.agentscope.core.tool.ToolSuspendException;
import io.agentscope.core.tool.Toolkit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * wait_for：探针必须只读且非外部，登记成功才挂起；归属缺失与写工具都拒绝。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
class AgentXWaitForToolTest {

    private AgentXScheduleService scheduleService;
    private AgentXToolkitFactory toolkitFactory;
    private Toolkit toolkit;
    private AgentXWaitForTool tool;

    @BeforeEach
    void setUp() {
        scheduleService = mock(AgentXScheduleService.class);
        toolkitFactory = mock(AgentXToolkitFactory.class);
        toolkit = new Toolkit();
        when(toolkitFactory.build(any())).thenReturn(toolkit);
        AgentXJobEntity job = new AgentXJobEntity();
        job.setJobId("job-1");
        job.setProbeTool("query_db");
        when(scheduleService.createWait(any(), any(), anyString())).thenReturn(job);
        tool = new AgentXWaitForTool(context("alice"), new AgentXProperties(), scheduleService, toolkitFactory);
    }

    @Test
    void readOnlyProbeRegistersJobAndSuspends() {
        toolkit.registerAgentTool(new StubProbe("query_db", true, false));

        assertThrows(ToolSuspendException.class, () -> tool.callAsync(param()).block());

        ArgumentCaptor<AgentXScheduleService.WaitSpec> spec =
                ArgumentCaptor.forClass(AgentXScheduleService.WaitSpec.class);
        verify(scheduleService).createWait(any(), spec.capture(), anyString());
        assertEquals("query_db", spec.getValue().probeTool());
        assertEquals("DONE", spec.getValue().until().value());
        assertEquals(10, spec.getValue().intervalSeconds());
    }

    @Test
    void defaultIntervalComesFromPropertiesWhenModelOmitsIt() {
        AgentXProperties properties = new AgentXProperties();
        properties.setJobDefaultIntervalSeconds(25);
        AgentXWaitForTool custom = new AgentXWaitForTool(context("alice"), properties,
                scheduleService, toolkitFactory);
        toolkit.registerAgentTool(new StubProbe("query_db", true, false));

        Map<String, Object> input = Map.of(
                "tool", "query_db",
                "arguments", Map.of("sql", "select 1"),
                "until", Map.of("path", "$.status", "op", "eq", "value", "DONE"));
        ToolCallParam param = ToolCallParam.builder()
                .toolUseBlock(new ToolUseBlock("call-1", AgentXWaitForTool.NAME, input))
                .input(input)
                .build();

        assertThrows(ToolSuspendException.class, () -> custom.callAsync(param).block());

        ArgumentCaptor<AgentXScheduleService.WaitSpec> spec =
                ArgumentCaptor.forClass(AgentXScheduleService.WaitSpec.class);
        verify(scheduleService).createWait(any(), spec.capture(), anyString());
        assertEquals(25, spec.getValue().intervalSeconds());
    }

    @Test
    void repeatToolCannotBeProbe() {
        toolkit.registerAgentTool(new StubProbe(AgentXRepeatTool.NAME, true, false));
        Map<String, Object> input = Map.of(
                "tool", AgentXRepeatTool.NAME,
                "arguments", Map.of("tool", "query_db", "times", 2),
                "until", Map.of("path", "$.status", "op", "eq", "value", "DONE"),
                "intervalSeconds", 10);
        ToolCallParam param = ToolCallParam.builder()
                .toolUseBlock(new ToolUseBlock("call-1", AgentXWaitForTool.NAME, input))
                .input(input)
                .build();

        ToolResultBlock result = tool.callAsync(param).block();

        assertTrue(text(result).contains("不能用"), text(result));
        verify(scheduleService, never()).createWait(any(), any(), anyString());
    }

    @Test
    void writeProbeIsRejectedWithoutCreatingJob() {
        toolkit.registerAgentTool(new StubProbe("query_db", false, false));

        ToolResultBlock result = tool.callAsync(param()).block();

        assertEquals("ERROR", result.getState().name());
        assertTrue(text(result).contains("不是只读工具"), text(result));
        verify(scheduleService, never()).createWait(any(), any(), anyString());
    }

    @Test
    void externalProbeIsRejected() {
        toolkit.registerAgentTool(new StubProbe("query_db", true, true));

        ToolResultBlock result = tool.callAsync(param()).block();

        assertTrue(text(result).contains("需要人工执行"), text(result));
    }

    @Test
    void unknownProbeListsAvailableReadOnlyTools() {
        toolkit.registerAgentTool(new StubProbe("list_things", true, false));

        ToolResultBlock result = tool.callAsync(param()).block();

        assertTrue(text(result).contains("不存在"), text(result));
        assertTrue(text(result).contains("list_things"), text(result));
    }

    @Test
    void ownershipFailureIsReturnedAsToolError() {
        AgentXWaitForTool anonymous = new AgentXWaitForTool(context(null), new AgentXProperties(),
                scheduleService, toolkitFactory);
        toolkit.registerAgentTool(new StubProbe("query_db", true, false));
        when(scheduleService.createWait(any(), any(), anyString()))
                .thenThrow(new IllegalStateException("缺少用户身份，无法登记作业"));

        ToolResultBlock result = anonymous.callAsync(param()).block();

        assertTrue(text(result).contains("TOOL_BAD_ARGUMENT"), text(result));
        assertTrue(text(result).contains("缺少用户身份"), text(result));
    }

    private ToolCallParam param() {
        Map<String, Object> input = Map.of(
                "tool", "query_db",
                "arguments", Map.of("sql", "select 1"),
                "until", Map.of("path", "$.status", "op", "eq", "value", "DONE"),
                "intervalSeconds", 10);
        return ToolCallParam.builder()
                .toolUseBlock(new ToolUseBlock("call-1", AgentXWaitForTool.NAME, input))
                .input(input)
                .build();
    }

    private AgentXToolContext context(String username) {
        UserContext.CurrentUser user = username == null
                ? null : new UserContext.CurrentUser(username, "USER", false);
        return new AgentXToolContext("s1", "t1", AgentXSelection.empty(),
                new ToolExecutionContext.Snapshot("s1", user, null, Map.of()));
    }

    private String text(ToolResultBlock block) {
        StringBuilder sb = new StringBuilder();
        List<ContentBlock> output = block.getOutput();
        if (output != null) {
            for (ContentBlock content : output) {
                if (content instanceof TextBlock textBlock) {
                    sb.append(textBlock.getText());
                }
            }
        }
        return sb.toString();
    }

    private static final class StubProbe extends ToolBase {

        StubProbe(String name, boolean readOnly, boolean external) {
            super(ToolBase.builder()
                    .name(name)
                    .description(name)
                    .inputSchema(Map.of("type", "object", "properties", Map.of()))
                    .readOnly(readOnly)
                    .concurrencySafe(true)
                    .externalTool(external));
        }
    }
}
