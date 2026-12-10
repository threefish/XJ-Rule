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
package cn.xjbpm.rule.agentx;

import io.agentscope.core.agent.RuntimeContext;
import io.agentscope.core.event.AgentEndEvent;
import io.agentscope.core.event.AgentEvent;
import io.agentscope.core.event.ToolResultEndEvent;
import io.agentscope.core.event.ToolResultTextDeltaEvent;
import io.agentscope.core.message.ContentBlock;
import io.agentscope.core.message.Msg;
import io.agentscope.core.message.MsgRole;
import io.agentscope.core.message.TextBlock;
import io.agentscope.core.message.ToolResultBlock;
import io.agentscope.core.message.ToolResultState;
import io.agentscope.core.message.ToolUseBlock;
import io.agentscope.core.model.ChatModelBase;
import io.agentscope.core.model.ChatResponse;
import io.agentscope.core.model.ChatUsage;
import io.agentscope.core.model.GenerateOptions;
import io.agentscope.core.model.ToolSchema;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.agentscope.core.state.InMemoryAgentStateStore;
import io.agentscope.core.tool.ToolBase;
import io.agentscope.core.tool.ToolCallParam;
import io.agentscope.core.tool.Toolkit;
import io.agentscope.extensions.jdbc.JdbcDistributedStore;
import io.agentscope.harness.agent.HarnessAgent;
import io.agentscope.harness.agent.subagent.SubagentDeclaration;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

import java.nio.file.Path;
import java.sql.Connection;
import java.sql.ResultSet;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Queue;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.function.Function;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * P0 兼容闸门：用脚本化假模型验证 AgentScope 2.0.4 内核在本项目 classpath 下可用。
 * <p>
 * 覆盖：工具注册与执行、计划模式只读/写工具行为、todo_write、子代理、JdbcDistributedStore 建表。
 * 这些能力是后续 P1–P5 的地基，任何一项失败都说明版本组合不可行。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
class AgentXP0KernelSmokeTest {

    @TempDir
    Path workspace;

    @Test
    void basicTurnExecutesCustomToolAndCompletes() {
        ScriptedModel model = new ScriptedModel("fake-basic");
        model.enqueue(List.of(useTool("call-1", "echo_tool", Map.of("text", "hello"))));
        model.enqueue(List.of(TextBlock.builder().text("final answer").build()));

        Toolkit toolkit = new Toolkit();
        toolkit.registerAgentTool(new StubTool("echo_tool", true, in -> "echo:" + in.get("text")));

        HarnessAgent agent = baseAgentBuilder(model, toolkit).build();

        List<AgentEvent> events = run(agent, "hi", "s-basic");

        assertEquals("echo:hello", toolDeltas(events).get("echo_tool"));
        assertEquals(ToolResultState.SUCCESS, toolStates(events).get("echo_tool"));
        assertEquals("final answer", finalText(events));
        assertTrue(events.stream().anyMatch(e -> e instanceof AgentEndEvent));
    }

    @Test
    void planModeAllowsReadOnlyAndDeniesWrites() {
        ScriptedModel model = new ScriptedModel("fake-plan");
        model.enqueue(List.of(useTool("call-1", "plan_enter", Map.of())));
        model.enqueue(List.of(useTool("call-2", "todo_write", Map.of(
                "todos", List.of(Map.of("content", "调查现状", "status", "in_progress"))))));
        model.enqueue(List.of(useTool("call-3", "echo_tool", Map.of("text", "safe"))));
        model.enqueue(List.of(useTool("call-4", "write_tool", Map.of())));
        model.enqueue(List.of(TextBlock.builder().text("plan finished").build()));

        Toolkit toolkit = new Toolkit();
        toolkit.registerAgentTool(new StubTool("echo_tool", true, in -> "echo:" + in.get("text")));
        toolkit.registerAgentTool(new StubTool("write_tool", false, in -> "written"));

        HarnessAgent agent = baseAgentBuilder(model, toolkit)
                .enablePlanMode(true)
                .enableTaskList()
                .build();

        List<AgentEvent> events = run(agent, "plan it", "s-plan");

        Map<String, ToolResultState> states = toolStates(events);
        Map<String, String> deltas = toolDeltas(events);
        assertEquals(ToolResultState.SUCCESS, states.get("plan_enter"),
                "plan_enter result: " + deltas.get("plan_enter"));
        assertEquals(ToolResultState.SUCCESS, states.get("todo_write"),
                "todo_write result: " + deltas.get("todo_write"));
        assertEquals(ToolResultState.SUCCESS, states.get("echo_tool"),
                "echo_tool result: " + deltas.get("echo_tool"));
        // 计划模式的拒绝不经过工具执行器，事件流里没有对应 ToolResult 事件，
        // 拒绝结果只回填进模型上下文；从假模型收到的消息里取证。
        ToolResultBlock denied = findToolResult(model.received(), "write_tool", ToolResultState.DENIED);
        assertNotNull(denied, "计划模式下写工具应被拒绝; states=" + states + ", deltas=" + deltas);
    }

