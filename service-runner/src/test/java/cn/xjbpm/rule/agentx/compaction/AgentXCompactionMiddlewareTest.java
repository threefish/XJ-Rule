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
package cn.xjbpm.rule.agentx.compaction;

import cn.xjbpm.rule.agentx.stream.AgentXRunContext;
import cn.xjbpm.rule.agentx.stream.AgentXTurnBuffer;
import cn.xjbpm.rule.repository.entity.AgentXSessionEntity;
import io.agentscope.core.event.AgentEvent;
import io.agentscope.core.message.Msg;
import io.agentscope.core.message.MsgRole;
import io.agentscope.core.middleware.ReasoningInput;
import io.agentscope.core.agent.RuntimeContext;
import io.agentscope.extensions.model.openai.exception.OpenAIException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyDouble;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 触发口径：恢复回合、尾部不足、比例未达、新增不足都跳过压缩；达到阈值才交给压缩服务。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
class AgentXCompactionMiddlewareTest {

    private AgentXCompactionService service;
    private AgentXSessionEntity session;
    private AgentXRunContext runContext;
    private AgentXCompactionMiddleware middleware;

    @BeforeEach
    void setUp() {
        service = mock(AgentXCompactionService.class);
        session = new AgentXSessionEntity();
        session.setSessionId("s1");
        runContext = new AgentXRunContext("s1", "t1", new AgentXTurnBuffer(1000, 1024));
        middleware = new AgentXCompactionMiddleware(session, runContext, service);

        when(service.keepMessages()).thenReturn(2);
        when(service.minMessages()).thenReturn(6);
        when(service.factor(session)).thenReturn(1.0);
        when(service.window(session)).thenReturn(1000);
        when(service.ratio()).thenReturn(0.72);
        when(service.minNewTokens()).thenReturn(10000L);
        when(service.hasConfiguredWindow(session)).thenReturn(true);
        when(service.turnThreshold()).thenReturn(25);
        when(service.estimateTotal(anyList(), anyList(), anyDouble())).thenReturn(100L);
    }

    @Test
    void resumedTurnSkipsCompaction() {
        runContext.markResumed();

        ReasoningInput input = input(8);
        AtomicReference<ReasoningInput> passed = new AtomicReference<>();
        middleware.onReasoning(null, null, input, next(passed)).blockLast();

        assertEquals(input, passed.get());
        verify(service, never()).compact(any(), any(), any(), anyList(), anyList(), anyInt(),
                anyDouble(), any(), any());
    }

    @Test
    void childSessionSkipsCompactionEntirely() {
        // 框架会把父中间件复制进子代理；子会话不能压缩父上下文，也不能消耗压缩记录
        RuntimeContext childCtx = RuntimeContext.builder().sessionId("child-1").build();
        ReasoningInput input = input(50);
        AtomicReference<ReasoningInput> passed = new AtomicReference<>();

        middleware.onReasoning(null, childCtx, input, next(passed)).blockLast();

        assertEquals(input, passed.get());
        verify(service, never()).estimateTotal(anyList(), anyList(), anyDouble());
        verify(service, never()).compact(any(), any(), any(), anyList(), anyList(), anyInt(),
                anyDouble(), any(), any());
        assertEquals(0L, runContext.getLastCompactionEstimate());
    }

    @Test
    void smallConversationSkipsCompaction() {
        ReasoningInput input = input(5);
        middleware.onReasoning(null, null, input, next(new AtomicReference<>())).blockLast();

        verify(service, never()).compact(any(), any(), any(), anyList(), anyList(), anyInt(),
                anyDouble(), any(), any());
    }

    @Test
    void belowRatioSkipsCompaction() {
        when(service.estimateTotal(anyList(), anyList(), anyDouble())).thenReturn(700L);

        middleware.onReasoning(null, null, input(8), next(new AtomicReference<>())).blockLast();

        verify(service, never()).compact(any(), any(), any(), anyList(), anyList(), anyInt(),
                anyDouble(), any(), any());
    }

    @Test
    void insufficientGrowthSkipsCompaction() {
        when(service.estimateTotal(anyList(), anyList(), anyDouble())).thenReturn(800L);
        runContext.noteCompaction(750L);

        middleware.onReasoning(null, null, input(8), next(new AtomicReference<>())).blockLast();

        verify(service, never()).compact(any(), any(), any(), anyList(), anyList(), anyInt(),
                anyDouble(), any(), any());
    }

