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
import cn.xjbpm.rule.agentx.kernel.AgentXTool;
import cn.xjbpm.rule.agentx.kernel.AgentXToolContext;
import cn.xjbpm.rule.agentx.kernel.AgentXToolkitFactory;
import cn.xjbpm.rule.constant.ToolNames;
import cn.xjbpm.rule.service.UserContext;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.agentscope.core.message.ContentBlock;
import io.agentscope.core.message.TextBlock;
import io.agentscope.core.message.ToolResultBlock;
import io.agentscope.core.message.ToolUseBlock;
import io.agentscope.core.tool.ToolBase;
import io.agentscope.core.tool.ToolCallParam;
import io.agentscope.core.tool.Toolkit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import reactor.core.publisher.Mono;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.IntFunction;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * repeat_tool：次数与间隔由服务端保证；只允许只读、非人工工具。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
class AgentXRepeatToolTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private AgentXToolkitFactory toolkitFactory;
    private Toolkit toolkit;
    private FakeTicker ticker;
    private AgentXToolContext context;

    @BeforeEach
    void setUp() {
        UserContext.setCurrent(new UserContext.CurrentUser("alice", "USER", false));
        context = AgentXToolContext.capture("s1", "t1");
        toolkitFactory = mock(AgentXToolkitFactory.class);
        toolkit = new Toolkit();
        when(toolkitFactory.build(any())).thenReturn(toolkit);
        ticker = new FakeTicker();
    }

    @AfterEach
    void clearContext() {
        UserContext.clear();
    }

    @Test
    void executesExactlyRequestedTimesAtStartInterval() throws Exception {
        StubTarget target = new StubTarget("read", true, false, "ok");
        toolkit.registerAgentTool(target);

        ToolResultBlock result = run(tool(new AgentXProperties()),
                input("read", 3, 2, Map.of("q", "x")));

        assertEquals("SUCCESS", result.getState().name());
        assertEquals(3, target.calls.get());
        assertEquals(Map.of("q", "x"), target.lastInput);
        assertEquals(List.of(2000L, 2000L), ticker.sleeps);
        JsonNode json = MAPPER.readTree(text(result));
        assertEquals("read", json.path("tool").asText());
        assertEquals(3, json.path("times").asInt());
        assertEquals(3, json.path("executed").asInt());
        assertEquals(3, json.path("succeeded").asInt());
        assertEquals(0, json.path("failed").asInt());
        assertEquals(3, json.path("rounds").size());
        assertFalse(json.has("stopped"));
    }

    @Test
    void invokesAgentXToolTargetsThroughNestedExecutionContext() {
        toolkit.registerAgentTool(new AgentXTool(AgentXTool.Spec.readOnly("read", "read",
                Map.of("type", "object", "properties", Map.of())), context) {
            @Override
            protected String execute(Map<String, Object> input) {
                return UserContext.getUsername();
            }
        });

        ToolResultBlock result = run(tool(new AgentXProperties()), input("read", 2, 1, Map.of()));

        assertTrue(text(result).contains("alice"), text(result));
    }

    @Test
    void defaultIntervalComesFromConfig() {
        StubTarget target = new StubTarget("read", true, false, "ok");
        toolkit.registerAgentTool(target);
        AgentXProperties properties = new AgentXProperties();
        properties.getRepeat().setDefaultIntervalSeconds(7);

        run(tool(properties), input("read", 2, null, Map.of()));

        assertEquals(List.of(7000L), ticker.sleeps);
    }

    @Test
    void writeTargetIsRejectedWithoutExecution() {
        StubTarget target = new StubTarget("write", false, false, "ok");
        toolkit.registerAgentTool(target);

        ToolResultBlock result = run(tool(new AgentXProperties()), input("write", 2, 1, Map.of()));

        assertEquals("ERROR", result.getState().name());
        assertTrue(text(result).contains("TOOL_BAD_ARGUMENT"), text(result));
        assertTrue(text(result).contains("不是只读工具"), text(result));
        assertEquals(0, target.calls.get());
    }

    @Test
    void externalTargetIsRejected() {
        toolkit.registerAgentTool(new StubTarget("ask", true, true, "ok"));

        ToolResultBlock result = run(tool(new AgentXProperties()), input("ask", 2, 1, Map.of()));

        assertTrue(text(result).contains("需要人工执行"), text(result));
    }

    @Test
    void suspendedAndDelegatedToolsAreRejected() {
        for (String name : List.of(ToolNames.REPEAT_TOOL, ToolNames.WAIT_FOR)) {
            ToolResultBlock result = run(tool(new AgentXProperties()), input(name, 2, 1, Map.of()));
            assertTrue(text(result).contains("不能重复调用"), name + " -> " + text(result));
        }
    }

    @Test
    void unknownTargetListsUsableReadOnlyTools() {
        toolkit.registerAgentTool(new StubTarget("read", true, false, "ok"));
        toolkit.registerAgentTool(new StubTarget("write", false, false, "ok"));

        ToolResultBlock result = run(tool(new AgentXProperties()), input("missing", 2, 1, Map.of()));

        assertTrue(text(result).contains("不存在"), text(result));
        assertTrue(text(result).contains("read"), text(result));
        assertFalse(text(result).contains("write"), text(result));
    }

    @Test
    void stopsAfterConsecutiveFailures() throws Exception {
        StubTarget target = new StubTarget("read", true, false, "boom", call -> false);
        toolkit.registerAgentTool(target);
        AgentXProperties properties = new AgentXProperties();
        properties.getRepeat().setMaxConsecutiveErrors(2);

        ToolResultBlock result = run(tool(properties), input("read", 5, 1, Map.of()));

        assertEquals(2, target.calls.get());
        JsonNode json = MAPPER.readTree(text(result));
        assertEquals(2, json.path("executed").asInt());
        assertEquals(2, json.path("failed").asInt());
        assertTrue(json.path("stopped").asBoolean());
        assertTrue(json.path("stopReason").asText().contains("连续失败"), json.toString());
    }

    @Test
    void continuesAfterTransientFailure() throws Exception {
        toolkit.registerAgentTool(new StubTarget("read", true, false, "boom", call -> call != 1));

        ToolResultBlock result = run(tool(new AgentXProperties()), input("read", 3, 1, Map.of()));

        JsonNode json = MAPPER.readTree(text(result));
        assertEquals(3, json.path("executed").asInt());
        assertEquals(2, json.path("succeeded").asInt());
        assertEquals(1, json.path("failed").asInt());
        assertFalse(json.has("stopped"));
        assertFalse(json.path("rounds").get(0).path("ok").asBoolean());
        assertTrue(json.path("rounds").get(1).path("ok").asBoolean());
    }

    @Test
    void longResultIsTruncated() throws Exception {
        toolkit.registerAgentTool(new StubTarget("read", true, false, "x".repeat(50)));
        AgentXProperties properties = new AgentXProperties();
        properties.getRepeat().setResultMaxChars(20);

        ToolResultBlock result = run(tool(properties), input("read", 1, 1, Map.of()));

        JsonNode round = MAPPER.readTree(text(result)).path("rounds").get(0);
        assertTrue(round.path("truncated").asBoolean());
        assertTrue(round.path("result").asText().length() < 50);
    }

    @Test
    void timesAndIntervalAreBounded() {
        ToolResultBlock tooMany = run(tool(new AgentXProperties()), input("read", 61, 1, Map.of()));
        assertTrue(text(tooMany).contains("times 必须在 1-60"), text(tooMany));

        ToolResultBlock tooFast = run(tool(new AgentXProperties()), input("read", 2, 0, Map.of()));
        assertTrue(text(tooFast).contains("intervalSeconds 必须在"), text(tooFast));

        verify(toolkitFactory, never()).build(any());
    }

    @Test
    void overlongEstimatedDurationIsRejectedUpfront() {
        AgentXProperties properties = new AgentXProperties();
        properties.getRepeat().setMaxTotalSeconds(60);

        ToolResultBlock result = run(tool(properties), input("read", 10, 10, Map.of()));

        assertTrue(text(result).contains("超过上限"), text(result));
    }

    @Test
    void stopsWhenRuntimeExceedsTotalBudget() throws Exception {
        StubTarget target = new StubTarget("read", true, false, "ok");
        target.ticker = ticker;
        target.costMs = 1500;
        toolkit.registerAgentTool(target);
        AgentXProperties properties = new AgentXProperties();
        properties.getRepeat().setMaxTotalSeconds(1);

        ToolResultBlock result = run(tool(properties), input("read", 2, 1, Map.of()));

        JsonNode json = MAPPER.readTree(text(result));
        assertEquals(1, json.path("executed").asInt());
        assertTrue(json.path("stopped").asBoolean());
        assertTrue(json.path("stopReason").asText().contains("总时长"), json.toString());
    }

    private AgentXRepeatTool tool(AgentXProperties properties) {
        return new AgentXRepeatTool(context, properties, toolkitFactory, MAPPER, ticker);
    }

    private Map<String, Object> input(String target, int times, Integer interval,
                                      Map<String, Object> arguments) {
        Map<String, Object> input = new LinkedHashMap<>();
        input.put("tool", target);
        input.put("times", times);
        if (interval != null) {
            input.put("intervalSeconds", interval);
        }
        input.put("arguments", arguments);
        return input;
    }

    private ToolResultBlock run(AgentXRepeatTool tool, Map<String, Object> input) {
        return tool.callAsync(ToolCallParam.builder()
                .toolUseBlock(new ToolUseBlock("call-1", AgentXRepeatTool.NAME, input))
                .input(input)
                .build()).block();
    }

    private static String text(ToolResultBlock block) {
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

    private static final class StubTarget extends ToolBase {

        private final IntFunction<Boolean> okByCall;
        private final String output;
        private final java.util.concurrent.atomic.AtomicInteger calls =
                new java.util.concurrent.atomic.AtomicInteger();
        private volatile Map<String, Object> lastInput;
        private FakeTicker ticker;
        private long costMs;

        StubTarget(String name, boolean readOnly, boolean external, String output) {
            this(name, readOnly, external, output, null);
        }

        StubTarget(String name, boolean readOnly, boolean external, String output,
                   IntFunction<Boolean> okByCall) {
            super(ToolBase.builder()
                    .name(name)
                    .description(name)
                    .inputSchema(Map.of("type", "object", "properties", Map.of()))
                    .readOnly(readOnly)
                    .concurrencySafe(true)
                    .externalTool(external));
            this.output = output;
            this.okByCall = okByCall;
        }

        @Override
        public Mono<ToolResultBlock> callAsync(ToolCallParam param) {
            int call = calls.incrementAndGet();
            lastInput = param.getInput();
            if (ticker != null && costMs > 0) {
                ticker.advance(costMs);
            }
            String id = param.getToolUseBlock().getId();
            boolean ok = okByCall == null || okByCall.apply(call);
            ToolResultBlock block = ok ? ToolResultBlock.text(output)
                    : ToolResultBlock.error(id, output);
            return Mono.just(block.withIdAndName(id, param.getToolUseBlock().getName()));
        }
    }

    static final class FakeTicker implements AgentXRepeatTool.Ticker {

        private final List<Long> sleeps = new ArrayList<>();
        private long now;

        @Override
        public long nanoTime() {
            return now;
        }

        @Override
        public void sleep(long millis) {
            sleeps.add(millis);
            now += millis * 1_000_000L;
        }

        void advance(long millis) {
            now += millis * 1_000_000L;
        }
    }
}