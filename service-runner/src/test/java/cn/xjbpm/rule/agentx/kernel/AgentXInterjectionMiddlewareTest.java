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

import cn.xjbpm.rule.agentx.stream.AgentXEventPublisher;
import cn.xjbpm.rule.agentx.stream.AgentXEventType;
import cn.xjbpm.rule.agentx.stream.AgentXRunContext;
import cn.xjbpm.rule.agentx.stream.AgentXTurnBuffer;
import io.agentscope.core.agent.RuntimeContext;
import io.agentscope.core.event.AgentEvent;
import io.agentscope.core.message.Msg;
import io.agentscope.core.message.MsgRole;
import io.agentscope.core.middleware.ReasoningInput;
import io.agentscope.core.state.AgentState;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import reactor.core.publisher.Flux;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

/**
 * 插话中间件：注入一次、保持顺序、写入 AgentState 上下文、空队列原样透传。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
class AgentXInterjectionMiddlewareTest {

    @Test
    @SuppressWarnings("unchecked")
    void injectsQueuedInterjectionsOnceInOrderAndPersistsToState() {
        AgentXRunContext runContext = new AgentXRunContext("s1", "t1", new AgentXTurnBuffer(1000, 1024));
        runContext.enqueueInterjection(1L, "改用英文回答");
        runContext.enqueueInterjection(2L, "结尾附上摘要");
        AgentXEventPublisher publisher = mock(AgentXEventPublisher.class);
        AgentXInterjectionMiddleware middleware = new AgentXInterjectionMiddleware(runContext, publisher);

        AgentState state = AgentState.builder().build();
        RuntimeContext ctx = RuntimeContext.builder().agentState(state).build();
        Msg history = Msg.builder().role(MsgRole.USER).textContent("原始任务").build();

        AtomicReference<List<Msg>> firstInput = new AtomicReference<>();
        middleware.onReasoning(null, ctx, new ReasoningInput(List.of(history), List.of(), null),
                captureInto(firstInput)).blockLast();

        List<Msg> messages = firstInput.get();
        assertEquals(3, messages.size());
        assertEquals(MsgRole.USER, messages.get(1).getRole());
        assertEquals(AgentXInterjectionMiddleware.INTERJECTION_PREFIX + "改用英文回答",
                messages.get(1).getTextContent());
        assertEquals(AgentXInterjectionMiddleware.INTERJECTION_PREFIX + "结尾附上摘要",
                messages.get(2).getTextContent());
        // 写入状态后，后续推理步与回收后的轮次都能看到插话
        assertEquals(2, state.contextMutable().size());
        assertEquals(messages.get(1).getTextContent(), state.contextMutable().get(0).getTextContent());

        // 第二次推理步不再重复注入
        AtomicReference<List<Msg>> secondInput = new AtomicReference<>();
        List<Msg> historyWithInjection = new ArrayList<>(state.contextMutable());
        historyWithInjection.add(0, history);
        middleware.onReasoning(null, ctx, new ReasoningInput(historyWithInjection, List.of(), null),
                captureInto(secondInput)).blockLast();

        assertEquals(3, secondInput.get().size());
        assertEquals(2, state.contextMutable().size());

        // 注入结果广播给前端（可重放），front-end 据此把排队卡移入消息流
        ArgumentCaptor<Map<String, Object>> payload = ArgumentCaptor.forClass((Class) Map.class);
        verify(publisher).emit(eq("s1"), eq("t1"), eq(AgentXEventType.INTERJECTION_INJECTED),
                payload.capture());
        assertEquals(List.of(1L, 2L), payload.getValue().get("messageIds"));
        assertEquals(2, payload.getValue().get("count"));
        assertTrue(AgentXEventType.persistent(AgentXEventType.INTERJECTION_INJECTED));
    }

    @Test
    void passesThroughUnchangedWhenQueueEmpty() {
        AgentXRunContext runContext = new AgentXRunContext("s1", "t1", new AgentXTurnBuffer(1000, 1024));
        AgentXEventPublisher publisher = mock(AgentXEventPublisher.class);
        AgentXInterjectionMiddleware middleware = new AgentXInterjectionMiddleware(runContext, publisher);
        Msg history = Msg.builder().role(MsgRole.USER).textContent("原始任务").build();
        ReasoningInput input = new ReasoningInput(List.of(history), List.of(), null);

        AtomicReference<ReasoningInput> forwarded = new AtomicReference<>();
        middleware.onReasoning(null, RuntimeContext.builder().build(), input,
                reasoningInput -> {
                    forwarded.set(reasoningInput);
                    return Flux.<AgentEvent>empty();
                }).blockLast();

        assertEquals(input, forwarded.get());
        verifyNoInteractions(publisher);
    }

    @Test
    void childSessionPassesThroughWithoutConsumingInterjections() {
        AgentXRunContext runContext = new AgentXRunContext("s1", "t1", new AgentXTurnBuffer(1000, 1024));
        runContext.enqueueInterjection(1L, "改用英文回答");
        AgentXEventPublisher publisher = mock(AgentXEventPublisher.class);
        AgentXInterjectionMiddleware middleware = new AgentXInterjectionMiddleware(runContext, publisher);
        RuntimeContext childCtx = RuntimeContext.builder().sessionId("child-1").build();
        Msg history = Msg.builder().role(MsgRole.USER).textContent("原始任务").build();
        ReasoningInput input = new ReasoningInput(List.of(history), List.of(), null);

        AtomicReference<ReasoningInput> forwarded = new AtomicReference<>();
        middleware.onReasoning(null, childCtx, input, reasoningInput -> {
            forwarded.set(reasoningInput);
            return Flux.<AgentEvent>empty();
        }).blockLast();

        assertEquals(input, forwarded.get(), "子会话不注入插话，原样透传");
        assertEquals(1, runContext.drainInterjections().size(), "子代理不能偷走父回合的插话队列");
        verifyNoInteractions(publisher);

        String prompt = middleware.onSystemPrompt(null, childCtx, "基础提示词").block();
        assertEquals("基础提示词", prompt, "子代理系统提示词不追加插话处理段");
    }

    @Test
    void groundingMentionsInterjectionHandling() {
        AgentXInterjectionMiddleware middleware =
                new AgentXInterjectionMiddleware(new AgentXRunContext("s1", "t1",
                        new AgentXTurnBuffer(1000, 1024)), mock(AgentXEventPublisher.class));

        String prompt = middleware.onSystemPrompt(null, null, "基础提示词").block();

        assertTrue(prompt.startsWith("基础提示词"));
        assertTrue(prompt.contains("中途插话"));
        assertTrue(prompt.contains("不要从头重来"));
    }

    private Function<ReasoningInput, Flux<AgentEvent>> captureInto(AtomicReference<List<Msg>> sink) {
        return input -> {
            sink.set(input.messages());
            return Flux.empty();
        };
    }
}