    @Test
    void configuredWindowIgnoresTurnCountForRatio() {
        when(service.estimateTotal(anyList(), anyList(), anyDouble())).thenReturn(700L);

        middleware.onReasoning(null, null, input(50), next(new AtomicReference<>())).blockLast();

        verify(service, never()).compact(any(), any(), any(), anyList(), anyList(), anyInt(),
                anyDouble(), any(), any());
    }

    @Test
    void unconfiguredWindowCompactsAtTurnThreshold() {
        when(service.hasConfiguredWindow(session)).thenReturn(false);
        when(service.estimateTotal(anyList(), anyList(), anyDouble())).thenReturn(1_000_000L);
        when(service.compact(any(), any(), any(), anyList(), anyList(), anyInt(), anyDouble(),
                eq("auto"), anyInt())).thenReturn(Mono.just(outcome()));

        AtomicReference<ReasoningInput> passed = new AtomicReference<>();
        middleware.onReasoning(null, null, input(50), next(passed)).blockLast();

        verify(service).compact(any(), any(), any(), anyList(), anyList(), anyInt(), anyDouble(),
                eq("auto"), anyInt());
        assertEquals(3, passed.get().messages().size(), "system + 摘要 + 尾部");
    }

    @Test
    void unconfiguredWindowBelowTurnThresholdSkipsCompaction() {
        when(service.hasConfiguredWindow(session)).thenReturn(false);
        when(service.estimateTotal(anyList(), anyList(), anyDouble())).thenReturn(1_000_000L);

        middleware.onReasoning(null, null, input(48), next(new AtomicReference<>())).blockLast();

        verify(service, never()).compact(any(), any(), any(), anyList(), anyList(), anyInt(),
                anyDouble(), any(), any());
    }

    @Test
    void compactionAppliesCompactedContext() {
        when(service.estimateTotal(anyList(), anyList(), anyDouble())).thenReturn(800L);
        Msg summary = Msg.builder().role(MsgRole.USER).textContent("摘要").build();
        Msg tail = Msg.builder().role(MsgRole.ASSISTANT).textContent("尾部").build();
        AgentXCompactionService.Outcome outcome = new AgentXCompactionService.Outcome(
                List.of(summary, tail), "摘要", "9", 6L, List.of(1L, 2L, 3L, 4L, 5L, 6L), 6, 900, 20, 120L);
        when(service.compact(any(), any(), any(), anyList(), anyList(), anyInt(), anyDouble(),
                eq("auto"), anyInt())).thenReturn(Mono.just(outcome));

        AtomicReference<ReasoningInput> passed = new AtomicReference<>();
        assertDoesNotThrow(() ->
                middleware.onReasoning(null, null, input(8), next(passed)).blockLast());

        assertEquals(3, passed.get().messages().size(), "system + 摘要 + 尾部");
        assertEquals(MsgRole.SYSTEM, passed.get().messages().get(0).getRole());
        assertEquals("摘要", passed.get().messages().get(1).getTextContent());
        assertEquals(120L, runContext.getLastCompactionEstimate());
    }

    @Test
    void compactFailureFallsBackToOriginalInput() {
        when(service.estimateTotal(anyList(), anyList(), anyDouble())).thenReturn(800L);
        when(service.compact(any(), any(), any(), anyList(), anyList(), anyInt(), anyDouble(),
                eq("auto"), anyInt())).thenReturn(Mono.error(new IllegalStateException("模型超时")));

        ReasoningInput input = input(8);
        AtomicReference<ReasoningInput> passed = new AtomicReference<>();
        assertDoesNotThrow(() -> middleware.onReasoning(null, null, input, next(passed)).blockLast());

        assertEquals(input, passed.get());
        assertEquals(0L, runContext.getLastCompactionEstimate());
    }

    @Test
    void overflowShrinksWindowAndRetriesWithCompactedContext() {
        when(service.recoveryKeepMessages()).thenReturn(2);
        when(service.shrinkWindow(session, 100L, 2048)).thenReturn(800);
        when(service.compact(any(), any(), any(), anyList(), anyList(), anyInt(), anyDouble(),
                eq("overflow"), anyInt())).thenReturn(Mono.just(outcome()));
        OpenAIException overflow = OpenAIException.create(400,
                "This model's maximum context length is 2048 tokens", null, null);
        AtomicInteger calls = new AtomicInteger();
        AtomicReference<ReasoningInput> retried = new AtomicReference<>();

        Flux<AgentEvent> result = middleware.onReasoning(null, null, input(8), reasoningInput -> {
            if (calls.incrementAndGet() == 1) {
                return Flux.error(overflow);
            }
            retried.set(reasoningInput);
            return Flux.empty();
        });

        assertDoesNotThrow(() -> {
            result.blockLast();
        });
        assertEquals(2, calls.get(), "首次调用失败后自动重试一次");
        assertEquals(3, retried.get().messages().size(), "system + 摘要 + 尾部");
        assertEquals("摘要", retried.get().messages().get(1).getTextContent());
        assertEquals(120L, runContext.getLastCompactionEstimate());
        verify(service).shrinkWindow(session, 100L, 2048);
    }

