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

import cn.xjbpm.rule.agentx.kernel.AgentXContextBreakdown;
import cn.xjbpm.rule.service.llm.LlmBillingSubject;
import lombok.Getter;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 单轮事件桥的运行时上下文：正文缓冲、用量累计、是否挂起。
 * <p>
 * 只在该轮的事件消费链上读写；跨线程可见性用原子类型保证。
 * {@code blocks} 按事件顺序记录思考/正文/工具卡，轮次结束时随助手消息一起落库，
 * 使刷新后的消息流仍能还原真实的执行顺序（而不是只有最终文本）。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
@Getter
public class AgentXRunContext {

    private final String sessionId;
    private final String turnId;
    private final AgentXTurnBuffer buffer;

    private final AtomicLong tokensIn = new AtomicLong();
    private final AtomicLong tokensOut = new AtomicLong();
    private final AtomicBoolean suspended = new AtomicBoolean(false);

    private final List<Map<String, Object>> blocks = new ArrayList<>();
    private final Map<String, Map<String, Object>> liveBlocks = new ConcurrentHashMap<>();

    /** 子代理运行卡片：runId → 卡片（与 blocks 中同一对象，按事件持续更新） */
    private final Map<String, Map<String, Object>> subagentCards = new LinkedHashMap<>();

    /** 本轮知识库引用：按文档归并（同一文档一个编号），父/子代理共用 */
    private final List<Map<String, Object>> citations = new ArrayList<>();

    private static final int MAX_CITATIONS = 20;
    private static final int MAX_CITATION_SNIPPETS = 8;
    private static final int MAX_CITATION_CONTENT = 4000;

    /** source（父会话/子代理名）→ 最近一张运行中的 runId；同一 agent 并行时按最近一张归卡 */
    private final Map<String, String> subagentRunningBySource = new ConcurrentHashMap<>();

    /** 子代理最后一段正文，用作卡片摘要；只保留最后一个文本块 */
    private final Map<String, StringBuilder> subagentLastText = new ConcurrentHashMap<>();

    /**
     * 子代理工具缓冲：与父 {@link AgentXTurnBuffer} 隔离。
     * 并行子代理在同一轮事件流上交错到达，不能写入父缓冲；键为 source + toolCallId。
     */
    private final Map<String, StringBuilder> subagentToolArgs = new ConcurrentHashMap<>();
    private final Map<String, StringBuilder> subagentToolResults = new ConcurrentHashMap<>();

    /** 子代理产出导入产出区时已处理的附件 fileId；并行子代理返回同一附件时只登记一次 */
    private final Set<Long> importedAttachmentIds = ConcurrentHashMap.newKeySet();

    /** 上一次贴用量时对应的正文块下标；只有其后新产生的正文块才承接下一次调用的用量 */
    private int usageStampedIndex = -1;

    /** 最近一次模型请求的分项估算；模型包装层在发请求前写入，用量事件到达时读取校准 */
    private volatile AgentXContextBreakdown.Estimate requestBreakdown;

    /** 审批/等待恢复的回合：跳过自动压缩，避免压缩与恢复输入交错 */
    private volatile boolean resumed;

    /** 本轮计费归属；模型包装层据此做预算预占与用量记账 */
    private volatile LlmBillingSubject billingSubject;

    /** 本轮实际生效的主智能体；工厂解析一次后写入，供 Turn 快照与调度统计归因 */
    private volatile Long mainAgentId;
    private volatile String mainAgentName;

    /** 本轮自动压缩次数与最近一次压缩后的估算，控制压缩频率 */
    private final AtomicInteger compactionCount = new AtomicInteger();
    private volatile long lastCompactionEstimate;

    /** 超限自愈每轮只做一次：重试仍超限时直接报错，避免无限循环 */
    private final AtomicBoolean overflowRecovered = new AtomicBoolean(false);

    /** 单轮插话队列上限：超出视为异常客户端，拒绝入队 */
    private static final int MAX_PENDING_INTERJECTIONS = 20;

    private final Object interjectionLock = new Object();
    private final Deque<Interjection> pendingInterjections = new ArrayDeque<>();
    private final List<Long> deliveredInterjectionIds = new ArrayList<>();
    private boolean interjectionsClosed;

