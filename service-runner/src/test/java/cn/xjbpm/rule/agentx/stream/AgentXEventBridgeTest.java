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
package cn.xjbpm.rule.agentx.stream;

import cn.xjbpm.rule.agentx.analytics.AgentXDispatchRecorder;
import cn.xjbpm.rule.agentx.analytics.AgentXToolCallRecorder;
import cn.xjbpm.rule.agentx.artifact.AgentXArtifactService;
import cn.xjbpm.rule.agentx.config.AgentXProperties;
import cn.xjbpm.rule.agentx.kernel.AgentXContextBreakdown;
import cn.xjbpm.rule.agentx.session.AgentXSessionService;
import cn.xjbpm.rule.agentx.session.AgentXTurnService;
import cn.xjbpm.rule.repository.AgentXJobRepository;
import cn.xjbpm.rule.repository.SubagentDefinitionRepository;
import cn.xjbpm.rule.repository.entity.AgentXArtifactEntity;
import cn.xjbpm.rule.repository.entity.AgentXJobEntity;
import cn.xjbpm.rule.repository.entity.AgentXSessionEntity;
import cn.xjbpm.rule.repository.entity.SubagentDefinitionEntity;
import cn.xjbpm.rule.service.ChatFileAttachmentService;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.agentscope.core.event.AgentEndEvent;
import io.agentscope.core.event.AgentStartEvent;
import io.agentscope.core.event.ModelCallEndEvent;
import io.agentscope.core.event.RequireExternalExecutionEvent;
import io.agentscope.core.event.RequireUserConfirmEvent;
import io.agentscope.core.event.SubagentExposedEvent;
import io.agentscope.core.event.TextBlockDeltaEvent;
import io.agentscope.core.event.TextBlockEndEvent;
import io.agentscope.core.event.TextBlockStartEvent;
import io.agentscope.core.event.ThinkingBlockDeltaEvent;
import io.agentscope.core.event.ToolCallDeltaEvent;
import io.agentscope.core.event.ToolCallEndEvent;
import io.agentscope.core.event.ToolCallStartEvent;
import io.agentscope.core.event.ToolResultEndEvent;
import io.agentscope.core.event.ToolResultStartEvent;
import io.agentscope.core.event.ToolResultTextDeltaEvent;
import io.agentscope.core.message.ToolResultState;
import io.agentscope.core.message.ToolUseBlock;
import io.agentscope.core.model.ChatUsage;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 事件桥三条不变量：父代理正文才进缓冲、token 汇总全部来源、checkpoint 不重不漏。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
class AgentXEventBridgeTest {

