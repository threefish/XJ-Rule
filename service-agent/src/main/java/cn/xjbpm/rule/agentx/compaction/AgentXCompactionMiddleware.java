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

import cn.xjbpm.rule.agentx.kernel.AgentXContextBreakdown;
import cn.xjbpm.rule.agentx.stream.AgentXRunContext;
import cn.xjbpm.rule.repository.entity.AgentXSessionEntity;
import cn.xjbpm.rule.service.llm.LlmBillingContext;
import cn.xjbpm.rule.service.llm.LlmBillingSubject;
import io.agentscope.core.agent.Agent;
import io.agentscope.core.agent.RuntimeContext;
import io.agentscope.core.event.AgentEvent;
import io.agentscope.core.message.Msg;
import io.agentscope.core.message.MsgRole;
import io.agentscope.core.middleware.MiddlewareBase;
import io.agentscope.core.middleware.ReasoningInput;
import io.agentscope.core.model.ToolSchema;
import io.agentscope.core.state.AgentState;
import io.agentscope.core.util.ExceptionUtils;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Function;

/**
 * 自动压缩触发：模型配置了窗口时按校准比例判断；未配置窗口时按用户轮次（每 N 轮）判断。
 * <p>
 * 与框架自带的 {@code CompactionMiddleware} 同构：压缩成功后同时替换 AgentState 与本次
 * ReasoningInput；区别是触发条件由本类决定，摘要、压缩区间与落库由
 * {@link AgentXCompactionService} 统一负责。压缩失败只降级为不压缩，绝不阻断推理。
 * <p>
 * 另承担上下文超限自愈：模型返回 400/413 上下文超长时，按下调后的窗口强制压缩并
 * 自动重试一次；重试仍失败才把错误抛给用户。每轮只自愈一次，恢复轮次（审批/等待
 * 恢复）跳过，避免压缩与恢复输入交错。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
@Slf4j
@RequiredArgsConstructor
public class AgentXCompactionMiddleware implements MiddlewareBase {

    private final AgentXSessionEntity session;
    private final AgentXRunContext runContext;
    private final AgentXCompactionService compactionService;

    @Override
    public Flux<AgentEvent> onReasoning(Agent agent, RuntimeContext ctx, ReasoningInput input,
                                        Function<ReasoningInput, Flux<AgentEvent>> next) {
        // 框架会把父中间件复制进子代理；子会话不跑父压缩，避免污染父上下文与压缩记录
        if (isSubagentContext(ctx)) {
            return next.apply(input);
        }
        if (runContext.isResumed()) {
            return next.apply(input);
        }
        List<Msg> messages = input.messages() == null ? List.of() : input.messages();
        Msg system = systemOf(messages);
        double factor = compactionService.factor(session);
        if (!shouldCompact(messages, input.tools(), factor, system)) {
            return guarded(agent, ctx, input, next, messages, system, factor);
        }
        int iteration = runContext.nextCompactionIteration();
        return compactWithBilling(ctx, input, messages, factor,
                compactionService.keepMessages(), "auto", iteration)
                .onErrorResume(error -> {
                    if (ExceptionUtils.containsInterruptedException(error)) {
                        return Mono.error(error);
                    }
                    log.warn("AgentX 上下文压缩失败，继续按原上下文推理: sessionId={}, reason={}",
                            session.getSessionId(), error.getMessage());
                    return Mono.just(AgentXCompactionService.Outcome.empty());
                })
                .flatMapMany(outcome -> {
                    if (!outcome.present()) {
                        return guarded(agent, ctx, input, next, messages, system, factor);
                    }
                    applyToContext(RuntimeContext.resolveAgentState(ctx, agent), outcome.compacted());
                    runContext.noteCompaction(outcome.contextAfter());
                    List<Msg> rebuilt = rebuiltMessages(system, outcome.compacted());
                    return guarded(agent, ctx, rebuildInput(input, rebuilt), next, rebuilt, system, factor);
                });
    }

    /**
     * 摘要模型在 compact() 调用时构建，这里显式恢复本轮归属，压缩调用不依赖中间件线程的 ThreadLocal。
     */
    private Mono<AgentXCompactionService.Outcome> compactWithBilling(RuntimeContext ctx, ReasoningInput input,
                                                                     List<Msg> messages, double factor,
                                                                     int keepMessages, String trigger, int iteration) {
        LlmBillingSubject billing = runContext.getBillingSubject();
        LlmBillingSubject previous = LlmBillingContext.current();
        LlmBillingContext.set(billing);
        try {
            return compactionService.compact(session, runContext.getTurnId(), ctx, messages, input.tools(),
                    keepMessages, factor, trigger, iteration);
        } finally {
            LlmBillingContext.set(previous);
        }
    }

    /** 子代理运行在独立 childSession；会话标识不一致即视为子会话。 */
    private boolean isSubagentContext(RuntimeContext ctx) {
        return ctx != null && ctx.getSessionId() != null
                && !ctx.getSessionId().equals(runContext.getSessionId());
    }

    private boolean shouldCompact(List<Msg> messages, List<ToolSchema> tools, double factor, Msg system) {
        int conversationSize = messages.size() - (system == null ? 0 : 1);
        int keepMessages = compactionService.keepMessages();
        if (conversationSize < compactionService.minMessages() || conversationSize <= keepMessages) {
            return false;
        }
        if (!compactionService.hasConfiguredWindow(session)) {
            // 未配置窗口时比例口径不可信（兜底窗口只是猜测），改按用户轮次触发；
            // 有效窗口仍用于计量展示与超限自愈
            return userTurns(messages) >= compactionService.turnThreshold();
        }
        long estimate = compactionService.estimateTotal(messages, tools, factor);
        long trigger = (long) (compactionService.window(session) * compactionService.ratio());
        if (estimate < trigger) {
            return false;
        }
        long lastEstimate = runContext.getLastCompactionEstimate();
        return lastEstimate <= 0 || estimate - lastEstimate >= compactionService.minNewTokens();
    }

    /** 当前上下文中累积的用户轮次（摘要消息按框架约定也是 USER，会自然计入）。 */
    private int userTurns(List<Msg> messages) {
        int count = 0;
        for (Msg msg : messages) {
            if (msg.getRole() == MsgRole.USER) {
                count++;
            }
        }
        return count;
    }

    /** 模型调用包一层超限自愈；非超限错误原样抛出。 */
    private Flux<AgentEvent> guarded(Agent agent, RuntimeContext ctx, ReasoningInput input,
                                     Function<ReasoningInput, Flux<AgentEvent>> next,
                                     List<Msg> messages, Msg system, double factor) {
        return next.apply(input).onErrorResume(error ->
                recoverOnOverflow(agent, ctx, input, next, messages, system, factor, error));
    }

    private Flux<AgentEvent> recoverOnOverflow(Agent agent, RuntimeContext ctx, ReasoningInput input,
                                               Function<ReasoningInput, Flux<AgentEvent>> next,
                                               List<Msg> messages, Msg system, double factor, Throwable error) {
        if (!AgentXContextOverflow.isOverflow(error) || !runContext.markOverflowRecovered()) {
            return Flux.error(error);
        }
        int reported = AgentXContextOverflow.reportedWindow(error);
        long rejectedEstimate = rejectedEstimate(messages, input.tools(), factor);
        int window = compactionService.shrinkWindow(session, rejectedEstimate, reported);
        int keepMessages = compactionService.recoveryKeepMessages();
        int iteration = runContext.nextCompactionIteration();
        log.warn("AgentX 上下文超限，压缩后自动重试: sessionId={}, 被拒估算={}, 服务端窗口={}, "
                        + "有效窗口={}, 保留尾部={}",
                session.getSessionId(), rejectedEstimate, reported, window, keepMessages);
        return compactWithBilling(ctx, input, messages, factor,
                keepMessages, "overflow", iteration)
                .onErrorResume(compactError -> {
                    if (ExceptionUtils.containsInterruptedException(compactError)) {
                        return Mono.error(compactError);
                    }
                    log.warn("AgentX 超限自愈压缩失败，保留原始错误: sessionId={}, reason={}",
                            session.getSessionId(), compactError.getMessage());
                    return Mono.just(AgentXCompactionService.Outcome.empty());
                })
                .flatMapMany(outcome -> {
                    if (!outcome.present()) {
                        return Flux.error(error);
                    }
                    applyToContext(RuntimeContext.resolveAgentState(ctx, agent), outcome.compacted());
                    runContext.noteCompaction(outcome.contextAfter());
                    List<Msg> rebuilt = rebuiltMessages(system, outcome.compacted());
                    return next.apply(rebuildInput(input, rebuilt));
                });
    }

    /** 被拒请求的估算：优先用模型包装层记录的分项总量 × 校准系数，缺失时现算。 */
    private long rejectedEstimate(List<Msg> messages, List<ToolSchema> tools, double factor) {
        AgentXContextBreakdown.Estimate breakdown = runContext.getRequestBreakdown();
        if (breakdown != null && breakdown.total() > 0) {
            return Math.round(breakdown.total() * factor);
        }
        return compactionService.estimateTotal(messages, tools, factor);
    }

    private ReasoningInput rebuildInput(ReasoningInput input, List<Msg> rebuilt) {
        return new ReasoningInput(rebuilt, input.tools(), input.options());
    }

    private List<Msg> rebuiltMessages(Msg system, List<Msg> compacted) {
        List<Msg> rebuilt = new ArrayList<>(compacted.size() + 1);
        if (system != null) {
            rebuilt.add(system);
        }
        rebuilt.addAll(compacted);
        return rebuilt;
    }

    private Msg systemOf(List<Msg> messages) {
        if (!messages.isEmpty() && messages.get(0).getRole() == MsgRole.SYSTEM) {
            return messages.get(0);
        }
        return null;
    }

    private void applyToContext(AgentState state, List<Msg> compacted) {
        if (state == null) {
            return;
        }
        try {
            List<Msg> context = state.contextMutable();
            context.clear();
            context.addAll(compacted);
        } catch (Exception e) {
            log.warn("AgentX 压缩结果写入 AgentState 失败: sessionId={}, reason={}",
                    session.getSessionId(), e.getMessage());
        }
    }
}
