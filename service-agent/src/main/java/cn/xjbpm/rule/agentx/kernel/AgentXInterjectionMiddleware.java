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

import cn.xjbpm.rule.agentx.compaction.AgentXCompactionService;
import cn.xjbpm.rule.agentx.stream.AgentXEventPublisher;
import cn.xjbpm.rule.agentx.stream.AgentXEventType;
import cn.xjbpm.rule.agentx.stream.AgentXRunContext;
import io.agentscope.core.agent.Agent;
import io.agentscope.core.agent.RuntimeContext;
import io.agentscope.core.event.AgentEvent;
import io.agentscope.core.message.Msg;
import io.agentscope.core.message.MsgRole;
import io.agentscope.core.middleware.MiddlewareBase;
import io.agentscope.core.middleware.ReasoningInput;
import io.agentscope.core.state.AgentState;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;

/**
 * 执行中插话：在下一次模型调用前把用户插话作为 USER 消息注入推理输入。
 * <p>
 * 同时写入 {@code AgentState.context}，让后续轮次仍能看到插话。
 * 框架创建子代理时会复制父中间件，本类必须自己按 childSession 短路：
 * 子代理既不能消费插话队列，也不能把「中途插话」段落写进自己的系统提示词。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
@Slf4j
@RequiredArgsConstructor
public class AgentXInterjectionMiddleware implements MiddlewareBase {

    static final String INTERJECTION_PREFIX = "【用户插话】";

    private static final String GROUNDING = """

            ## 中途插话
            用户可能在你执行过程中插话（以 user 消息出现），请结合当前进度调整后续动作，不要从头重来。\
            """;

    private final AgentXRunContext runContext;

    private final AgentXEventPublisher publisher;

    @Override
    public Mono<String> onSystemPrompt(Agent agent, RuntimeContext ctx, String currentPrompt) {
        String base = currentPrompt != null ? currentPrompt : "";
        if (isSubagentContext(ctx)) {
            return Mono.just(base);
        }
        return Mono.just(base + GROUNDING);
    }

    @Override
    public Flux<AgentEvent> onReasoning(Agent agent, RuntimeContext ctx, ReasoningInput input,
                                        Function<ReasoningInput, Flux<AgentEvent>> next) {
        // 插话队列属于父回合：子代理消费会把插话从父模型调用里偷走
        if (isSubagentContext(ctx)) {
            return next.apply(input);
        }
        List<AgentXRunContext.Interjection> interjections = runContext.drainInterjections();
        if (interjections.isEmpty()) {
            return next.apply(input);
        }
        List<Msg> injected = new ArrayList<>(interjections.size());
        for (AgentXRunContext.Interjection interjection : interjections) {
            injected.add(Msg.builder()
                    .role(MsgRole.USER)
                    .textContent(INTERJECTION_PREFIX + interjection.text())
                    .metadata(Map.of(AgentXCompactionService.METADATA_MESSAGE_ID, interjection.messageId()))
                    .build());
        }
        AgentState state = RuntimeContext.resolveAgentState(ctx, agent);
        if (state != null) {
            state.contextMutable().addAll(injected);
        }
        List<Msg> messages = input.messages() != null
                ? new ArrayList<>(input.messages()) : new ArrayList<>();
        messages.addAll(injected);
        log.info("AgentX 插话注入: sessionId={}, turnId={}, count={}, ids={}",
                runContext.getSessionId(), runContext.getTurnId(), injected.size(),
                interjections.stream().map(AgentXRunContext.Interjection::messageId).toList());
        emitInjected(interjections);
        return next.apply(new ReasoningInput(messages, input.tools(), input.options()));
    }

    /** 子代理运行在独立 childSession；会话标识不一致即视为子会话。 */
    private boolean isSubagentContext(RuntimeContext ctx) {
        return ctx != null && ctx.getSessionId() != null
                && !ctx.getSessionId().equals(runContext.getSessionId());
    }

    /** 通知前端把排队卡移入消息流；只携带消息 id 与原文，前端按 id 去重。 */
    private void emitInjected(List<AgentXRunContext.Interjection> interjections) {
        List<Map<String, Object>> items = new ArrayList<>(interjections.size());
        for (AgentXRunContext.Interjection interjection : interjections) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("messageId", interjection.messageId());
            item.put("text", interjection.text());
            items.add(item);
        }
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("turnId", runContext.getTurnId());
        payload.put("count", items.size());
        payload.put("messageIds", interjections.stream()
                .map(AgentXRunContext.Interjection::messageId).toList());
        payload.put("items", items);
        publisher.emit(runContext.getSessionId(), runContext.getTurnId(),
                AgentXEventType.INTERJECTION_INJECTED, payload);
    }
}