    private AgentXEventPublisher publisher;
    private AgentXTurnService turnService;
    private AgentXSessionService sessionService;
    private cn.xjbpm.rule.agentx.compaction.AgentXCompactionService compactionService;
    private AgentXProperties properties;
    private AgentXJobRepository jobRepository;
    private AgentXArtifactService artifactService;
    private SubagentDefinitionRepository subagentRepository;
    private ChatFileAttachmentService chatFileAttachmentService;
    private AgentXToolCallRecorder toolCallRecorder;
    private AgentXDispatchRecorder dispatchRecorder;
    private List<Emitted> emitted;
    private AgentXRunContext context;

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        publisher = mock(AgentXEventPublisher.class);
        turnService = mock(AgentXTurnService.class);
        sessionService = mock(AgentXSessionService.class);
        compactionService = mock(cn.xjbpm.rule.agentx.compaction.AgentXCompactionService.class);
        jobRepository = mock(AgentXJobRepository.class);
        artifactService = mock(AgentXArtifactService.class);
        subagentRepository = mock(SubagentDefinitionRepository.class);
        chatFileAttachmentService = mock(ChatFileAttachmentService.class);
        toolCallRecorder = mock(AgentXToolCallRecorder.class);
        dispatchRecorder = mock(AgentXDispatchRecorder.class);
        when(subagentRepository.findByAgentKey(anyString())).thenReturn(java.util.Optional.empty());
        AgentXSessionEntity session = new AgentXSessionEntity();
        session.setOwnerId("alice");
        when(sessionService.require(anyString())).thenReturn(session);
        properties = new AgentXProperties();
        properties.setCheckpointIntervalMs(60_000);
        properties.setCheckpointBytes(100_000);
        emitted = new ArrayList<>();
        when(publisher.emit(anyString(), anyString(), anyString(), anyMap())).thenAnswer(invocation -> {
            emitted.add(new Emitted(invocation.getArgument(2), new LinkedHashMap<>(invocation.getArgument(3))));
            return new AgentXEventRecord(1L, invocation.getArgument(0), invocation.getArgument(1),
                    invocation.getArgument(2), "{}", java.time.LocalDateTime.now());
        });
        context = new AgentXRunContext("s1", "t1",
                new AgentXTurnBuffer(properties.getCheckpointIntervalMs(), properties.getCheckpointBytes()));
    }

    @Test
    void parentTextIsBufferedChildTextIsOnlyEmitted() {
        bridge().onEvent(context, new TextBlockDeltaEvent("r1", "b1", "你好"));

        TextBlockDeltaEvent child = new TextBlockDeltaEvent("r1", "b2", "子代理正文");
        child.withSource("sub-1");
        bridge().onEvent(context, child);

        assertEquals("你好", context.getBuffer().text());
        List<Emitted> deltas = events(AgentXEventType.TEXT_DELTA);
        assertEquals(2, deltas.size());
        assertEquals("你好", deltas.get(0).payload().get("delta"));
        assertEquals("子代理正文", deltas.get(1).payload().get("delta"));
        assertEquals("sub-1", deltas.get(1).payload().get("source"));
        assertFalse(deltas.get(0).payload().containsKey("source"));
    }

    @Test
    void thinkingOnlyBuffersParent() {
        bridge().onEvent(context, new ThinkingBlockDeltaEvent("r1", "b1", "思考中"));
        ThinkingBlockDeltaEvent child = new ThinkingBlockDeltaEvent("r1", "b2", "子思考");
        child.withSource("sub-1");
        bridge().onEvent(context, child);

        assertEquals("思考中", context.getBuffer().thinking());
        assertEquals(2, events(AgentXEventType.THINKING_DELTA).size());
    }

    @Test
    void textBlockEndCheckpointsOnceAndOnlyWhenNewText() {
        bridge().onEvent(context, new TextBlockDeltaEvent("r1", "b1", "第一段"));
        bridge().onEvent(context, new TextBlockEndEvent("r1", "b1"));
        bridge().onEvent(context, new TextBlockEndEvent("r1", "b1"));

        List<Emitted> checkpoints = events(AgentXEventType.TEXT_CHECKPOINT);
        assertEquals(1, checkpoints.size(), "重复的块结束不应重复落 checkpoint");
        assertEquals("第一段", checkpoints.get(0).payload().get("text"));

        bridge().onEvent(context, new TextBlockDeltaEvent("r1", "b2", "第二段"));
        bridge().onEvent(context, new TextBlockEndEvent("r1", "b2"));
        assertEquals(2, events(AgentXEventType.TEXT_CHECKPOINT).size());
        assertEquals("第一段第二段", events(AgentXEventType.TEXT_CHECKPOINT).get(1).payload().get("text"));
    }

    @Test
    void toolResultIsBufferedAndTruncatedAtEnd() {
        properties.setToolResultPersistLimit(6);
        bridge().onEvent(context, new ToolCallStartEvent("r1", "call-1", "query_db"));
        bridge().onEvent(context, new ToolCallEndEvent("r1", "call-1", "query_db"));
        bridge().onEvent(context, new ToolResultStartEvent("r1", "call-1", "query_db"));
        bridge().onEvent(context, new ToolResultTextDeltaEvent("r1", "call-1", "query_db", "abc"));
        bridge().onEvent(context, new ToolResultTextDeltaEvent("r1", "call-1", "query_db", "defgh"));
        bridge().onEvent(context, new ToolResultEndEvent("r1", "call-1", "query_db", ToolResultState.SUCCESS));

        assertEquals(List.of(AgentXEventType.TOOL_CALL_START, AgentXEventType.TOOL_CALL_END,
                        AgentXEventType.TOOL_RESULT_START, AgentXEventType.TOOL_RESULT_DELTA,
                        AgentXEventType.TOOL_RESULT_DELTA, AgentXEventType.TOOL_RESULT_END),
                emitted.stream().map(Emitted::type).toList());
        Emitted end = events(AgentXEventType.TOOL_RESULT_END).get(0);
        assertEquals("SUCCESS", end.payload().get("state"));
        String result = String.valueOf(end.payload().get("result"));
        assertTrue(result.startsWith("abcdef"), result);
        assertTrue(result.contains("已截断"), result);
        assertTrue(result.contains("共 8 字符"), result);
    }

    @Test
    void tokenUsageAggregatesParentAndChild() {
        bridge().onEvent(context, new ModelCallEndEvent("r1", new ChatUsage(10, 5, 0.01)));
        ModelCallEndEvent child = new ModelCallEndEvent("r2", new ChatUsage(7, 3, 0.01));
        child.withSource("sub-1");
        bridge().onEvent(context, child);

        assertEquals(17, context.getTokensIn().get());
        assertEquals(8, context.getTokensOut().get());
        verify(turnService).addUsage("t1", 10, 5);
        verify(turnService).addUsage("t1", 7, 3);
        assertEquals(2, events(AgentXEventType.CONTEXT_USAGE).size());
        assertEquals("sub-1", events(AgentXEventType.CONTEXT_USAGE).get(1).payload().get("source"));
    }

    @Test
    @SuppressWarnings("unchecked")
    void contextUsageCarriesCalibratedBreakdown() {
        context.setRequestBreakdown(new AgentXContextBreakdown.Estimate(100, 200, 50, 150, 4));
        bridge().onEvent(context, new ModelCallEndEvent("r1", new ChatUsage(1000, 5, 0.01)));

        Emitted usage = events(AgentXEventType.CONTEXT_USAGE).get(0);
        assertEquals(4, usage.payload().get("skillCount"));
        Map<String, Object> breakdown = (Map<String, Object>) usage.payload().get("breakdown");
        assertEquals(500, breakdown.get("other"));
        assertEquals(1000, breakdown.values().stream().mapToInt(value -> (Integer) value).sum());
    }

    @Test
    void contextUsageCarriesLearnedWindowFromSuccessfulCall() {
        when(compactionService.observeSuccessfulCall("s1", 1000, 5)).thenReturn(160000);

        bridge().onEvent(context, new ModelCallEndEvent("r1", new ChatUsage(1000, 5, 0.01)));

        assertEquals(160000, events(AgentXEventType.CONTEXT_USAGE).get(0).payload().get("window"));
        verify(compactionService).observeSuccessfulCall("s1", 1000, 5);
    }

    @Test
    @SuppressWarnings("unchecked")
    void contextUsageFallsBackToEstimateWithoutRealUsage() {
        context.setRequestBreakdown(new AgentXContextBreakdown.Estimate(10, 20, 30, 40, 2));
        bridge().onEvent(context, new ModelCallEndEvent("r1", null));

        Emitted usage = events(AgentXEventType.CONTEXT_USAGE).get(0);
        assertEquals(true, usage.payload().get("estimated"));
        assertEquals(100, usage.payload().get("inputTokens"));
        assertEquals(2, usage.payload().get("skillCount"));
        Map<String, Object> breakdown = (Map<String, Object>) usage.payload().get("breakdown");
        assertEquals(0, breakdown.get("other"));
    }

    @Test
    void usageIsStampedOnLatestParentResponseBlock() {
        bridge().onEvent(context, new TextBlockStartEvent("r1", "b1"));
        bridge().onEvent(context, new TextBlockDeltaEvent("r1", "b1", "第一段"));
        bridge().onEvent(context, new TextBlockEndEvent("r1", "b1"));
        bridge().onEvent(context, new ModelCallEndEvent("r1", new ChatUsage(10, 5, 0.01)));

        // 纯工具轮没有新正文，用量不重复贴到旧正文
        bridge().onEvent(context, new ModelCallEndEvent("r2", new ChatUsage(7, 3, 0.01)));
        // 子代理的用量日志照常汇总，但不贴主消息正文
        ModelCallEndEvent child = new ModelCallEndEvent("r3", new ChatUsage(9, 4, 0.01));
        child.withSource("sub-1");
        bridge().onEvent(context, child);

        bridge().onEvent(context, new TextBlockStartEvent("r4", "b2"));
        bridge().onEvent(context, new TextBlockDeltaEvent("r4", "b2", "第二段"));
        bridge().onEvent(context, new TextBlockEndEvent("r4", "b2"));
        bridge().onEvent(context, new ModelCallEndEvent("r4", new ChatUsage(20, 8, 0.01)));

        List<Map<String, Object>> responses = context.blocksSnapshot().stream()
                .filter(block -> "response".equals(block.get("type")))
                .toList();
        assertEquals(2, responses.size());
        assertEquals(Map.of("inputTokens", 10, "outputTokens", 5, "totalTokens", 15),
                responses.get(0).get("usage"));
        assertEquals(Map.of("inputTokens", 20, "outputTokens", 8, "totalTokens", 28),
                responses.get(1).get("usage"));
    }

    @Test
    void reusedBlockIdAfterToolCallStartsNewResponseBlock() {
        // 框架每次模型调用都会从 "text" 重新编号正文块；工具前后两段文本必须各自成块
        bridge().onEvent(context, new TextBlockStartEvent("r1", "text"));
        bridge().onEvent(context, new TextBlockDeltaEvent("r1", "text", "主人，我先查一下："));
        bridge().onEvent(context, new TextBlockEndEvent("r1", "text"));
        bridge().onEvent(context, new ModelCallEndEvent("r1", new ChatUsage(100, 10, 0.01)));
        bridge().onEvent(context, new ToolCallStartEvent("r2", "call-1", "list_db_connections"));
        bridge().onEvent(context, new ToolResultEndEvent("r2", "call-1", "list_db_connections",
                ToolResultState.SUCCESS));
        bridge().onEvent(context, new TextBlockStartEvent("r2", "text"));
        bridge().onEvent(context, new TextBlockDeltaEvent("r2", "text", "共 1 个连接。"));
        bridge().onEvent(context, new TextBlockEndEvent("r2", "text"));
        bridge().onEvent(context, new ModelCallEndEvent("r2", new ChatUsage(200, 20, 0.01)));

        List<Map<String, Object>> blocks = context.blocksSnapshot();
        assertEquals(List.of("response", "tool_call", "response"),
                blocks.stream().map(block -> block.get("type")).toList());
        assertEquals("主人，我先查一下：", blocks.get(0).get("content"));
        assertEquals("共 1 个连接。", blocks.get(2).get("content"));
        assertEquals(Map.of("inputTokens", 100, "outputTokens", 10, "totalTokens", 110),
                blocks.get(0).get("usage"));
        assertEquals(Map.of("inputTokens", 200, "outputTokens", 20, "totalTokens", 220),
                blocks.get(2).get("usage"));
    }

    @Test
    void requireUserConfirmSuspendsAndEmitsApproval() {
        ToolUseBlock call = new ToolUseBlock("call-1", "execute_db_ddl",
                Map.of("sql", "drop table t"), "{\"sql\":\"drop table t\"}", null);

        bridge().onEvent(context, new RequireUserConfirmEvent("r1", List.of(call)));

        assertTrue(context.getSuspended().get());
        Emitted approval = events(AgentXEventType.APPROVAL_REQUIRED).get(0);
        assertEquals("approval", approval.payload().get("kind"));
        assertFalse(approval.payload().containsKey("planFileId"), "普通审批不应携带计划文件");
        assertEquals("r1", approval.payload().get("replyId"));
        List<?> calls = (List<?>) approval.payload().get("toolCalls");
        assertEquals(1, calls.size());
        assertEquals("execute_db_ddl", ((Map<?, ?>) calls.get(0)).get("name"));
    }

    @Test
    void planEnterAndExitSyncSessionPlanMode() {
        bridge().onEvent(context, new ToolCallStartEvent("r1", "call-1", "plan_enter"));
        bridge().onEvent(context, new ToolResultEndEvent("r1", "call-1", "plan_enter", ToolResultState.SUCCESS));

        verify(sessionService).updatePlanMode("s1", true);
        assertEquals(true, events(AgentXEventType.PLAN_UPDATED).get(0).payload().get("planMode"));

        bridge().onEvent(context, new ToolCallStartEvent("r1", "call-2", "plan_exit"));
        bridge().onEvent(context, new ToolResultEndEvent("r1", "call-2", "plan_exit", ToolResultState.SUCCESS));

        verify(sessionService).updatePlanMode("s1", false);
        assertEquals(false, events(AgentXEventType.PLAN_UPDATED).get(1).payload().get("planMode"));
    }

    @Test
    void planWriteReassemblesStreamedArgsIntoPlanContent() {
        bridge().onEvent(context, new ToolCallStartEvent("r1", "call-1", "plan_write"));
        bridge().onEvent(context, new ToolCallDeltaEvent("r1", "call-1", "plan_write",
                "{\"content\":\"# 计"));
        bridge().onEvent(context, new ToolCallDeltaEvent("r1", "call-1", "plan_write",
                "划\\n1. 第一步\"}"));
        bridge().onEvent(context, new ToolResultEndEvent("r1", "call-1", "plan_write", ToolResultState.SUCCESS));

        Emitted plan = events(AgentXEventType.PLAN_UPDATED).get(0);
        assertEquals(true, plan.payload().get("planMode"));
        assertEquals("# 计划\n1. 第一步", plan.payload().get("content"));
        assertEquals("", context.getBuffer().toolArgs("call-1"), "解析后应释放入参缓冲");
        verify(artifactService).writePlanVersion("s1", "t1", "alice", "# 计划\n1. 第一步");
    }

    @Test
    void todoWritePersistsAndEmitsTodoList() {
        bridge().onEvent(context, new ToolCallStartEvent("r1", "call-1", "todo_write"));
        bridge().onEvent(context, new ToolCallDeltaEvent("r1", "call-1", "todo_write",
                "{\"todos\":[{\"content\":\"梳理需求\",\"status\":\"in_progress\",\"priority\":\"high\"}]}"));
        bridge().onEvent(context, new ToolResultEndEvent("r1", "call-1", "todo_write", ToolResultState.SUCCESS));

        verify(sessionService).updateTodos(org.mockito.ArgumentMatchers.eq("s1"),
                argThat(json -> json.contains("梳理需求") && json.contains("in_progress")));
        Emitted todo = events(AgentXEventType.TODO_UPDATED).get(0);
        List<?> todos = (List<?>) todo.payload().get("todos");
        assertEquals(1, todos.size());
        assertEquals("梳理需求", ((Map<?, ?>) todos.get(0)).get("content"));
    }

    @Test
    void failedControlToolResultDoesNotSyncState() {
        bridge().onEvent(context, new ToolCallStartEvent("r1", "call-1", "todo_write"));
        bridge().onEvent(context, new ToolCallDeltaEvent("r1", "call-1", "todo_write",
                "{\"todos\":[{\"content\":\"x\",\"status\":\"bad\"}]}"));
        bridge().onEvent(context, new ToolResultEndEvent("r1", "call-1", "todo_write", ToolResultState.ERROR));

        verify(sessionService, never()).updateTodos(anyString(), anyString());
        assertEquals(0, events(AgentXEventType.TODO_UPDATED).size());
    }

    @Test
    void planExitConfirmUsesPlanExitKind() {
        ToolUseBlock call = new ToolUseBlock("call-1", "plan_exit",
                Map.of("summary", "计划完成"), "{\"summary\":\"计划完成\"}", null);

        bridge().onEvent(context, new RequireUserConfirmEvent("r1", List.of(call)));

        assertEquals("plan_exit", events(AgentXEventType.APPROVAL_REQUIRED).get(0).payload().get("kind"));
    }

    @Test
    void planExitConfirmCarriesLatestPlanFile() {
        AgentXArtifactEntity artifact = new AgentXArtifactEntity();
        artifact.setId(9L);
        artifact.setName("计划-v2.md");
        when(artifactService.latestPlan("s1")).thenReturn(java.util.Optional.of(artifact));
        ToolUseBlock call = new ToolUseBlock("call-1", "plan_exit",
                Map.of("summary", "计划完成"), "{\"summary\":\"计划完成\"}", null);

        bridge().onEvent(context, new RequireUserConfirmEvent("r1", List.of(call)));

        Emitted approval = events(AgentXEventType.APPROVAL_REQUIRED).get(0);
        assertEquals("plan_exit", approval.payload().get("kind"));
        assertEquals(9L, approval.payload().get("planFileId"));
        assertEquals("计划-v2.md", approval.payload().get("planFileName"));
    }

    @Test
    void externalExecutionEmitsQuestionAskedAndSuspends() {
        ToolUseBlock call = new ToolUseBlock("call-1", "ask_user_question",
                Map.of("question", "选 A 还是 B"), "{\"question\":\"选 A 还是 B\"}", null);

        bridge().onEvent(context, new RequireExternalExecutionEvent("r1", List.of(call)));

        assertTrue(context.getSuspended().get());
        Emitted asked = events(AgentXEventType.QUESTION_ASKED).get(0);
        assertEquals("r1", asked.payload().get("replyId"));
        assertEquals("ask_user_question",
                ((Map<?, ?>) ((List<?>) asked.payload().get("toolCalls")).get(0)).get("name"));
    }

    @Test
    void waitForExternalToolEmitsWaitKindWithJob() {
        cn.xjbpm.rule.repository.entity.AgentXJobEntity job =
                new cn.xjbpm.rule.repository.entity.AgentXJobEntity();
        job.setJobId("job-1");
        job.setProbeTool("query_db");
        job.setIntervalSeconds(10);
        job.setReason("等待构建完成");
        when(jobRepository.findFirstByToolCallIdOrderByCreateTimeDesc("call-1"))
                .thenReturn(java.util.Optional.of(job));
        ToolUseBlock call = new ToolUseBlock("call-1", "wait_for",
                Map.of("tool", "query_db"), "{\"tool\":\"query_db\"}", null);

        bridge().onEvent(context, new RequireExternalExecutionEvent("r1", List.of(call)));

        Emitted asked = events(AgentXEventType.QUESTION_ASKED).get(0);
        assertEquals("wait", asked.payload().get("kind"));
        assertEquals("job-1", asked.payload().get("jobId"));
        assertEquals("query_db", asked.payload().get("probeTool"));
        assertEquals(10, asked.payload().get("intervalSeconds"));
    }

    @Test
    void agentStartEmitsStartedAndPersistsCard() {
        SubagentDefinitionEntity definition = new SubagentDefinitionEntity();
        definition.setAgentKey("explorer");
        definition.setName("探索者");
        when(subagentRepository.findByAgentKey("explorer")).thenReturn(java.util.Optional.of(definition));

        bridge().onEvent(context, childEvent(new AgentStartEvent("child-1", "reply-1", "explorer")));

        Emitted started = events(AgentXEventType.SUBAGENT_STARTED).get(0);
        assertEquals("reply-1", started.payload().get("runId"));
        assertEquals("explorer", started.payload().get("agentId"));
        assertEquals("探索者", started.payload().get("agentName"));
        assertEquals("child-1", started.payload().get("childSessionId"));
        assertEquals("sub-1", started.payload().get("source"));
        assertTrue(started.payload().get("startTime") != null);
        assertEquals(1, context.subagentCards().size());
        assertEquals("running", context.subagentCard("reply-1").get("status"));
    }

    @Test
    void childTextOnlyFeedsCardSummaryAndFinishEmitsSummary() {
        bridge().onEvent(context, childEvent(new AgentStartEvent("child-1", "reply-1", "explorer")));
        bridge().onEvent(context, childEvent(new TextBlockStartEvent("reply-1", "b1")));
        bridge().onEvent(context, childEvent(new TextBlockDeltaEvent("reply-1", "b1", "查到 3 条")));
        bridge().onEvent(context, childEvent(new TextBlockDeltaEvent("reply-1", "b1", "相关记录")));

        assertEquals("", context.getBuffer().text(), "子代理正文不进入父缓冲");
        assertFalse(context.blocksSnapshot().stream().anyMatch(block -> "response".equals(block.get("type"))));
        assertEquals("查到 3 条相关记录", context.subagentCard("reply-1").get("summary"));

        bridge().onEvent(context, childEvent(new AgentEndEvent("reply-1")));

        Emitted finished = events(AgentXEventType.SUBAGENT_FINISHED).get(0);
        assertEquals("reply-1", finished.payload().get("runId"));
        assertEquals("done", finished.payload().get("status"));
        assertEquals("查到 3 条相关记录", finished.payload().get("summary"));
        assertEquals(0L, finished.payload().get("tokensIn"));
        assertEquals(0, finished.payload().get("toolCalls"));
        assertTrue(finished.payload().containsKey("durationMs"));
        assertEquals("done", context.subagentCard("reply-1").get("status"));
    }

    @Test
    void emptyChildReplyFinishesAsEmpty() {
        bridge().onEvent(context, childEvent(new AgentStartEvent("child-1", "reply-1", "explorer")));

        bridge().onEvent(context, childEvent(new AgentEndEvent("reply-1")));

        assertEquals("empty", events(AgentXEventType.SUBAGENT_FINISHED).get(0).payload().get("status"));
    }

    @Test
    void subagentExposedEventIsNotAStartedSignal() {
        bridge().onEvent(context, new SubagentExposedEvent("sub-1", "agent-1", "child-session", "探索者"));

        assertEquals(0, events(AgentXEventType.SUBAGENT_STARTED).size());
        assertTrue(context.subagentCards().isEmpty());
    }

    @Test
    void childToolEventsStayOutOfParentBufferAndCountOnCard() {
        bridge().onEvent(context, childEvent(new AgentStartEvent("child-1", "reply-1", "explorer")));
        bridge().onEvent(context, childEvent(new ToolCallStartEvent("reply-1", "call-1", "query_db")));
        bridge().onEvent(context, childEvent(new ToolCallDeltaEvent("reply-1", "call-1", "query_db",
                "{\"sql\":\"select 1\"}")));

        assertEquals("", context.getBuffer().toolArgs("call-1"), "子代理入参不进入父缓冲");
        assertFalse(context.blocksSnapshot().stream().anyMatch(block -> "tool_call".equals(block.get("type"))));
        assertEquals(1, context.subagentCard("reply-1").get("toolCalls"));

        bridge().onEvent(context, childEvent(new ToolCallEndEvent("reply-1", "call-1", "query_db")));
        bridge().onEvent(context, childEvent(new ToolResultStartEvent("reply-1", "call-1", "query_db")));
        bridge().onEvent(context, childEvent(new ToolResultTextDeltaEvent("reply-1", "call-1", "query_db", "ok")));
        bridge().onEvent(context, childEvent(new ToolResultEndEvent("reply-1", "call-1", "query_db",
                ToolResultState.SUCCESS)));

        assertEquals("", context.subagentToolArgs("sub-1", "call-1"), "结果结束应释放子代理入参缓冲");
        assertEquals("", context.subagentToolResult("sub-1", "call-1"), "结果结束应释放子代理结果缓冲");
        assertEquals(1, context.subagentCard("reply-1").get("toolCalls"));
        assertEquals("ok", events(AgentXEventType.TOOL_RESULT_END).get(0).payload().get("result"));
    }

    @Test
    void childUsageAccumulatesOnCard() {
        bridge().onEvent(context, childEvent(new AgentStartEvent("child-1", "reply-1", "explorer")));

        bridge().onEvent(context, childEvent(new ModelCallEndEvent("reply-1", new ChatUsage(7, 3, 0.01))));

        assertEquals(7L, context.subagentCard("reply-1").get("tokensIn"));
        assertEquals(3L, context.subagentCard("reply-1").get("tokensOut"));
        assertEquals(7, context.getTokensIn().get());
        assertEquals(3, context.getTokensOut().get());
        assertEquals("sub-1", events(AgentXEventType.CONTEXT_USAGE).get(0).payload().get("source"));
    }

    @Test
    void spawnOkResultCorrectsCardSummary() {
        bridge().onEvent(context, childEvent(new AgentStartEvent("child-1", "reply-1", "explorer")));

        spawn("explorer", "status: ok\nreply:\n找到 3 条记录");

        Emitted finished = events(AgentXEventType.SUBAGENT_FINISHED).get(0);
        assertEquals("reply-1", finished.payload().get("runId"));
        assertEquals("done", finished.payload().get("status"));
        assertEquals("找到 3 条记录", finished.payload().get("summary"));
    }

    @Test
    void spawnTimeoutResultCorrectsCardStatus() {
        bridge().onEvent(context, childEvent(new AgentStartEvent("child-1", "reply-1", "explorer")));

        spawn("explorer", "status: timeout\ntask_id: t-1");

        Emitted finished = events(AgentXEventType.SUBAGENT_FINISHED).get(0);
        assertEquals("timeout", finished.payload().get("status"));
        assertEquals("子代理执行超时，已被中断", finished.payload().get("summary"));
    }

    @Test
    void spawnErrorResultCorrectsCardStatus() {
        bridge().onEvent(context, childEvent(new AgentStartEvent("child-1", "reply-1", "explorer")));

        spawn("explorer", "status: error\nerror: 模型超时");

        Emitted finished = events(AgentXEventType.SUBAGENT_FINISHED).get(0);
        assertEquals("error", finished.payload().get("status"));
        assertEquals("模型超时", finished.payload().get("summary"));
    }

    @Test
    void acceptedSpawnResultDoesNotCorrectCard() {
        bridge().onEvent(context, childEvent(new AgentStartEvent("child-1", "reply-1", "explorer")));

        spawn("explorer", "status: accepted\ntask_id: t-1");

        assertEquals(0, events(AgentXEventType.SUBAGENT_FINISHED).size());
        assertEquals("running", context.subagentCard("reply-1").get("status"));
    }

    @Test
    void childHitlBlocksCardWithoutSuspendingParent() {
        bridge().onEvent(context, childEvent(new AgentStartEvent("child-1", "reply-1", "explorer")));
        ToolUseBlock call = new ToolUseBlock("call-1", "execute_db_ddl",
                Map.of("sql", "drop table t"), "{\"sql\":\"drop table t\"}", null);

        bridge().onEvent(context, childEvent(new RequireUserConfirmEvent("reply-1", List.of(call))));

        assertFalse(context.getSuspended().get(), "子代理 HITL 不挂起父回合");
        assertEquals(0, events(AgentXEventType.APPROVAL_REQUIRED).size());
        assertEquals("blocked", context.subagentCard("reply-1").get("status"));
    }

    @Test
    void subagentAttachmentsAreImportedAsArtifactsOnce() throws Exception {
        byte[] bytes = "报表内容".getBytes(java.nio.charset.StandardCharsets.UTF_8);
        when(chatFileAttachmentService.readForSession(7L, "s1")).thenReturn(bytes);

        bridge().onEvent(context, childEvent(new ToolResultTextDeltaEvent("r1", "call-1", "execute_ruleflow",
                "{\"generatedFiles\":[{\"fileId\":7,\"fileName\":\"经营报表.xlsx\","
                        + "\"mimeType\":\"application/vnd.ms-excel\"}]}")));
        bridge().onEvent(context, childEvent(new ToolResultEndEvent("r1", "call-1", "execute_ruleflow",
                ToolResultState.SUCCESS)));

        verify(chatFileAttachmentService).readForSession(7L, "s1");
        verify(artifactService).saveDownloaded(eq("s1"), eq("t1"), eq("alice"),
                eq("经营报表.xlsx"), eq("application/vnd.ms-excel"), eq(bytes));

        bridge().onEvent(context, childEvent(new ToolResultTextDeltaEvent("r1", "call-2", "execute_ruleflow",
                "{\"fileAttachments\":[{\"fileId\":7,\"fileName\":\"经营报表.xlsx\"}]}")));
        bridge().onEvent(context, childEvent(new ToolResultEndEvent("r1", "call-2", "execute_ruleflow",
                ToolResultState.SUCCESS)));

        verify(artifactService, times(1)).saveDownloaded(anyString(), anyString(), anyString(),
                anyString(), anyString(), any(byte[].class));
    }

    @Test
    void parentToolAttachmentsStayOnFileCards() throws Exception {
        bridge().onEvent(context, new ToolResultTextDeltaEvent("r1", "call-9", "execute_ruleflow",
                "{\"generatedFiles\":[{\"fileId\":9,\"fileName\":\"a.xlsx\"}]}"));
        bridge().onEvent(context, new ToolResultEndEvent("r1", "call-9", "execute_ruleflow",
                ToolResultState.SUCCESS));

        verify(chatFileAttachmentService, never()).readForSession(anyLong(), anyString());
        verify(artifactService, never()).saveDownloaded(anyString(), anyString(), anyString(),
                anyString(), anyString(), any(byte[].class));
    }

    /** 子代理事件统一挂 source，模拟框架同步路径。 */
    private <T extends io.agentscope.core.event.AgentEvent> T childEvent(T event) {
        event.withSource("sub-1");
        return event;
    }

    /** 父代理 agent_spawn 的完整工具调用链：入参含 agent_id，结果取同步协议文本。 */
    private void spawn(String agentId, String result) {
        bridge().onEvent(context, new ToolCallStartEvent("r1", "spawn-1", "agent_spawn"));
        bridge().onEvent(context, new ToolCallDeltaEvent("r1", "spawn-1", "agent_spawn",
                "{\"agent_id\":\"" + agentId + "\",\"task\":\"查一下\"}"));
        bridge().onEvent(context, new ToolCallEndEvent("r1", "spawn-1", "agent_spawn"));
        bridge().onEvent(context, new ToolResultStartEvent("r1", "spawn-1", "agent_spawn"));
        bridge().onEvent(context, new ToolResultTextDeltaEvent("r1", "spawn-1", "agent_spawn", result));
        bridge().onEvent(context, new ToolResultEndEvent("r1", "spawn-1", "agent_spawn",
                ToolResultState.SUCCESS));
    }

    private AgentXEventBridge bridge() {
        return new AgentXEventBridge(publisher, turnService, sessionService, compactionService,
                properties, new ObjectMapper(), jobRepository, artifactService, subagentRepository,
                chatFileAttachmentService, toolCallRecorder, dispatchRecorder);
    }

    private List<Emitted> events(String type) {
        return emitted.stream().filter(event -> type.equals(event.type())).toList();
    }

    private record Emitted(String type, Map<String, Object> payload) {
    }
}
