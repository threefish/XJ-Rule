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
package cn.xjbpm.rule.agentx.plan;

import cn.xjbpm.rule.constant.ToolNames;
import io.agentscope.core.agent.Agent;
import io.agentscope.core.agent.RuntimeContext;
import io.agentscope.core.event.AgentEvent;
import io.agentscope.core.event.ToolResultEndEvent;
import io.agentscope.core.event.ToolResultStartEvent;
import io.agentscope.core.event.ToolResultTextDeltaEvent;
import io.agentscope.core.message.Msg;
import io.agentscope.core.message.ToolResultBlock;
import io.agentscope.core.message.ToolResultState;
import io.agentscope.core.message.ToolUseBlock;
import io.agentscope.core.middleware.ActingInput;
import io.agentscope.core.state.AgentState;
import io.agentscope.core.tool.ToolResultMessageBuilder;
import io.agentscope.harness.agent.middleware.HarnessRuntimeMiddleware;
import lombok.extern.slf4j.Slf4j;
import reactor.core.publisher.Flux;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Function;
import java.util.function.Predicate;

/**
 * 计划模式退出前置守卫：没有落盘计划时不给 {@code plan_exit} 进入人工确认。
 * <p>
 * 模型常把 {@code plan_write} 与 {@code plan_exit} 放在同一批工具调用里，而权限确认在整批执行前
 * 就会触发，用户会在计划文件尚未写出、计划内容也没同步到界面时被询问是否执行。这里直接拒掉这一轮
 * 的 {@code plan_exit}，让模型先单独执行 {@code plan_write}，下一轮再发起确认。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
@Slf4j
public class AgentXPlanExitGuard implements HarnessRuntimeMiddleware {

    static final String DENY_MESSAGE =
            "Blocked: the plan has not been written yet. Call plan_write with the COMPLETE plan"
                    + " first; plan_exit will ask the user for approval on the next step.";

    private final Predicate<String> planExists;

    /**
     * @param planExists 按会话判断是否已有计划文件；查询失败由外部按 fail-open 处理
     */
    public AgentXPlanExitGuard(Predicate<String> planExists) {
        this.planExists = planExists;
    }

    @Override
    public Flux<AgentEvent> onActing(Agent agent, RuntimeContext ctx, ActingInput input,
                                     Function<ActingInput, Flux<AgentEvent>> next) {
        AgentState state = RuntimeContext.resolveAgentState(ctx, agent);
        if (state == null || input.toolCalls() == null || input.toolCalls().isEmpty()
                || !state.getPlanModeContext().isPlanActive()) {
            return next.apply(input);
        }
        boolean hasExit = input.toolCalls().stream()
                .anyMatch(call -> ToolNames.PLAN_EXIT.equals(call.getName()));
        if (!hasExit) {
            return next.apply(input);
        }
        boolean written = hasPlan(ctx.getSessionId());
        List<ToolUseBlock> allowed = new ArrayList<>();
        List<ToolUseBlock> denied = new ArrayList<>();
        for (ToolUseBlock call : input.toolCalls()) {
            if (shouldDeny(call.getName(), written)) {
                denied.add(call);
            } else {
                allowed.add(call);
            }
        }
        if (denied.isEmpty()) {
            return next.apply(input);
        }
        Flux<AgentEvent> deniedFlux = denyEvents(agent, state, denied);
        return allowed.isEmpty() ? deniedFlux : deniedFlux.concatWith(next.apply(new ActingInput(allowed)));
    }

    /** 没有计划文件时只拦 plan_exit，其余工具照常执行。 */
    static boolean shouldDeny(String toolName, boolean planExists) {
        return !planExists && ToolNames.PLAN_EXIT.equals(toolName);
    }

    private boolean hasPlan(String sessionId) {
        try {
            return planExists.test(sessionId);
        } catch (Exception e) {
            // 放行优先：查询异常时不能把用户永久锁在计划模式里
            log.warn("AgentX 计划文件查询失败，plan_exit 按已有计划放行: sessionId={}, reason={}",
                    sessionId, e.getMessage());
            return true;
        }
    }

    private Flux<AgentEvent> denyEvents(Agent agent, AgentState state, List<ToolUseBlock> denied) {
        String replyId = state.getReplyId();
        String agentName = agent.getName();
        return Flux.defer(() -> {
            List<AgentEvent> events = new ArrayList<>();
            for (ToolUseBlock call : denied) {
                ToolResultBlock result = ToolResultBlock.text(DENY_MESSAGE)
                        .withIdAndName(call.getId(), call.getName())
                        .withState(ToolResultState.DENIED);
                Msg msg = ToolResultMessageBuilder.buildToolResultMsg(result, call, agentName);
                state.contextMutable().add(msg);
                events.add(new ToolResultStartEvent(replyId, call.getId(), call.getName()));
                events.add(new ToolResultTextDeltaEvent(replyId, call.getId(), call.getName(),
                        DENY_MESSAGE));
                events.add(new ToolResultEndEvent(replyId, call.getId(), call.getName(),
                        ToolResultState.DENIED));
            }
            return Flux.fromIterable(events);
        });
    }
}