    /** 一条待注入的插话：消息 id 用于回合结束时回标未生效 */
    public record Interjection(Long messageId, String text) {
    }

    public AgentXRunContext(String sessionId, String turnId, AgentXTurnBuffer buffer) {
        this.sessionId = sessionId;
        this.turnId = turnId;
        this.buffer = buffer;
    }

    // ---- 用量与状态 ----

    public void addUsage(long input, long output) {
        tokensIn.addAndGet(Math.max(0, input));
        tokensOut.addAndGet(Math.max(0, output));
    }

    public void setRequestBreakdown(AgentXContextBreakdown.Estimate requestBreakdown) {
        this.requestBreakdown = requestBreakdown;
    }

    public void setBillingSubject(LlmBillingSubject billingSubject) {
        this.billingSubject = billingSubject;
    }

    public void setMainAgent(Long mainAgentId, String mainAgentName) {
        this.mainAgentId = mainAgentId;
        this.mainAgentName = mainAgentName;
    }

    public void markResumed() {
        resumed = true;
    }

    /** 压缩迭代序号，写入事件与摘要行便于排查。 */
    public int nextCompactionIteration() {
        return compactionCount.incrementAndGet();
    }

    /** 记录一次成功压缩后的上下文估算，作为「至少新增多少 token 再压」的基线。 */
    public void noteCompaction(long contextAfter) {
        lastCompactionEstimate = Math.max(0, contextAfter);
    }

    /** 抢占本轮的超限自愈名额；返回 true 表示由当前调用执行压缩并重试。 */
    public boolean markOverflowRecovered() {
        return overflowRecovered.compareAndSet(false, true);
    }

    public void markSuspended() {
        suspended.set(true);
    }

    // ---- 插话队列 ----

    /**
     * 加入一条插话；回合已进入收尾（{@link #closeInterjections()} 之后）返回 false，
     * 由调用方按「未生效」落库。
     */
    public boolean enqueueInterjection(Long messageId, String text) {
        synchronized (interjectionLock) {
            if (interjectionsClosed || pendingInterjections.size() >= MAX_PENDING_INTERJECTIONS) {
                return false;
            }
            pendingInterjections.addLast(new Interjection(messageId, text));
            return true;
        }
    }

    /** 撤出一条尚未注入的插话；已注入或不在队列中返回 false，由调用方按「无法撤回」处理。 */
    public boolean removeInterjection(Long messageId) {
        if (messageId == null) {
            return false;
        }
        synchronized (interjectionLock) {
            Iterator<Interjection> iterator = pendingInterjections.iterator();
            while (iterator.hasNext()) {
                if (messageId.equals(iterator.next().messageId())) {
                    iterator.remove();
                    return true;
                }
            }
            return false;
        }
    }

    /** 取出全部待注入插话并登记为已生效；每次推理步进调用一次。 */
    public List<Interjection> drainInterjections() {
        synchronized (interjectionLock) {
            if (pendingInterjections.isEmpty()) {
                return List.of();
            }
            List<Interjection> drained = new ArrayList<>(pendingInterjections);
            pendingInterjections.clear();
            for (Interjection interjection : drained) {
                deliveredInterjectionIds.add(interjection.messageId());
            }
            return drained;
        }
    }

    /** 回合收尾：关闭队列并返回从未注入的插话消息 id。 */
    public List<Long> closeInterjections() {
        synchronized (interjectionLock) {
            interjectionsClosed = true;
            List<Long> dropped = new ArrayList<>(pendingInterjections.size());
            for (Interjection interjection : pendingInterjections) {
                dropped.add(interjection.messageId());
            }
            pendingInterjections.clear();
            return dropped;
        }
    }

    // ---- 流式块与工具调用 ----

    public synchronized void appendBlockDelta(String kind, String blockId, String delta) {
        if (blockId == null || delta == null || delta.isEmpty()) {
            return;
        }
        Map<String, Object> block = liveBlocks.get(blockKey(kind, blockId));
        if (block == null || !Boolean.TRUE.equals(block.get("isStreaming"))) {
            block = beginBlock(kind, blockId);
        }
        block.put("content", String.valueOf(block.getOrDefault("content", "")) + delta);
    }

