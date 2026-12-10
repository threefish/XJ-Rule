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

import cn.xjbpm.rule.agentx.config.AgentXProperties;
import cn.xjbpm.rule.agentx.kernel.AgentXBillingModel;
import cn.xjbpm.rule.agentx.kernel.AgentXContextBreakdown;
import cn.xjbpm.rule.agentx.kernel.AgentXModelFactory;
import cn.xjbpm.rule.agentx.session.AgentXMessageService;
import cn.xjbpm.rule.agentx.session.AgentXSessionService;
import cn.xjbpm.rule.agentx.stream.AgentXEventPublisher;
import cn.xjbpm.rule.agentx.stream.AgentXEventType;
import cn.xjbpm.rule.repository.entity.AgentXMessageEntity;
import cn.xjbpm.rule.repository.entity.AgentXSessionEntity;
import cn.xjbpm.rule.service.llm.LlmBillingContext;
import cn.xjbpm.rule.service.llm.LlmBillingSubject;
import cn.xjbpm.rule.service.llm.LlmQuotaService;
import cn.xjbpm.rule.service.llm.LlmUsageRecorder;
import cn.xjbpm.rule.service.llm.LlmUsageSource;
import cn.xjbpm.rule.vo.AgentXChatVO;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.agentscope.core.agent.RuntimeContext;
import io.agentscope.core.message.ContentBlock;
import io.agentscope.core.message.Msg;
import io.agentscope.core.message.MsgRole;
import io.agentscope.core.message.TextBlock;
import io.agentscope.core.model.Model;
import io.agentscope.core.model.ToolSchema;
import io.agentscope.harness.agent.memory.compaction.CompactionConfig;
import io.agentscope.harness.agent.memory.compaction.ConversationCompactor;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import reactor.core.publisher.Mono;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;