    @Test
    void subagentSpawnReturnsChildResult() {
        ScriptedModel model = new ScriptedModel("fake-subagent");
        model.enqueue(List.of(useTool("call-1", "agent_spawn", Map.of(
                "agent_id", "smoke-child",
                "task", "reply with child-ok",
                "timeout_seconds", 20))));
        model.enqueue(List.of(TextBlock.builder().text("child-ok").build()));
        model.enqueue(List.of(TextBlock.builder().text("parent-final").build()));

        HarnessAgent agent = baseAgentBuilder(model, new Toolkit())
                .subagent(SubagentDeclaration.builder()
                        .name("smoke-child")
                        .description("P0 smoke subagent")
                        .steps(2)
                        .build())
                .build();

        List<AgentEvent> events = run(agent, "delegate", "s-subagent");

        Map<String, String> deltas = toolDeltas(events);
        assertEquals(ToolResultState.SUCCESS, toolStates(events).get("agent_spawn"),
                "agent_spawn result: " + deltas.get("agent_spawn"));
        assertTrue(deltas.get("agent_spawn").contains("child-ok"));
        // 子代理事件按设计平铺进父流，正文会同时包含子代理与父代理文本
        assertTrue(finalText(events).contains("parent-final"), "final text: " + finalText(events));
    }

    @Test
    void jdbcDistributedStoreCreatesFrameworkTables() throws Exception {
        JdbcDataSource dataSource = new JdbcDataSource();
        dataSource.setURL("jdbc:h2:mem:agentx_p0;DB_CLOSE_DELAY=-1");
        dataSource.setUser("sa");

        JdbcDistributedStore store = JdbcDistributedStore.create(dataSource);

        assertNotNull(store.agentStateStore());
        assertNotNull(store.baseStore());

        List<String> tables = new ArrayList<>();
        try (Connection connection = dataSource.getConnection();
             ResultSet rs = connection.getMetaData()
                     .getTables(null, null, "AGENTSCOPE%", new String[]{"TABLE"})) {
            while (rs.next()) {
                tables.add(rs.getString("TABLE_NAME"));
            }
        }
        assertFalse(tables.isEmpty(), "JdbcDistributedStore 应自动创建 agentscope_* 表");
        System.out.println("[P0] agentscope tables: " + tables);
    }

    private HarnessAgent.Builder baseAgentBuilder(ScriptedModel model, Toolkit toolkit) {
        return HarnessAgent.builder()
                .name("agentx-p0")
                .model(model)
                .toolkit(toolkit)
                .workspace(workspace)
                .stateStore(new InMemoryAgentStateStore())
                .disableMemoryTools()
                .disableMemoryHooks()
                .disableFilesystemTools()
                .disableShellTool()
                .disableWebTools()
                .disableCompaction();
    }