    /**
     * 开启一个正文/思考块；同名块已结束时（下一次模型调用会复用 "text"/"thinking"
     * 这类 blockId）另起一块，保证工具前后的文本段按真实时序分段，而不是叠在旧块上。
     */
    public synchronized Map<String, Object> beginBlock(String kind, String blockId) {
        String key = blockKey(kind, blockId);
        Map<String, Object> existing = liveBlocks.get(key);
        if (existing != null && Boolean.TRUE.equals(existing.get("isStreaming"))) {
            return existing;
        }
        Map<String, Object> block = new LinkedHashMap<>();
        block.put("type", kind);
        block.put("blockId", blockId);
        block.put("content", "");
        block.put("isStreaming", true);
        block.put("startTime", System.currentTimeMillis());
        blocks.add(block);
        if (blockId != null) {
            liveBlocks.put(key, block);
        }
        return block;
    }

    public synchronized void endBlock(String kind, String blockId) {
        Map<String, Object> block = liveBlocks.get(blockKey(kind, blockId));
        if (block != null) {
            block.put("isStreaming", false);
            block.put("endTime", System.currentTimeMillis());
        }
    }

    public synchronized void beginTool(String toolCallId, String toolName) {
        if (toolCallId == null || liveBlocks.containsKey(blockKey("tool", toolCallId))) {
            return;
        }
        Map<String, Object> block = new LinkedHashMap<>();
        block.put("type", "tool_call");
        block.put("id", toolCallId);
        block.put("toolName", toolName);
        block.put("parameters", Map.of());
        block.put("result", null);
        block.put("status", "pending");
        block.put("startTime", System.currentTimeMillis());
        blocks.add(block);
        liveBlocks.put(blockKey("tool", toolCallId), block);
    }

    public synchronized void setToolInput(String toolCallId, Object input) {
        Map<String, Object> block = liveBlocks.get(blockKey("tool", toolCallId));
        if (block != null && input != null) {
            block.put("parameters", input);
        }
    }

    public synchronized void finishTool(String toolCallId, Object result, String status) {
        Map<String, Object> block = liveBlocks.get(blockKey("tool", toolCallId));
        if (block == null) {
            return;
        }
        block.put("result", result);
        block.put("status", status);
        long endTime = System.currentTimeMillis();
        block.put("endTime", endTime);
        Object start = block.get("startTime");
        if (start instanceof Number number) {
            block.put("durationMs", endTime - number.longValue());
        }
    }

    /**
     * 把本次模型调用的用量贴到最近产生的一段正文上，随 blocks 一起落库。
     * 纯工具调用轮没有新正文，用量只汇总到轮次总量，不贴块。
     */
    public synchronized void stampUsageOnLastResponse(Map<String, Object> usage) {
        int lastResponse = -1;
        for (int i = blocks.size() - 1; i >= 0; i--) {
            if ("response".equals(blocks.get(i).get("type"))) {
                lastResponse = i;
                break;
            }
        }
        if (lastResponse < 0 || lastResponse <= usageStampedIndex) {
            return;
        }
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("inputTokens", usage.get("inputTokens"));
        view.put("outputTokens", usage.get("outputTokens"));
        view.put("totalTokens", usage.get("totalTokens"));
        blocks.get(lastResponse).put("usage", view);
        usageStampedIndex = lastResponse;
    }

    /** 回合取消：未完成的工具卡标记失败，与前端 run_finished 的收尾口径一致。 */
    public synchronized void markPendingToolsFailed(String result) {
        for (Map<String, Object> block : blocks) {
            if ("tool_call".equals(block.get("type")) && "pending".equals(block.get("status"))) {
                block.put("status", "error");
                if (block.get("result") == null) {
                    block.put("result", result);
                }
                block.put("endTime", System.currentTimeMillis());
            }
        }
    }

    // ---- 子代理卡片与子缓冲 ----