    @Test
    void overflowRecoveryOnlyOncePerTurn() {
        when(service.recoveryKeepMessages()).thenReturn(2);
        when(service.shrinkWindow(any(), anyLong(), anyInt())).thenReturn(800);
        when(service.compact(any(), any(), any(), anyList(), anyList(), anyInt(), anyDouble(),
                eq("overflow"), anyInt())).thenReturn(Mono.just(outcome()));
        OpenAIException overflow = OpenAIException.create(400,
                "This model's maximum context length is 2048 tokens", null, null);
        AtomicInteger calls = new AtomicInteger();

        Flux<AgentEvent> result = middleware.onReasoning(null, null, input(8), reasoningInput -> {
            calls.incrementAndGet();
            return Flux.error(overflow);
        });

        assertThrows(OpenAIException.class, result::blockLast);
        assertEquals(2, calls.get(), "首次 + 自愈重试，重试仍失败直接抛出");
        verify(service, times(1)).compact(any(), any(), any(), anyList(), anyList(), anyInt(),
                anyDouble(), eq("overflow"), anyInt());
    }

    @Test
    void nonOverflowErrorPropagatesWithoutRecovery() {
        OpenAIException serverError = OpenAIException.create(500, "server error", null, "{}");

        Flux<AgentEvent> result = middleware.onReasoning(null, null, input(8),
                reasoningInput -> Flux.error(serverError));

        assertThrows(OpenAIException.class, result::blockLast);
        verify(service, never()).shrinkWindow(any(), anyLong(), anyInt());
        verify(service, never()).compact(any(), any(), any(), anyList(), anyList(), anyInt(),
                anyDouble(), any(), any());
    }

    @Test
    void overflowWithoutCompactableHistoryKeepsOriginalError() {
        when(service.recoveryKeepMessages()).thenReturn(2);
        when(service.shrinkWindow(any(), anyLong(), anyInt())).thenReturn(800);
        when(service.compact(any(), any(), any(), anyList(), anyList(), anyInt(), anyDouble(),
                eq("overflow"), anyInt())).thenReturn(Mono.just(AgentXCompactionService.Outcome.empty()));
        OpenAIException overflow = OpenAIException.create(400,
                "This model's maximum context length is 2048 tokens", null, null);
        AtomicInteger calls = new AtomicInteger();

        Flux<AgentEvent> result = middleware.onReasoning(null, null, input(8), reasoningInput -> {
            calls.incrementAndGet();
            return Flux.error(overflow);
        });

        assertThrows(OpenAIException.class, result::blockLast);
        assertEquals(1, calls.get(), "压缩不出结果时不再重试");
        assertEquals(0L, runContext.getLastCompactionEstimate());
    }

    private AgentXCompactionService.Outcome outcome() {
        Msg summary = Msg.builder().role(MsgRole.USER).textContent("摘要").build();
        Msg tail = Msg.builder().role(MsgRole.ASSISTANT).textContent("尾部").build();
        return new AgentXCompactionService.Outcome(List.of(summary, tail), "摘要", "9", 6L,
                List.of(1L), 1, 900, 20, 120L);
    }

    private ReasoningInput input(int conversationSize) {
        List<Msg> messages = new ArrayList<>();
        messages.add(Msg.builder().role(MsgRole.SYSTEM).textContent("系统提示词").build());
        for (int i = 0; i < conversationSize; i++) {
            messages.add(Msg.builder()
                    .role(i % 2 == 0 ? MsgRole.USER : MsgRole.ASSISTANT)
                    .textContent("消息 " + i)
                    .build());
        }
        return new ReasoningInput(messages, List.of(), null);
    }

    private java.util.function.Function<ReasoningInput, Flux<AgentEvent>> next(
            AtomicReference<ReasoningInput> passed) {
        return input -> {
            passed.set(input);
            return Flux.empty();
        };
    }
}