    /** 真实模型的工具调用同时带 input 与原始 JSON content，内核按 content 做参数校验，假模型必须一致。 */
    private static ToolUseBlock useTool(String id, String name, Map<String, Object> input) {
        try {
            String content = new ObjectMapper().writeValueAsString(input);
            return new ToolUseBlock(id, name, input, content, null);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private static List<AgentEvent> run(HarnessAgent agent, String text, String sessionId) {
        Msg msg = Msg.builder().role(MsgRole.USER).textContent(text).build();
        RuntimeContext context = RuntimeContext.builder()
                .userId("p0-smoke-user")
                .sessionId(sessionId)
                .build();
        List<AgentEvent> events = agent.streamEvents(msg, context)
                .collectList()
                .block(Duration.ofSeconds(60));
        assertNotNull(events, "事件流不应为空");
        return events;
    }

    private static Map<String, String> toolDeltas(List<AgentEvent> events) {
        Map<String, String> deltas = new LinkedHashMap<>();
        for (AgentEvent event : events) {
            if (event instanceof ToolResultTextDeltaEvent delta) {
                deltas.merge(delta.getToolCallName(), delta.getDelta(), String::concat);
            }
        }
        return deltas;
    }

    private static Map<String, ToolResultState> toolStates(List<AgentEvent> events) {
        Map<String, ToolResultState> states = new LinkedHashMap<>();
        for (AgentEvent event : events) {
            if (event instanceof ToolResultEndEvent end) {
                states.put(end.getToolCallName(), end.getState());
            }
        }
        return states;
    }

    private static ToolResultBlock findToolResult(List<List<Msg>> rounds, String toolName,
                                                  ToolResultState state) {
        for (List<Msg> round : rounds) {
            for (Msg msg : round) {
                if (msg.getContent() == null) {
                    continue;
                }
                for (ContentBlock block : msg.getContent()) {
                    if (block instanceof ToolResultBlock result
                            && toolName.equals(result.getName())
                            && result.getState() == state) {
                        return result;
                    }
                }
            }
        }
        return null;
    }

    private static String finalText(List<AgentEvent> events) {
        StringBuilder text = new StringBuilder();
        for (AgentEvent event : events) {
            if (event instanceof io.agentscope.core.event.TextBlockDeltaEvent delta) {
                text.append(delta.getDelta());
            }
        }
        return text.toString();
    }

    /** 脚本化模型：每次 stream 调用取一条预置响应，用于替代真实 LLM。 */
    static final class ScriptedModel extends ChatModelBase {

        private final String name;
        private final Queue<List<ContentBlock>> script = new ConcurrentLinkedQueue<>();
        private final List<List<Msg>> received = new java.util.concurrent.CopyOnWriteArrayList<>();

        ScriptedModel(String name) {
            this.name = name;
        }

        List<List<Msg>> received() {
            return received;
        }

        @SafeVarargs
        final void enqueue(List<ContentBlock>... responses) {
            script.addAll(List.of(responses));
        }

        @Override
        protected Flux<ChatResponse> doStream(List<Msg> messages, List<ToolSchema> tools,
                                              GenerateOptions options) {
            received.add(List.copyOf(messages));
            List<ContentBlock> blocks = script.poll();
            if (blocks == null) {
                blocks = List.of(TextBlock.builder().text("(script exhausted)").build());
            }
            return Flux.just(ChatResponse.builder()
                    .content(blocks)
                    .usage(new ChatUsage(10, 5, 0.01))
                    .finishReason("stop")
                    .build());
        }

        @Override
        public String getModelName() {
            return name;
        }
    }

    /** 最小工具桩：验证 ToolBase 的 readOnly 标记会被计划模式识别。 */
    static final class StubTool extends ToolBase {

        private final Function<Map<String, Object>, String> body;

        StubTool(String name, boolean readOnly, Function<Map<String, Object>, String> body) {
            super(ToolBase.builder()
                    .name(name)
                    .description("P0 smoke tool " + name)
                    .inputSchema(Map.of(
                            "type", "object",
                            "properties", Map.of("text", Map.of("type", "string"))))
                    .readOnly(readOnly)
                    .concurrencySafe(true));
            this.body = body;
        }

        @Override
        public Mono<ToolResultBlock> callAsync(ToolCallParam param) {
            return Mono.fromCallable(() -> ToolResultBlock.text(body.apply(param.getInput()))
                    .withIdAndName(param.getToolUseBlock().getId(),
                            param.getToolUseBlock().getName()));
        }
    }
}