    /**
     * 登记一次子代理运行。{@code runId} 取框架 {@code AgentStartEvent.replyId}，
     * 前端按它合并 started/finished 与后续修正事件。
     */
    public synchronized Map<String, Object> beginSubagent(String runId, String agentId,
                                                          String childSessionId, String source,
                                                          String agentName) {
        String effectiveRunId = runId == null || runId.isBlank()
                ? UUID.randomUUID().toString().replace("-", "") : runId;
        Map<String, Object> existing = subagentCards.get(effectiveRunId);
        if (existing != null) {
            return existing;
        }
        Map<String, Object> card = new LinkedHashMap<>();
        card.put("type", "subagent");
        card.put("runId", effectiveRunId);
        card.put("agentId", agentId);
        if (agentName != null && !agentName.isBlank()) {
            card.put("agentName", agentName);
        }
        if (childSessionId != null && !childSessionId.isBlank()) {
            card.put("childSessionId", childSessionId);
        }
        if (source != null && !source.isBlank()) {
            card.put("source", source);
        }
        card.put("status", "running");
        card.put("summary", "");
        card.put("tokensIn", 0L);
        card.put("tokensOut", 0L);
        card.put("toolCalls", 0);
        card.put("startTime", System.currentTimeMillis());
        card.put("isStreaming", true);
        blocks.add(card);
        subagentCards.put(effectiveRunId, card);
        if (source != null && !source.isBlank()) {
            subagentRunningBySource.put(source, effectiveRunId);
        }
        return card;
    }

    /** 子代理新文本块开始：摘要只取最后一个文本块。 */
    public synchronized void resetSubagentText(String source) {
        if (source == null) {
            return;
        }
        subagentLastText.put(source, new StringBuilder());
        Map<String, Object> card = latestSubagentCard(source);
        if (card != null) {
            card.put("summary", "");
        }
    }

    /** 子代理正文增量：累积为卡片摘要，不进入父正文缓冲。 */
    public synchronized void noteSubagentText(String source, String delta) {
        if (source == null || delta == null || delta.isEmpty()) {
            return;
        }
        StringBuilder text = subagentLastText.computeIfAbsent(source, key -> new StringBuilder());
        text.append(delta);
        Map<String, Object> card = latestSubagentCard(source);
        if (card != null) {
            card.put("summary", text.toString());
        }
    }

    /** 子代理最近一段正文（AgentEnd 时作为完成摘要）。 */
    public String subagentText(String source) {
        StringBuilder text = subagentLastText.get(source);
        return text == null ? "" : text.toString();
    }

    public synchronized void noteSubagentUsage(String source, long input, long output) {
        Map<String, Object> card = latestSubagentCard(source);
        if (card == null) {
            return;
        }
        card.put("tokensIn", longValue(card.get("tokensIn")) + Math.max(0, input));
        card.put("tokensOut", longValue(card.get("tokensOut")) + Math.max(0, output));
    }

    public synchronized void noteSubagentToolCall(String source) {
        Map<String, Object> card = latestSubagentCard(source);
        if (card != null) {
            card.put("toolCalls", intValue(card.get("toolCalls")) + 1);
        }
    }

    /** 子代理触发人工确认：父回合不挂起，卡片标记 blocked，等待强制同步超时收尾。 */
    public synchronized void markSubagentBlocked(String source) {
        Map<String, Object> card = latestSubagentCard(source);
        if (card != null && "running".equals(card.get("status"))) {
            card.put("status", "blocked");
        }
    }

    /**
     * 完成一次子代理运行；summary 为 null 表示保留已有摘要。
     * 返回卡片快照，供事件桥发布 finished 事件；runId 不存在时返回 null。
     */
    public synchronized Map<String, Object> finishSubagent(String runId, String status, String summary) {
        Map<String, Object> card = runId == null ? null : subagentCards.get(runId);
        if (card == null) {
            return null;
        }
        applyFinish(card, status, summary);
        return new LinkedHashMap<>(card);
    }

    /**
     * 父代理看到的 agent_spawn 结果与本地事件不一致时二次修正：
     * 同一 agentId 优先取仍在运行的卡片，否则取最近创建的一张。
     */
    public synchronized Map<String, Object> correctFinished(String agentId, String status, String summary) {
        Map<String, Object> target = null;
        for (Map<String, Object> card : subagentCards.values()) {
            if (!String.valueOf(card.get("agentId")).equals(String.valueOf(agentId))) {
                continue;
            }
            String cardStatus = String.valueOf(card.get("status"));
            if ("running".equals(cardStatus) || "blocked".equals(cardStatus)) {
                target = card;
            }
        }
        if (target == null) {
            for (Map<String, Object> card : subagentCards.values()) {
                if (String.valueOf(card.get("agentId")).equals(String.valueOf(agentId))) {
                    target = card;
                }
            }
        }
        if (target == null) {
            return null;
        }
        applyFinish(target, status, summary);
        return new LinkedHashMap<>(target);
    }