/**
 * 上下文压缩与摘要落库。
 * <p>
 * 触发口径分两种：模型管理配置了窗口时按「本地估算 × 会话校准系数 / 窗口 ≥ 比例」；
 * 未配置窗口时比例口径不可信，改按用户轮次（每 N 轮）触发。估算与计量条同源；
 * 摘要与压缩区间交给框架 {@link ConversationCompactor}，本类只负责三件事：
 * 触发决策、UI 投影（摘要消息行 + 压缩标记）、事件广播。压缩失败绝不阻断推理。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class AgentXCompactionService {

    /** user/插话/助手 Msg 上挂的 UI 消息行 id，用于确定压缩区间 */
    public static final String METADATA_MESSAGE_ID = "agentx_message_id";

    /** 框架摘要消息的英文包装前缀，落库前剥掉，UI 只展示摘要正文 */
    private static final String FRAMEWORK_SUMMARY_PREFIX = "Here is a summary of the conversation to date:\n\n";

    static final String SUMMARY_PROMPT = """
            你是对话上下文整理助手。下面的历史记录即将被压缩成一段摘要替代，\
            请在保留继续工作所需信息的前提下尽可能精简。

            严格按以下四段输出，没有内容写「无」：

            ## 会话目标
            用户的核心诉求、约束与已完成的关键澄清。

            ## 已确认信息与结论
            关键事实、数据、决策与已排除的方案（含原因）。

            ## 已完成的动作与产出
            执行过的工具调用、改动过的文件/规则流/站点及结果。

            ## 待办与下一步
            尚未完成的事项、进行中的任务与下一步建议。

            只输出摘要正文，不要复述本指令。历史记录如下：

            <messages>
            {messages}
            </messages>\
            """;

    /** 真实超限且解析不到服务端窗口时，按被拒请求估算的 80% 收敛。 */
    private static final double OVERFLOW_SHRINK_RATIO = 0.8;

    private final AgentXProperties properties;
    private final AgentXModelFactory modelFactory;
    private final AgentXMessageService messageService;
    private final AgentXSessionService sessionService;
    private final AgentXEventPublisher publisher;
    private final ObjectMapper objectMapper;
    private final LlmQuotaService quotaService;
    private final LlmUsageRecorder usageRecorder;

    public boolean enabled() {
        return properties.getCompaction().isEnabled();
    }

    public int minMessages() {
        return Math.max(1, properties.getCompaction().getMinMessages());
    }

    public int keepMessages() {
        return Math.max(1, properties.getCompaction().getKeepMessages());
    }

    public int manualKeepMessages() {
        return Math.max(1, properties.getCompaction().getManualKeepMessages());
    }

    public long minNewTokens() {
        return Math.max(0, properties.getCompaction().getMinNewTokens());
    }

    /** 未配置窗口时的轮次触发阈值：每 N 个用户轮次压缩一次。 */
    public int turnThreshold() {
        return Math.max(2, properties.getCompaction().getTurnThreshold());
    }

    public double ratio() {
        double ratio = properties.getCompaction().getRatio();
        if (!Double.isFinite(ratio) || ratio <= 0 || ratio >= 1) {
            return 0.72;
        }
        return ratio;
    }

    /** 会话校准系数：真实 prompt_tokens / 本地估算，滚动收敛在 1~3。 */
    public double factor(AgentXSessionEntity session) {
        Double value = session.getContextCalibration();
        if (value == null || !Double.isFinite(value)) {
            return 1.0;
        }
        return Math.max(1.0, Math.min(3.0, value));
    }

    /** 有效窗口：会话学习值 > 模型管理配置 > 兜底窗口；仅用于展示与超限自愈。 */
    public int window(AgentXSessionEntity session) {
        Integer learned = session.getLearnedContextWindow();
        if (learned != null && learned > 0) {
            return Math.max(AgentXSessionService.MIN_LEARNED_WINDOW,
                    Math.min(AgentXSessionService.MAX_LEARNED_WINDOW, learned));
        }
        int window = configuredWindow(session);
        return window > 0 ? window : Math.max(1, properties.getCompaction().getFallbackWindow());
    }

    /** 模型管理配置的窗口；未配置返回 0（区别于学习值与兜底窗口）。 */
    public int configuredWindow(AgentXSessionEntity session) {
        try {
            return Math.max(0, modelFactory.contextWindow(session));
        } catch (Exception e) {
            log.debug("AgentX 模型窗口读取失败，按未配置处理: sessionId={}, reason={}",
                    session.getSessionId(), e.getMessage());
            return 0;
        }
    }

    /** 只有配置了窗口才启用比例压缩；未配置时按轮次压缩。 */
    public boolean hasConfiguredWindow(AgentXSessionEntity session) {
        return configuredWindow(session) > 0;
    }

    /**
     * 成功调用后按真实用量校准窗口：prompt + completion 超过当前有效窗口，
     * 说明窗口比配置更大，上调学习值避免过早压缩。
     *
     * @return 当前有效窗口；读取或写库失败返回 0
     */
    public int observeSuccessfulCall(String sessionId, long promptTokens, long completionTokens) {
        long used = Math.max(0, promptTokens) + Math.max(0, completionTokens);
        if (used <= 0) {
            return 0;
        }
        try {
            AgentXSessionEntity session = sessionService.require(sessionId);
            int current = window(session);
            if (used > current) {
                int next = (int) Math.min(AgentXSessionService.MAX_LEARNED_WINDOW, used);
                sessionService.saveLearnedWindow(sessionId, next);
                log.info("AgentX 上下文窗口上调: sessionId={}, {} → {}（真实用量 {} tokens）",
                        sessionId, current, next, used);
                return next;
            }
            return current;
        } catch (Exception e) {
            log.debug("AgentX 上下文窗口校准失败: sessionId={}, reason={}", sessionId, e.getMessage());
            return 0;
        }
    }

    /**
     * 真实超限后下调会话窗口并写回实体：优先采用服务端报出的真实值，解析不到时按
     * 被拒请求估算的 80% 收敛；估算也缺失时按当前窗口的 80% 处理。
     *
     * @param rejectedEstimate 被拒请求的本地估算（已乘校准系数），&lt;=0 表示不可用
     * @param reportedWindow   服务端报出的窗口，&lt;=0 表示未解析到
     * @return 下调后的窗口；写库失败时仍返回计算值
     */
    public int shrinkWindow(AgentXSessionEntity session, long rejectedEstimate, int reportedWindow) {
        int current = window(session);
        int next;
        if (reportedWindow > 0) {
            next = reportedWindow;
        } else if (rejectedEstimate > 0) {
            next = (int) Math.round(rejectedEstimate * OVERFLOW_SHRINK_RATIO);
        } else {
            next = (int) Math.round(current * OVERFLOW_SHRINK_RATIO);
        }
        next = Math.max(AgentXSessionService.MIN_LEARNED_WINDOW,
                Math.min(AgentXSessionService.MAX_LEARNED_WINDOW, next));
        try {
            sessionService.saveLearnedWindow(session.getSessionId(), next);
        } catch (Exception e) {
            log.warn("AgentX 上下文窗口下调写库失败: sessionId={}, reason={}",
                    session.getSessionId(), e.getMessage());
        }
        session.setLearnedContextWindow(next);
        log.info("AgentX 上下文窗口下调: sessionId={}, {} → {}（服务端报数={}, 被拒估算={}）",
                session.getSessionId(), current, next, reportedWindow, rejectedEstimate);
        return next;
    }

    /** 超限自愈压缩保留的尾部条数：比手动压缩更狠，保证重试请求显著变小。 */
    public int recoveryKeepMessages() {
        return Math.max(2, Math.min(manualKeepMessages(), 4));
    }

    /** 全量上下文估算（system + 工具 + 技能 + 消息），已乘校准系数。 */
    public long estimateTotal(List<Msg> messages, List<ToolSchema> tools, double factor) {
        try {
            return Math.round(AgentXContextBreakdown.analyze(messages, tools).total() * factor);
        } catch (Exception e) {
            return 0;
        }
    }

    /** 仅消息区估算，用于压缩前后的历史 token 展示。 */
    int estimateMessages(List<Msg> messages, double factor) {
        try {
            return (int) Math.round(AgentXContextBreakdown.analyze(messages, null).messages() * factor);
        } catch (Exception e) {
            return 0;
        }
    }

    /**
     * 压缩结果。
     *
     * @param compacted 新的会话消息（摘要 + 保留尾部），不含 system
     */
    public record Outcome(List<Msg> compacted, String summary, String summaryId, long lastCompressedId,
                          List<Long> compressedIds, int historyMessages, int historyTokensBefore,
                          int historyTokensAfter, long contextAfter) {

        static Outcome empty() {
            return new Outcome(null, null, null, 0, List.of(), 0, 0, 0, 0);
        }

        public boolean present() {
            return compacted != null && !compacted.isEmpty();
        }
    }

    /**
     * 执行一次压缩。
     *
     * @param messages   完整输入消息（system 可选，位于首位）
     * @param keepMessages 保留尾部条数
     * @param trigger    auto / manual，仅用于事件与排查
     */
    public Mono<Outcome> compact(AgentXSessionEntity session, String turnId, RuntimeContext rc,
                                 List<Msg> messages, List<ToolSchema> tools, int keepMessages,
                                 double factor, String trigger, Integer iteration) {
        return compact(session, turnId, rc, messages, tools, keepMessages, factor, trigger, iteration, null);
    }

    /**
     * @param commit 压缩结果的落盘钩子：返回 false 表示写回冲突/被拒绝，UI 投影与事件一并不写。
     *               手动压缩先以 CAS 写回模型上下文，避免分割线与真实状态不一致。
     */
    public Mono<Outcome> compact(AgentXSessionEntity session, String turnId, RuntimeContext rc,
                                 List<Msg> messages, List<ToolSchema> tools, int keepMessages,
                                 double factor, String trigger, Integer iteration,
                                 Function<List<Msg>, Boolean> commit) {
        Msg system = null;
        List<Msg> conversation;
        if (messages != null && !messages.isEmpty() && messages.get(0).getRole() == MsgRole.SYSTEM) {
            system = messages.get(0);
            conversation = new ArrayList<>(messages.subList(1, messages.size()));
        } else {
            conversation = messages == null ? new ArrayList<>() : new ArrayList<>(messages);
        }
        if (conversation.size() <= keepMessages) {
            return Mono.just(Outcome.empty());
        }
        CompactionConfig config = config(keepMessages);
        // flush/offload 均关闭，MemoryFlushManager 不会被调用，传 null 避免额外的工作区依赖
        ConversationCompactor compactor = new ConversationCompactor(summaryModel(session), null);
        final Msg sys = system;
        return compactor
                .compactIfNeeded(rc, conversation, config, "agentx", session.getSessionId())
                .map(optional -> optional
                        .map(compacted -> {
                            if (commit != null && !Boolean.TRUE.equals(commit.apply(compacted))) {
                                log.info("AgentX 上下文压缩放弃: sessionId={}, reason=状态写回冲突或被拒绝",
                                        session.getSessionId());
                                return Outcome.empty();
                            }
                            return persist(session, turnId, sys, conversation, compacted, tools,
                                    factor, trigger, iteration);
                        })
                        .orElse(Outcome.empty()));
    }

    private CompactionConfig config(int keepMessages) {
        return CompactionConfig.builder()
                // 触发决策已在中间件按校准比例完成，这里强制进入压缩流程
                .triggerMessages(1)
                .keepMessages(keepMessages)
                .keepTokens(0)
                .flushBeforeCompact(false)
                .offloadBeforeCompact(false)
                .summaryPrompt(SUMMARY_PROMPT)
                .build();
    }

    private Model summaryModel(AgentXSessionEntity session) {
        String override = properties.getCompaction().getSummaryModel();
        Long providerId = session.getProviderId();
        String modelId = override == null || override.isBlank() ? session.getModel() : override.trim();
        Model model = override == null || override.isBlank()
                ? modelFactory.create(session)
                : modelFactory.create(providerId, modelId);
        LlmBillingSubject billing = LlmBillingContext.current();
        if (billing == null) {
            return model;
        }
        // 压缩是溢出恢复手段：只记账不预占，避免预算耗尽的会话再也压不动
        AgentXModelFactory.ModelIdentity identity = modelFactory.identity(providerId, modelId);
        return new AgentXBillingModel(model, billing.withSource(LlmUsageSource.COMPRESS),
                identity == null ? providerId : identity.providerId(),
                identity == null ? null : identity.providerName(),
                identity == null ? modelId : identity.modelId(),
                quotaService, usageRecorder, false);
    }

    private Outcome persist(AgentXSessionEntity session, String turnId, Msg system, List<Msg> conversation,
                            List<Msg> compacted, List<ToolSchema> tools, double factor,
                            String trigger, Integer iteration) {
        Msg summaryMsg = compacted.get(0);
        List<Msg> tail = compacted.subList(1, compacted.size());
        int prefixCount = Math.max(0, conversation.size() - tail.size());
        List<Msg> prefix = conversation.subList(0, prefixCount);
        String summaryText = stripSummaryWrapper(textOf(summaryMsg));
        String sessionId = session.getSessionId();

        int historyTokensBefore = estimateMessages(prefix, factor);
        int historyTokensAfter = estimateMessages(List.of(summaryMsg), factor);
        long contextAfter = estimateTotal(withSystem(system, compacted), tools, factor);

        List<Long> originalIds = messageIds(conversation);
        Set<Long> tailIds = new HashSet<>(messageIds(tail));
        List<Long> compressedIds = originalIds.stream().filter(id -> !tailIds.contains(id)).toList();
        int messagesCompressed = compressedIds.size();
        long lastCompressedId = 0;
        if (!compressedIds.isEmpty()) {
            lastCompressedId = compressedIds.get(compressedIds.size() - 1);
            try {
                // 按边界回标：被摘要替代的投影行里，assistant 行没有元数据 id，只能靠 id 区间识别
                messageService.markCompressedBefore(sessionId, lastCompressedId);
            } catch (Exception e) {
                log.warn("AgentX 压缩消息标记失败: sessionId={}, reason={}", sessionId, e.getMessage());
            }
        }

        String summaryId = persistSummaryRow(sessionId, turnId, summaryText, trigger, iteration,
                lastCompressedId, messagesCompressed, historyTokensBefore, historyTokensAfter,
                contextAfter, window(session));

        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("trigger", trigger);
        if (iteration != null) {
            payload.put("iteration", iteration);
        }
        payload.put("historyTokensBefore", historyTokensBefore);
        payload.put("historyTokensAfter", historyTokensAfter);
        payload.put("contextAfter", contextAfter);
        payload.put("historyMessages", prefixCount);
        payload.put("messagesCompressed", compressedIds.size());
        payload.put("summaryId", summaryId);
        payload.put("summary", summaryText);
        payload.put("compressedIds", compressedIds.stream().map(String::valueOf).toList());
        payload.put("lastCompressedId", lastCompressedId);
        payload.put("contextWindow", window(session));
        try {
            publisher.emit(sessionId, turnId, AgentXEventType.CONTEXT_COMPRESSED, payload);
        } catch (Exception e) {
            log.warn("AgentX 压缩事件广播失败: sessionId={}, reason={}", sessionId, e.getMessage());
        }
        log.info("AgentX 上下文压缩完成: sessionId={}, trigger={}, 历史 {} 条 / {}→{} tokens, "
                        + "压缩消息 {} 条, 压缩后估算 {} tokens",
                sessionId, trigger, prefixCount, historyTokensBefore, historyTokensAfter,
                compressedIds.size(), contextAfter);

        return new Outcome(compacted, summaryText, summaryId, lastCompressedId, compressedIds,
                prefixCount, historyTokensBefore, historyTokensAfter, contextAfter);
    }

    /** 摘要消息行只服务 UI 分割线，与 assistant 消息分开落库，模型上下文以 AgentState 为准。 */
    private String persistSummaryRow(String sessionId, String turnId, String summary, String trigger,
                                     Integer iteration, long lastCompressedId, int compressedCount,
                                     int historyTokensBefore, int historyTokensAfter, long contextAfter,
                                     int contextWindow) {
        Map<String, Object> blocks = new LinkedHashMap<>();
        blocks.put("type", "summary");
        blocks.put("trigger", trigger);
        if (iteration != null) {
            blocks.put("iteration", iteration);
        }
        blocks.put("lastCompressedId", lastCompressedId);
        blocks.put("compressedCount", compressedCount);
        blocks.put("historyTokensBefore", historyTokensBefore);
        blocks.put("historyTokensAfter", historyTokensAfter);
        blocks.put("contextAfter", contextAfter);
        blocks.put("contextWindow", contextWindow);
        try {
            AgentXMessageEntity entity = messageService.appendSummary(sessionId, turnId, summary,
                    objectMapper.writeValueAsString(blocks));
            return entity == null ? null : String.valueOf(entity.getId());
        } catch (Exception e) {
            log.warn("AgentX 摘要消息落库失败: sessionId={}, reason={}", sessionId, e.getMessage());
            return null;
        }
    }

    private List<Msg> withSystem(Msg system, List<Msg> conversation) {
        List<Msg> messages = new ArrayList<>(conversation.size() + 1);
        if (system != null) {
            messages.add(system);
        }
        messages.addAll(conversation);
        return messages;
    }

    private List<Long> messageIds(List<Msg> messages) {
        List<Long> ids = new ArrayList<>();
        for (Msg msg : messages) {
            Long id = messageId(msg);
            if (id != null) {
                ids.add(id);
            }
        }
        return ids;
    }

    private Long messageId(Msg msg) {
        if (msg == null || msg.getMetadata() == null) {
            return null;
        }
        Object value = msg.getMetadata().get(METADATA_MESSAGE_ID);
        if (value instanceof Number number) {
            return number.longValue();
        }
        if (value instanceof String text && !text.isBlank()) {
            try {
                return Long.parseLong(text.trim());
            } catch (NumberFormatException ignored) {
                return null;
            }
        }
        return null;
    }

    private String textOf(Msg msg) {
        if (msg == null || msg.getContent() == null) {
            return "";
        }
        StringBuilder text = new StringBuilder();
        for (ContentBlock block : msg.getContent()) {
            if (block instanceof TextBlock tb && tb.getText() != null) {
                text.append(tb.getText());
            }
        }
        return text.toString().strip();
    }

    private String stripSummaryWrapper(String summary) {
        if (summary.startsWith(FRAMEWORK_SUMMARY_PREFIX)) {
            return summary.substring(FRAMEWORK_SUMMARY_PREFIX.length()).strip();
        }
        return summary;
    }

    /** 手动压缩响应负载；与 SSE 事件同构，另带窗口信息。 */
    public AgentXChatVO.CompressResult view(AgentXSessionEntity session, Outcome outcome) {
        AgentXChatVO.CompressResult view = new AgentXChatVO.CompressResult();
        view.setSessionId(session.getSessionId());
        view.setTrigger("manual");
        view.setSummary(outcome.summary());
        view.setSummaryId(outcome.summaryId());
        view.setHistoryMessages(outcome.historyMessages());
        view.setHistoryTokensBefore(outcome.historyTokensBefore());
        view.setHistoryTokensAfter(outcome.historyTokensAfter());
        view.setContextAfter(outcome.contextAfter());
        view.setMessagesCompressed(outcome.compressedIds().size());
        view.setCompressedIds(outcome.compressedIds().stream().map(String::valueOf).toList());
        view.setLastCompressedId(outcome.lastCompressedId());
        view.setContextWindow(window(session));
        return view;
    }
}