    /** 回合收尾：所有仍处于 running/blocked 的卡片统一置终态，返回终态快照。 */
    public synchronized List<Map<String, Object>> finishUnfinishedSubagents(String status) {
        List<Map<String, Object>> finished = new ArrayList<>();
        for (Map<String, Object> card : subagentCards.values()) {
            String cardStatus = String.valueOf(card.get("status"));
            if (!"running".equals(cardStatus) && !"blocked".equals(cardStatus)) {
                continue;
            }
            applyFinish(card, status, null);
            finished.add(new LinkedHashMap<>(card));
        }
        return finished;
    }

    public synchronized Map<String, Object> subagentCard(String runId) {
        Map<String, Object> card = runId == null ? null : subagentCards.get(runId);
        return card == null ? null : new LinkedHashMap<>(card);
    }

    /** 按 runId 取卡片；供测试与事件桥构造负载。 */
    public synchronized Map<String, Map<String, Object>> subagentCards() {
        Map<String, Map<String, Object>> copy = new LinkedHashMap<>();
        subagentCards.forEach((runId, card) -> copy.put(runId, new LinkedHashMap<>(card)));
        return copy;
    }

    public void appendSubagentToolArg(String source, String toolCallId, String delta) {
        appendToBuffer(subagentToolArgs, subagentToolKey(source, toolCallId), delta);
    }

    public String subagentToolArgs(String source, String toolCallId) {
        return bufferText(subagentToolArgs, subagentToolKey(source, toolCallId));
    }

    public void appendSubagentToolResult(String source, String toolCallId, String delta) {
        appendToBuffer(subagentToolResults, subagentToolKey(source, toolCallId), delta);
    }

    public String subagentToolResult(String source, String toolCallId) {
        return bufferText(subagentToolResults, subagentToolKey(source, toolCallId));
    }

    public void clearSubagentToolBuffers(String source, String toolCallId) {
        String key = subagentToolKey(source, toolCallId);
        subagentToolArgs.remove(key);
        subagentToolResults.remove(key);
    }

    /** 抢占附件导入名额；返回 true 表示由当前调用负责登记，false 表示已处理过。 */
    public boolean markAttachmentImported(Long fileId) {
        return fileId != null && importedAttachmentIds.add(fileId);
    }

    private void applyFinish(Map<String, Object> card, String status, String summary) {
        if (summary != null) {
            card.put("summary", summary);
        }
        card.put("status", status);
        card.put("isStreaming", false);
        if (card.get("endTime") == null) {
            long endTime = System.currentTimeMillis();
            card.put("endTime", endTime);
            card.put("durationMs", Math.max(0, endTime - longValue(card.get("startTime"))));
        }
    }

    private Map<String, Object> latestSubagentCard(String source) {
        if (source == null) {
            return null;
        }
        String runId = subagentRunningBySource.get(source);
        if (runId != null) {
            return subagentCards.get(runId);
        }
        Map<String, Object> latest = null;
        for (Map<String, Object> card : subagentCards.values()) {
            if (source.equals(card.get("source"))) {
                latest = card;
            }
        }
        return latest;
    }

    private String subagentToolKey(String source, String toolCallId) {
        return (source == null ? "" : source) + "\u0000" + toolCallId;
    }

    private void appendToBuffer(Map<String, StringBuilder> buffers, String key, String delta) {
        if (key == null || delta == null || delta.isEmpty()) {
            return;
        }
        StringBuilder builder = buffers.computeIfAbsent(key, ignored -> new StringBuilder());
        synchronized (builder) {
            builder.append(delta);
        }
    }

    private String bufferText(Map<String, StringBuilder> buffers, String key) {
        StringBuilder builder = buffers.get(key);
        if (builder == null) {
            return "";
        }
        synchronized (builder) {
            return builder.toString();
        }
    }

    private long longValue(Object value) {
        return value instanceof Number number ? number.longValue() : 0L;
    }

    private int intValue(Object value) {
        return value instanceof Number number ? number.intValue() : 0;
    }

    // ---- 知识引用 ----

    /**
     * 收集本轮知识库引用：按文档归并，同一文档的多个命中片段进入 snippets。
     * 编号优先沿用检索阶段分配的 citationIndex，模型正文里的 [n] 才能和引用列表对上；
     * 父代理与子代理共享同一份列表，避免子代理检索到的依据在最终回答下方缺失。
     */
    @SuppressWarnings("unchecked")
    public synchronized void addCitations(List<Map<String, Object>> documents) {
        if (documents == null || documents.isEmpty()) {
            return;
        }
        for (Map<String, Object> item : documents) {
            if (item == null) {
                continue;
            }
            long documentId = longValue(item.get("documentId"));
            if (documentId <= 0) {
                continue;
            }
            Map<String, Object> existing = findCitation(documentId);
            if (existing == null) {
                if (citations.size() >= MAX_CITATIONS) {
                    continue;
                }
                existing = newDocument(item);
                citations.add(existing);
            }
            mergeSnippets(existing, (List<Map<String, Object>>) item.get("snippets"));
        }
    }

    private Map<String, Object> findCitation(long documentId) {
        for (Map<String, Object> citation : citations) {
            if (longValue(citation.get("documentId")) == documentId) {
                return citation;
            }
        }
        return null;
    }

    private Map<String, Object> newDocument(Map<String, Object> item) {
        Map<String, Object> document = new LinkedHashMap<>(item);
        int index = intValue(item.get("citationIndex"));
        document.put("index", index > 0 ? index : nextCitationIndex());
        double score = item.get("score") instanceof Number number ? number.doubleValue() : 0D;
        document.put("score", score);
        document.put("snippets", new ArrayList<Map<String, Object>>());
        return document;
    }

    private int nextCitationIndex() {
        int max = 0;
        for (Map<String, Object> citation : citations) {
            max = Math.max(max, intValue(citation.get("index")));
        }
        return max + 1;
    }

    private void mergeSnippets(Map<String, Object> document, List<Map<String, Object>> snippets) {
        if (snippets == null || snippets.isEmpty()) {
            return;
        }
        List<Map<String, Object>> target = (List<Map<String, Object>>) document.get("snippets");
        for (Map<String, Object> snippet : snippets) {
            long chunkId = longValue(snippet.get("chunkId"));
            if (chunkId <= 0 || containsSnippet(target, chunkId)) {
                continue;
            }
            if (target.size() < MAX_CITATION_SNIPPETS) {
                Map<String, Object> copy = new LinkedHashMap<>(snippet);
                Object content = copy.get("content");
                if (content != null && String.valueOf(content).length() > MAX_CITATION_CONTENT) {
                    copy.put("content", String.valueOf(content).substring(0, MAX_CITATION_CONTENT) + "…");
                }
                target.add(copy);
            }
            double score = snippet.get("score") instanceof Number number ? number.doubleValue() : 0D;
            if (score > (document.get("score") instanceof Number number ? number.doubleValue() : 0D)) {
                document.put("score", score);
            }
        }
    }

    private boolean containsSnippet(List<Map<String, Object>> snippets, long chunkId) {
        for (Map<String, Object> snippet : snippets) {
            if (longValue(snippet.get("chunkId")) == chunkId) {
                return true;
            }
        }
        return false;
    }

    // ---- 快照 ----

    public synchronized List<Map<String, Object>> citationsSnapshot() {
        List<Map<String, Object>> copy = new ArrayList<>(citations.size());
        for (Map<String, Object> citation : citations) {
            copy.add(new LinkedHashMap<>(citation));
        }
        return copy;
    }

    /** 结束时取一份有序副本，正文/思考块只保留有内容的。 */
    public synchronized List<Map<String, Object>> blocksSnapshot() {
        List<Map<String, Object>> copy = new ArrayList<>(blocks.size());
        for (Map<String, Object> block : blocks) {
            Object content = block.get("content");
            if (("thinking".equals(block.get("type")) || "response".equals(block.get("type")))
                    && (content == null || String.valueOf(content).isBlank())) {
                continue;
            }
            copy.add(new LinkedHashMap<>(block));
        }
        return copy;
    }

    private String blockKey(String kind, String blockId) {
        return kind + ":" + blockId;
    }
}
