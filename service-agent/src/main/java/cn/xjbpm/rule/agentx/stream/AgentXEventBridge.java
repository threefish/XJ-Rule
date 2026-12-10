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
import cn.xjbpm.rule.agentx.compaction.AgentXCompactionService;
import cn.xjbpm.rule.agentx.config.AgentXProperties;
import cn.xjbpm.rule.agentx.kernel.AgentXContextBreakdown;
import cn.xjbpm.rule.agentx.session.AgentXSessionService;
import cn.xjbpm.rule.agentx.session.AgentXTurnService;
import cn.xjbpm.rule.constant.ToolNames;
import cn.xjbpm.rule.repository.AgentXJobRepository;
import cn.xjbpm.rule.repository.SubagentDefinitionRepository;
import cn.xjbpm.rule.repository.entity.AgentXJobEntity;
import cn.xjbpm.rule.repository.entity.SubagentDefinitionEntity;
import cn.xjbpm.rule.service.ChatFileAttachmentService;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.agentscope.core.event.AgentEndEvent;
import io.agentscope.core.event.AgentEvent;
import io.agentscope.core.event.AgentStartEvent;
import io.agentscope.core.event.ModelCallEndEvent;
import io.agentscope.core.event.RequireExternalExecutionEvent;
import io.agentscope.core.event.RequireUserConfirmEvent;
import io.agentscope.core.event.SubagentExposedEvent;
import io.agentscope.core.event.TextBlockDeltaEvent;
import io.agentscope.core.event.TextBlockEndEvent;
import io.agentscope.core.event.TextBlockStartEvent;
import io.agentscope.core.event.ThinkingBlockDeltaEvent;
import io.agentscope.core.event.ThinkingBlockEndEvent;
import io.agentscope.core.event.ThinkingBlockStartEvent;
import io.agentscope.core.event.ToolCallDeltaEvent;
import io.agentscope.core.event.ToolCallEndEvent;
import io.agentscope.core.event.ToolCallStartEvent;
import io.agentscope.core.event.ToolResultEndEvent;
import io.agentscope.core.event.ToolResultStartEvent;
import io.agentscope.core.event.ToolResultTextDeltaEvent;
import io.agentscope.core.message.ToolResultState;
import io.agentscope.core.message.ToolUseBlock;
import io.agentscope.core.model.ChatUsage;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * AgentScope 事件 → 新协议事件的映射。
 * <p>
 * 三条不变量：<br>
 * 1. 正文只把父代理（{@code source == null}）的增量写入缓冲；子代理正文由前端按 source 归卡，
 * 混入会把子代理内容拼进最终回答。<br>
 * 2. token 用量按轮次汇总所有 {@code ModelCallEndEvent}（父 + 子），source 只做展示。<br>
 * 3. checkpoint 由「时间或字节」阈值触发；结束时补一次，保证重放时正文不丢。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class AgentXEventBridge {

    /** 计划模式与待办是框架内置工具，参数只在流式增量里出现，需按 toolCallId 累积解析。 */
    private static final String TOOL_PLAN_ENTER = "plan_enter";
    private static final String TOOL_PLAN_WRITE = "plan_write";
    private static final String TOOL_PLAN_EXIT = ToolNames.PLAN_EXIT;
    private static final String TOOL_TODO_WRITE = "todo_write";
    private static final String TOOL_WAIT_FOR = ToolNames.WAIT_FOR;
    private static final String TOOL_AGENT_SPAWN = "agent_spawn";
    private static final String TOOL_SEARCH_KNOWLEDGE = ToolNames.SEARCH_KNOWLEDGE;

    /** agent_spawn 同步结果的首行状态；accepted (reused) 之类后缀在取值时截掉。 */
    private static final Pattern SPAWN_STATUS = Pattern.compile("(?m)^status:\\s*([A-Za-z_-]+)");

    private final AgentXEventPublisher publisher;
    private final AgentXTurnService turnService;
    private final AgentXSessionService sessionService;
    private final AgentXCompactionService compactionService;
    private final AgentXProperties properties;
    private final ObjectMapper objectMapper;
    private final AgentXJobRepository jobRepository;
    private final AgentXArtifactService artifactService;
    private final SubagentDefinitionRepository subagentRepository;
    private final ChatFileAttachmentService chatFileAttachmentService;
    private final AgentXToolCallRecorder toolCallRecorder;
    private final AgentXDispatchRecorder dispatchRecorder;

    // ---- 事件分发 ----

    public void onEvent(AgentXRunContext context, AgentEvent event) {
        if (event instanceof TextBlockStartEvent start) {
            if (isParent(event)) {
                context.beginBlock("response", start.getBlockId());
            } else {
                // 子代理正文只进卡片摘要，不写父缓冲
                context.resetSubagentText(event.getSource());
            }
        } else if (event instanceof TextBlockDeltaEvent delta) {
            if (isParent(event)) {
                context.getBuffer().appendText(delta.getDelta());
                context.appendBlockDelta("response", delta.getBlockId(), delta.getDelta());
            } else {
                context.noteSubagentText(event.getSource(), delta.getDelta());
            }
            emitDelta(context, event, AgentXEventType.TEXT_DELTA, delta.getDelta(),
                    mapOf("blockId", delta.getBlockId()));
            if (isParent(event)) {
                checkpointIfNeeded(context, false);
            }
        } else if (event instanceof TextBlockEndEvent end) {
            if (isParent(event)) {
                context.endBlock("response", end.getBlockId());
                checkpointIfNeeded(context, true);
            }
        } else if (event instanceof ThinkingBlockStartEvent start) {
            if (isParent(event)) {
                context.beginBlock("thinking", start.getBlockId());
            }
        } else if (event instanceof ThinkingBlockDeltaEvent delta) {
            if (isParent(event)) {
                context.getBuffer().appendThinking(delta.getDelta());
                context.appendBlockDelta("thinking", delta.getBlockId(), delta.getDelta());
            }
            emitDelta(context, event, AgentXEventType.THINKING_DELTA, delta.getDelta(),
                    mapOf("blockId", delta.getBlockId()));
        } else if (event instanceof ThinkingBlockEndEvent end) {
            if (isParent(event)) {
                context.endBlock("thinking", end.getBlockId());
            }
        } else if (event instanceof ToolCallStartEvent start) {
            if (isParent(event)) {
                context.beginTool(start.getToolCallId(), start.getToolCallName());
            } else {
                context.noteSubagentToolCall(event.getSource());
                dispatchRecorder.onChildToolCall(context.getTurnId(), start.getReplyId());
            }
            publisher.emit(context.getSessionId(), context.getTurnId(), AgentXEventType.TOOL_CALL_START,
                    toolPayload(event, start.getToolCallId(), start.getToolCallName(), null));
            toolCallRecorder.onCallStart(context.getSessionId(), context.getTurnId(),
                    start.getToolCallId(), start.getToolCallName(), event.getSource());
        } else if (event instanceof ToolCallDeltaEvent delta) {
            if (isParent(event)) {
                context.getBuffer().appendToolArg(delta.getToolCallId(), delta.getDelta());
            } else {
                context.appendSubagentToolArg(event.getSource(), delta.getToolCallId(), delta.getDelta());
            }
            publisher.emit(context.getSessionId(), context.getTurnId(), AgentXEventType.TOOL_CALL_DELTA,
                    toolPayload(event, delta.getToolCallId(), delta.getToolCallName(), delta.getDelta()));
        } else if (event instanceof ToolCallEndEvent end) {
            Object input = toolInput(toolArgs(context, event, end.getToolCallId()));
            if (isParent(event)) {
                context.setToolInput(end.getToolCallId(), input);
            }
            Map<String, Object> payload = toolPayload(event, end.getToolCallId(), end.getToolCallName(), null);
            payload.put("input", input);
            AgentXEventRecord callEnd = publisher.emit(context.getSessionId(), context.getTurnId(),
                    AgentXEventType.TOOL_CALL_END, payload);
            if (isParent(event) && TOOL_AGENT_SPAWN.equals(end.getToolCallName())) {
                String spawnAgentId = spawnAgentId(input);
                dispatchRecorder.onSpawnRequest(context.getSessionId(), context.getTurnId(),
                        end.getToolCallId(), spawnAgentId, subagentDisplayName(spawnAgentId), callEnd.seq());
            }
        } else if (event instanceof ToolResultStartEvent start) {
            Map<String, Object> payload = toolPayload(event, start.getToolCallId(), start.getToolCallName(), null);
            payload.put("input", toolInput(toolArgs(context, event, start.getToolCallId())));
            publisher.emit(context.getSessionId(), context.getTurnId(), AgentXEventType.TOOL_RESULT_START,
                    payload);
            toolCallRecorder.onResultStart(context.getSessionId(), context.getTurnId(),
                    start.getToolCallId(), start.getToolCallName(), event.getSource());
        } else if (event instanceof ToolResultTextDeltaEvent delta) {
            if (isParent(event)) {
                context.getBuffer().appendToolResult(delta.getToolCallId(), delta.getDelta());
            } else {
                context.appendSubagentToolResult(event.getSource(), delta.getToolCallId(), delta.getDelta());
            }
            publisher.emit(context.getSessionId(), context.getTurnId(), AgentXEventType.TOOL_RESULT_DELTA,
                    toolPayload(event, delta.getToolCallId(), delta.getToolCallName(), delta.getDelta()));
        } else if (event instanceof ToolResultEndEvent end) {
            String argsJson = toolArgs(context, event, end.getToolCallId());
            Object input = toolInput(argsJson);
            String state = end.getState() == null ? null : end.getState().name();
            String rawResult = toolResult(context, event, end.getToolCallId());
            Map<String, Object> payload = toolPayload(event, end.getToolCallId(), end.getToolCallName(), null);
            payload.put("state", state);
            payload.put("result", truncate(rawResult));
            payload.put("input", input);
            collectKnowledgeCitations(context, end.getToolCallName(), rawResult);
            if (isParent(event)) {
                context.finishTool(end.getToolCallId(), payload.get("result"),
                        "SUCCESS".equals(state) ? "success" : "error");
            }
            AgentXEventRecord resultEnd = publisher.emit(context.getSessionId(), context.getTurnId(),
                    AgentXEventType.TOOL_RESULT_END, payload);
            toolCallRecorder.onResultEnd(context.getSessionId(), context.getTurnId(), end.getToolCallId(),
                    end.getToolCallName(), event.getSource(), state,
                    argsJson == null ? 0 : argsJson.length(),
                    rawResult == null ? 0 : rawResult.length(), rawResult);
            handleControlToolResult(context, event, end, input);
            if (isParent(event) && TOOL_AGENT_SPAWN.equals(end.getToolCallName())) {
                String spawnAgentId = spawnAgentId(input);
                dispatchRecorder.onSpawnResult(context.getSessionId(), context.getTurnId(),
                        end.getToolCallId(), spawnAgentId, subagentDisplayName(spawnAgentId),
                        state, rawResult == null ? null : spawnStatus(rawResult),
                        rawResult == null ? null : spawnError(rawResult), resultEnd.seq());
                correctFromSpawnResult(context, input, String.valueOf(payload.get("result")));
            }
            importSubagentAttachments(context, event, end);
            clearToolBuffers(context, event, end.getToolCallId());
        } else if (event instanceof ModelCallEndEvent end) {
            ChatUsage usage = end.getUsage();
            if (usage != null) {
                context.addUsage(usage.getInputTokens(), usage.getOutputTokens());
                turnService.addUsage(context.getTurnId(), usage.getInputTokens(), usage.getOutputTokens());
                Map<String, Object> payload = new LinkedHashMap<>();
                payload.put("inputTokens", usage.getInputTokens());
                payload.put("outputTokens", usage.getOutputTokens());
                payload.put("totalTokens", usage.getTotalTokens());
                payload.put("cachedTokens", usage.getCachedTokens());
                payload.put("reasoningTokens", usage.getReasoningTokens());
                putSource(payload, event);
                if (isParent(event)) {
                    appendBreakdown(payload, context, usage.getInputTokens());
                    context.stampUsageOnLastResponse(payload);
                    calibrate(context, usage.getInputTokens());
                    int window = compactionService.observeSuccessfulCall(context.getSessionId(),
                            usage.getInputTokens(), usage.getOutputTokens());
                    if (window > 0) {
                        payload.put("window", window);
                    }
                } else {
                    context.noteSubagentUsage(event.getSource(),
                            usage.getInputTokens(), usage.getOutputTokens());
                }
                AgentXEventRecord usageEvent = publisher.emit(context.getSessionId(), context.getTurnId(),
                        AgentXEventType.CONTEXT_USAGE, payload);
                if (isParent(event)) {
                    dispatchRecorder.onMainUsage(context.getTurnId(),
                            usage.getInputTokens(), usage.getOutputTokens(), usageEvent.seq());
                } else {
                    dispatchRecorder.onChildUsage(context.getTurnId(), end.getReplyId(),
                            usage.getInputTokens(), usage.getOutputTokens(), usageEvent.seq());
                }
            } else if (isParent(event)) {
                emitEstimatedUsage(context);
            }
        } else if (event instanceof SubagentExposedEvent exposed) {
            // 当前平台没有 gatewayBridge，这个事件基本不会触发；即使触发也不能当 started 信号，
            // 运行开始的唯一可靠来源是同步路径的 AgentStartEvent。
            log.debug("AgentX 子代理暴露事件（仅记录）: subagentId={}, agentId={}",
                    exposed.getSubagentId(), exposed.getAgentId());
        } else if (event instanceof AgentStartEvent start) {
            if (!isParent(event)) {
                String source = event.getSource();
                String agentId = start.getName();
                String agentName = subagentDisplayName(agentId);
                Map<String, Object> card = context.beginSubagent(start.getReplyId(), agentId,
                        start.getSessionId(), source, agentName);
                Map<String, Object> payload = new LinkedHashMap<>();
                payload.put("runId", card.get("runId"));
                payload.put("subagentId", agentId);
                payload.put("agentId", agentId);
                payload.put("agentName", agentName);
                payload.put("childSessionId", start.getSessionId());
                payload.put("source", source);
                payload.put("startTime", card.get("startTime"));
                AgentXEventRecord started = publisher.emit(context.getSessionId(), context.getTurnId(),
                        AgentXEventType.SUBAGENT_STARTED, payload);
                dispatchRecorder.onChildStart(context.getSessionId(), context.getTurnId(),
                        start.getReplyId(), agentId, agentName, start.getSessionId(), source, started.seq());
                log.info("AgentX 子代理开始: sessionId={}, runId={}, agentId={}, childSessionId={}",
                        context.getSessionId(), card.get("runId"), agentId, start.getSessionId());
            }
        } else if (event instanceof AgentEndEvent end) {
            if (!isParent(event)) {
                String source = event.getSource();
                String summary = truncateSummary(context.subagentText(source));
                String status = summary.isBlank() ? "empty" : "done";
                Map<String, Object> card = context.finishSubagent(end.getReplyId(), status, summary);
                AgentXEventRecord endRecord = card == null ? null : emitSubagentFinishedRecord(context, card);
                dispatchRecorder.onChildEnd(context.getTurnId(), end.getReplyId(), summary,
                        endRecord == null ? null : endRecord.seq());
                if (card != null) {
                    log.info("AgentX 子代理结束: sessionId={}, runId={}, agentId={}, status={}",
                            context.getSessionId(), card.get("runId"), card.get("agentId"), status);
                }
            }
        } else if (event instanceof RequireUserConfirmEvent confirm) {
            if (!isParent(event)) {
                context.markSubagentBlocked(event.getSource());
                dispatchRecorder.onChildBlocked(context.getTurnId(), confirm.getReplyId());
                log.warn("AgentX 子代理触发人工确认，已阻断（父回合不挂起）: source={}", event.getSource());
                return;
            }
            context.markSuspended();
            Map<String, Object> payload = new LinkedHashMap<>();
            payload.put("replyId", confirm.getReplyId());
            String kind = confirmKind(confirm);
            payload.put("kind", kind);
            if (ToolNames.PLAN_EXIT.equals(kind)) {
                attachPlanFile(payload, context.getSessionId());
            }
            List<Map<String, Object>> calls = new ArrayList<>();
            if (confirm.getToolCalls() != null) {
                for (ToolUseBlock call : confirm.getToolCalls()) {
                    Map<String, Object> view = new LinkedHashMap<>();
                    view.put("toolCallId", call.getId());
                    view.put("name", call.getName());
                    view.put("input", call.getInput());
                    calls.add(view);
                }
            }
            payload.put("toolCalls", calls);
            publisher.emit(context.getSessionId(), context.getTurnId(),
                    AgentXEventType.APPROVAL_REQUIRED, payload);
        } else if (event instanceof RequireExternalExecutionEvent external) {
            if (!isParent(event)) {
                context.markSubagentBlocked(event.getSource());
                dispatchRecorder.onChildBlocked(context.getTurnId(), external.getReplyId());
                log.warn("AgentX 子代理触发外部执行确认，已阻断（父回合不挂起）: source={}", event.getSource());
                return;
            }
            context.markSuspended();
            Map<String, Object> payload = new LinkedHashMap<>();
            payload.put("replyId", external.getReplyId());
            String kind = externalKind(external);
            payload.put("kind", kind);
            List<Map<String, Object>> calls = new ArrayList<>();
            for (ToolUseBlock call : external.getToolCalls()) {
                Map<String, Object> view = new LinkedHashMap<>();
                view.put("toolCallId", call.getId());
                view.put("name", call.getName());
                view.put("input", call.getInput());
                calls.add(view);
            }
            payload.put("toolCalls", calls);
            if ("wait".equals(kind)) {
                enrichWaitPayload(payload, external.getToolCalls());
            }
            publisher.emit(context.getSessionId(), context.getTurnId(),
                    AgentXEventType.QUESTION_ASKED, payload);
        }
    }

    // ---- 事件分类与载荷 ----

    /** 外部工具挂起分为等待与提问：等待由扫描器恢复，提问要求用户回答。 */
    private String externalKind(RequireExternalExecutionEvent external) {
        if (external.getToolCalls() != null) {
            for (ToolUseBlock call : external.getToolCalls()) {
                if (TOOL_WAIT_FOR.equals(call.getName())) {
                    return "wait";
                }
            }
        }
        return "question";
    }

    /** 等待卡片需要作业信息；作业在工具挂起前已落库，按 toolCallId 反查。 */
    private void enrichWaitPayload(Map<String, Object> payload, List<ToolUseBlock> calls) {
        if (calls == null) {
            return;
        }
        for (ToolUseBlock call : calls) {
            if (!TOOL_WAIT_FOR.equals(call.getName())) {
                continue;
            }
            AgentXJobEntity job = jobRepository.findFirstByToolCallIdOrderByCreateTimeDesc(call.getId())
                    .orElse(null);
            if (job == null) {
                return;
            }
            payload.put("jobId", job.getJobId());
            payload.put("reason", job.getReason());
            payload.put("probeTool", job.getProbeTool());
            payload.put("intervalSeconds", job.getIntervalSeconds());
            payload.put("attempts", job.getAttempts());
            payload.put("deadlineAt", job.getDeadlineAt());
            payload.put("nextCheckAt", job.getNextCheckAt());
            return;
        }
    }

    /** 计划确认面板展示并下载当前计划文件；查询失败不影响挂起。 */
    private void attachPlanFile(Map<String, Object> payload, String sessionId) {
        try {
            artifactService.latestPlan(sessionId).ifPresent(entity -> {
                payload.put("planFileId", entity.getId());
                payload.put("planFileName", entity.getName());
            });
        } catch (Exception e) {
            log.warn("AgentX 计划文件查询失败: sessionId={}, reason={}", sessionId, e.getMessage());
        }
    }

    /** 计划内容同步为产出文件（计划-vN.md）；落盘失败只记日志，不打断计划流程。 */
    private void persistPlanArtifact(AgentXRunContext context, String content) {
        if (content == null || content.isBlank()) {
            return;
        }
        try {
            String ownerId = sessionService.require(context.getSessionId()).getOwnerId();
            artifactService.writePlanVersion(context.getSessionId(), context.getTurnId(), ownerId, content);
        } catch (Exception e) {
            log.warn("AgentX 计划文件落盘失败: sessionId={}, reason={}",
                    context.getSessionId(), e.getMessage(), e);
        }
    }

    /** 计划退出与普通工具审批共用 HITL 通道，只在负载里用 kind 区分。 */
    private String confirmKind(RequireUserConfirmEvent confirm) {
        if (confirm.getToolCalls() != null) {
            for (ToolUseBlock call : confirm.getToolCalls()) {
                if (TOOL_PLAN_EXIT.equals(call.getName())) {
                    return ToolNames.PLAN_EXIT;
                }
            }
        }
        return "approval";
    }

    /**
     * 计划/待办工具的执行结果同步到会话与事件流。
     * <p>
     * 工具入参以流式增量到达，这里按需解析；失败或非父代理的调用一律跳过，
     * 避免子代理的待办覆盖主会话。
     */
    private void handleControlToolResult(AgentXRunContext context, AgentEvent event, ToolResultEndEvent end,
                                        Object input) {
        String name = end.getToolCallName();
        if (!isParent(event) || name == null || end.getState() != ToolResultState.SUCCESS) {
            return;
        }
        switch (name) {
            case TOOL_PLAN_ENTER -> {
                sessionService.updatePlanMode(context.getSessionId(), true);
                publisher.emit(context.getSessionId(), context.getTurnId(), AgentXEventType.PLAN_UPDATED,
                        mapOf("planMode", true));
            }
            case TOOL_PLAN_EXIT -> {
                sessionService.updatePlanMode(context.getSessionId(), false);
                publisher.emit(context.getSessionId(), context.getTurnId(), AgentXEventType.PLAN_UPDATED,
                        mapOf("planMode", false));
            }
            case TOOL_PLAN_WRITE -> {
                JsonNode root = readTree(input);
                if (root == null) {
                    return;
                }
                String content = root.path("content").asText("");
                Map<String, Object> payload = new LinkedHashMap<>();
                payload.put("planMode", true);
                payload.put("content", content);
                publisher.emit(context.getSessionId(), context.getTurnId(), AgentXEventType.PLAN_UPDATED,
                        payload);
                persistPlanArtifact(context, content);
            }
            case TOOL_TODO_WRITE -> {
                JsonNode root = readTree(input);
                if (root == null) {
                    return;
                }
                JsonNode todos = root.path("todos");
                if (!todos.isArray()) {
                    return;
                }
                sessionService.updateTodos(context.getSessionId(), todos.toString());
                publisher.emit(context.getSessionId(), context.getTurnId(), AgentXEventType.TODO_UPDATED,
                        mapOf("todos", objectMapper.convertValue(todos, Object.class)));
            }
            default -> {
                // 其他工具不需要同步会话状态
            }
        }
    }

    /**
     * 计划/待办入参在流式增量里到达，结束事件里已解析为对象；字符串形态仍兼容。
     */
    private JsonNode readTree(Object input) {
        try {
            if (input == null) {
                return null;
            }
            if (input instanceof JsonNode node) {
                return node;
            }
            if (input instanceof String text) {
                return objectMapper.readTree(text);
            }
            return objectMapper.valueToTree(input);
        } catch (Exception e) {
            log.debug("AgentX 工具入参解析失败（跳过状态同步）: {}", e.getMessage());
            return null;
        }
    }

    // ---- 增量事件与上下文计量 ----

    private void emitDelta(AgentXRunContext context, AgentEvent event, String type, String delta,
                           Map<String, Object> extra) {
        Map<String, Object> payload = new LinkedHashMap<>(extra);
        payload.put("delta", delta);
        putSource(payload, event);
        publisher.emit(context.getSessionId(), context.getTurnId(), type, payload);
    }

    /** 时间/字节阈值触发；force=true 用于文本块结束，保证块末正文与缓冲一致。 */
    private void checkpointIfNeeded(AgentXRunContext context, boolean force) {
        AgentXTurnBuffer buffer = context.getBuffer();
        if (!buffer.hasUncheckpointedText()) {
            return;
        }
        if (!force && !buffer.shouldCheckpoint()) {
            return;
        }
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("text", buffer.text());
        payload.put("thinking", buffer.thinking());
        publisher.emit(context.getSessionId(), context.getTurnId(),
                AgentXEventType.TEXT_CHECKPOINT, payload);
        buffer.markCheckpointed();
    }

    private Map<String, Object> toolPayload(AgentEvent event, String toolCallId, String toolName, String delta) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("toolCallId", toolCallId);
        payload.put("name", toolName);
        if (delta != null) {
            payload.put("delta", delta);
        }
        putSource(payload, event);
        return payload;
    }

    private void putSource(Map<String, Object> payload, AgentEvent event) {
        if (event.getSource() != null) {
            payload.put("source", event.getSource());
        }
    }

    /** 分项本地估算按真实 prompt_tokens 校准后随用量事件发布，刷新后可直接恢复明细。 */
    private void appendBreakdown(Map<String, Object> payload, AgentXRunContext context, int actualInput) {
        AgentXContextBreakdown.Estimate estimate = context.getRequestBreakdown();
        if (estimate == null || estimate.total() <= 0) {
            return;
        }
        payload.put("breakdown", estimate.toBreakdown(actualInput));
        payload.put("skillCount", estimate.skillCount());
    }

    /** 真实 prompt_tokens 与本地估算的比值滚动校准，比例压缩按校准后的估算判定触发。 */
    private void calibrate(AgentXRunContext context, int actualInput) {
        if (actualInput <= 500) {
            return;
        }
        AgentXContextBreakdown.Estimate estimate = context.getRequestBreakdown();
        if (estimate == null || estimate.total() <= 0) {
            return;
        }
        try {
            sessionService.calibrateContext(context.getSessionId(), actualInput, estimate.total());
        } catch (Exception e) {
            log.debug("AgentX 上下文校准失败: sessionId={}, reason={}", context.getSessionId(), e.getMessage());
        }
    }

    /** 网关未返回 usage 时仍推送分项与估算总量，前端按本地估算口径展示。 */
    private void emitEstimatedUsage(AgentXRunContext context) {
        AgentXContextBreakdown.Estimate estimate = context.getRequestBreakdown();
        if (estimate == null || estimate.total() <= 0) {
            return;
        }
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("estimated", true);
        payload.put("inputTokens", estimate.total());
        payload.put("outputTokens", 0);
        payload.put("totalTokens", estimate.total());
        appendBreakdown(payload, context, estimate.total());
        publisher.emit(context.getSessionId(), context.getTurnId(),
                AgentXEventType.CONTEXT_USAGE, payload);
    }

    private boolean isParent(AgentEvent event) {
        return event.getSource() == null;
    }

    // ---- 知识引用 ----

    /**
     * 从 search_knowledge 的结果中提取文档级引用。新契约使用 documents（同一文档已归并片段），
     * 旧结果只有 results 时在此按 documentId 归并，保证历史会话与降级路径同样去重。
     * 解析失败只影响引用展示，不影响工具结果本身；父代理与子代理的结果都收集。
     */
    private void collectKnowledgeCitations(AgentXRunContext context, String toolName, String result) {
        if (!TOOL_SEARCH_KNOWLEDGE.equals(toolName) || result == null || result.isBlank()) {
            return;
        }
        try {
            JsonNode root = objectMapper.readTree(result);
            if (!root.path("matched").asBoolean(false)) {
                return;
            }
            List<Map<String, Object>> documents = new ArrayList<>();
            JsonNode nodes = root.path("documents");
            if (nodes.isArray()) {
                for (JsonNode node : nodes) {
                    Map<String, Object> document = newDocument(node, node.path("citationIndex").asInt(0));
                    JsonNode snippets = node.path("snippets");
                    if (snippets.isArray()) {
                        for (JsonNode snippet : snippets) {
                            addSnippet(document, snippet);
                        }
                    }
                    documents.add(document);
                }
            } else {
                for (JsonNode node : root.path("results")) {
                    Map<String, Object> document = findDocument(documents, node.path("documentId").asLong(0L));
                    if (document == null) {
                        document = newDocument(node, 0);
                        documents.add(document);
                    }
                    addSnippet(document, node);
                }
            }
            context.addCitations(documents);
        } catch (Exception e) {
            log.debug("知识库引用解析失败: sessionId={}, tool={}, reason={}",
                    context.getSessionId(), toolName, e.getMessage());
        }
    }

    private Map<String, Object> newDocument(JsonNode node, int citationIndex) {
        Map<String, Object> document = new LinkedHashMap<>();
        document.put("citationIndex", citationIndex);
        document.put("knowledgeBaseId", node.path("knowledgeBaseId").asLong(0L));
        document.put("knowledgeBaseName", node.path("knowledgeBaseName").asText(""));
        document.put("documentId", node.path("documentId").asLong(0L));
        document.put("documentName", node.path("documentName").asText(""));
        document.put("fileType", node.path("fileType").asText(""));
        document.put("fileSize", node.path("fileSize").asLong(0L));
        document.put("uploadedAt", node.path("uploadedAt").asText(""));
        document.put("updatedAt", node.path("updatedAt").asText(""));
        document.put("ageDays", node.path("ageDays").asLong(-1L));
        document.put("score", node.path("score").asDouble(0D));
        document.put("snippets", new ArrayList<Map<String, Object>>());
        return document;
    }

    @SuppressWarnings("unchecked")
    private void addSnippet(Map<String, Object> document, JsonNode node) {
        long chunkId = node.path("chunkId").asLong(0L);
        String content = node.path("content").asText("");
        if (chunkId <= 0 || content.isBlank()) {
            return;
        }
        List<Map<String, Object>> snippets = (List<Map<String, Object>>) document.get("snippets");
        for (Map<String, Object> snippet : snippets) {
            if (((Number) snippet.get("chunkId")).longValue() == chunkId) {
                return;
            }
        }
        double score = node.path("score").asDouble(0D);
        Map<String, Object> snippet = new LinkedHashMap<>();
        snippet.put("chunkId", chunkId);
        snippet.put("content", content);
        snippet.put("score", score);
        snippets.add(snippet);
        if (score > ((Number) document.get("score")).doubleValue()) {
            document.put("score", score);
        }
    }

    private Map<String, Object> findDocument(List<Map<String, Object>> documents, long documentId) {
        if (documentId <= 0) {
            return null;
        }
        for (Map<String, Object> document : documents) {
            if (((Number) document.get("documentId")).longValue() == documentId) {
                return document;
            }
        }
        return null;
    }

    private String truncate(String text) {
        if (text == null) {
            return "";
        }
        int limit = properties.getToolResultPersistLimit();
        if (limit <= 0 || text.length() <= limit) {
            return text;
        }
        return text.substring(0, limit) + "\n…（已截断，共 " + text.length() + " 字符）";
    }

    /** 流式累积的工具入参 JSON；解析失败时保留原文，前端仍可展示。 */
    private Object toolInput(String json) {
        if (json == null || json.isBlank()) {
            return null;
        }
        try {
            return objectMapper.readValue(json, Object.class);
        } catch (Exception e) {
            return json;
        }
    }

    // ---- 子代理：缓冲隔离、结果修正、完成事件 ----

    /** 工具入参缓冲：父代理在轮次缓冲区，子代理在运行上下文里按 source 隔离。 */
    private String toolArgs(AgentXRunContext context, AgentEvent event, String toolCallId) {
        return isParent(event)
                ? context.getBuffer().toolArgs(toolCallId)
                : context.subagentToolArgs(event.getSource(), toolCallId);
    }

    private String toolResult(AgentXRunContext context, AgentEvent event, String toolCallId) {
        return isParent(event)
                ? context.getBuffer().toolResult(toolCallId)
                : context.subagentToolResult(event.getSource(), toolCallId);
    }

    /**
     * 子代理的工具块不进入父消息，插件/规则流产出若只留在会话附件表，前端「资料-产出」看不到。
     * 这里把子代理结果里的 fileAttachments / generatedFiles 复制为 AgentX 产出，复用产出事件展示与下载。
     * 整个导入失败只记日志，不影响回合结果。
     */
    private void importSubagentAttachments(AgentXRunContext context, AgentEvent event, ToolResultEndEvent end) {
        if (isParent(event) || end.getState() != ToolResultState.SUCCESS) {
            return;
        }
        String json = toolResult(context, event, end.getToolCallId());
        if (json == null || json.isBlank()) {
            return;
        }
        JsonNode root;
        try {
            root = objectMapper.readTree(json);
        } catch (Exception e) {
            return;
        }
        if (root == null || !root.isObject()) {
            return;
        }
        importAttachmentArray(context, root.path("fileAttachments"));
        importAttachmentArray(context, root.path("generatedFiles"));
    }

    private void importAttachmentArray(AgentXRunContext context, JsonNode items) {
        if (items == null || !items.isArray()) {
            return;
        }
        for (JsonNode item : items) {
            long fileId = item.path("fileId").asLong(0L);
            if (fileId <= 0 || !context.markAttachmentImported(fileId)) {
                continue;
            }
            try {
                String ownerId = sessionService.require(context.getSessionId()).getOwnerId();
                byte[] bytes = chatFileAttachmentService.readForSession(fileId, context.getSessionId());
                String name = item.path("fileName").asText("attachment-" + fileId);
                String mime = item.path("mimeType").asText(null);
                artifactService.saveDownloaded(context.getSessionId(), context.getTurnId(),
                        ownerId, name, mime, bytes);
                log.info("子代理产出已登记到产出区: sessionId={}, fileId={}, name={}",
                        context.getSessionId(), fileId, name);
            } catch (Exception e) {
                log.warn("子代理产出登记失败: sessionId={}, fileId={}, reason={}",
                        context.getSessionId(), fileId, e.getMessage());
            }
        }
    }

    private void clearToolBuffers(AgentXRunContext context, AgentEvent event, String toolCallId) {
        if (isParent(event)) {
            context.getBuffer().clearToolArgs(toolCallId);
        } else {
            context.clearSubagentToolBuffers(event.getSource(), toolCallId);
        }
    }

    /**
     * 父代理看到的 agent_spawn 结果是它实际使用的答复，用它二次修正卡片：
     * 超时/错误/取消以父结果为准；成功时摘要取 reply 正文。
     * accepted 等无最终答复的结果不做修正。
     */
    private void correctFromSpawnResult(AgentXRunContext context, Object input, String result) {
        if (result == null || result.isBlank()) {
            return;
        }
        String agentId = spawnAgentId(input);
        if (agentId == null || agentId.isBlank()) {
            return;
        }
        String status = spawnStatus(result);
        if (status == null) {
            return;
        }
        Map<String, Object> card;
        switch (status) {
            case "ok" -> card = context.correctFinished(agentId, "done",
                    truncateSummary(spawnReply(result)));
            case "timeout" -> card = context.correctFinished(agentId, "timeout",
                    "子代理执行超时，已被中断");
            case "error" -> card = context.correctFinished(agentId, "error",
                    truncateSummary(spawnError(result)));
            case "cancelled" -> card = context.correctFinished(agentId, "cancelled", null);
            default -> {
                // accepted / exposed / reused 等无最终答复，不做修正
                return;
            }
        }
        if (card != null) {
            emitSubagentFinished(context, card);
            log.info("AgentX 子代理结果修正: sessionId={}, agentId={}, status={}",
                    context.getSessionId(), agentId, status);
        }
    }

    private String spawnAgentId(Object input) {
        if (input instanceof Map<?, ?> map) {
            Object value = map.get("agent_id");
            return value == null ? null : String.valueOf(value);
        }
        JsonNode node = readTree(input);
        return node == null ? null : node.path("agent_id").asText(null);
    }

    private String spawnStatus(String result) {
        Matcher matcher = SPAWN_STATUS.matcher(result);
        return matcher.find() ? matcher.group(1).trim() : null;
    }

    private String spawnReply(String result) {
        int idx = result.indexOf("\nreply:\n");
        if (idx < 0) {
            return "";
        }
        return result.substring(idx + "\nreply:\n".length()).trim();
    }

    private String spawnError(String result) {
        int idx = result.indexOf("\nerror:");
        if (idx < 0) {
            return truncateSummary(result);
        }
        return result.substring(idx + "\nerror:".length()).trim();
    }

    /** 展示名从定义表取；查不到回退标识。 */
    private String subagentDisplayName(String agentId) {
        if (agentId == null || agentId.isBlank()) {
            return agentId;
        }
        try {
            return subagentRepository.findByAgentKey(agentId)
                    .map(SubagentDefinitionEntity::getName)
                    .orElse(agentId);
        } catch (Exception e) {
            log.debug("AgentX 子代理名称查询失败: agentKey={}, reason={}", agentId, e.getMessage());
            return agentId;
        }
    }

    /** 卡片摘要限长：避免 SSE 负载与 blocks_json 随子代理长文膨胀。 */
    private String truncateSummary(String text) {
        if (text == null) {
            return "";
        }
        String trimmed = text.trim();
        int limit = properties.getSubagent().getMaxSummaryChars();
        if (limit <= 0 || trimmed.length() <= limit) {
            return trimmed;
        }
        return trimmed.substring(0, limit) + "\n…（摘要已截断）";
    }

    /**
     * 发布子代理完成事件；payload 与落库卡片同口径，前端按 runId 以最后一条为准。
     * 回合收尾兜底时也复用本方法，因此对外可见。
     */
    public void emitSubagentFinished(AgentXRunContext context, Map<String, Object> card) {
        emitSubagentFinishedRecord(context, card);
    }

    private AgentXEventRecord emitSubagentFinishedRecord(AgentXRunContext context, Map<String, Object> card) {
        if (card == null) {
            return null;
        }
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("runId", card.get("runId"));
        payload.put("subagentId", card.get("agentId"));
        payload.put("agentId", card.get("agentId"));
        putIfPresent(payload, "agentName", card.get("agentName"));
        putIfPresent(payload, "childSessionId", card.get("childSessionId"));
        putIfPresent(payload, "source", card.get("source"));
        payload.put("status", card.get("status"));
        putIfPresent(payload, "summary", card.get("summary"));
        payload.put("tokensIn", card.getOrDefault("tokensIn", 0L));
        payload.put("tokensOut", card.getOrDefault("tokensOut", 0L));
        payload.put("toolCalls", card.getOrDefault("toolCalls", 0));
        putIfPresent(payload, "startTime", card.get("startTime"));
        putIfPresent(payload, "endTime", card.get("endTime"));
        putIfPresent(payload, "durationMs", card.get("durationMs"));
        return publisher.emit(context.getSessionId(), context.getTurnId(),
                AgentXEventType.SUBAGENT_FINISHED, payload);
    }

    // ---- 通用工具方法 ----

    private void putIfPresent(Map<String, Object> payload, String key, Object value) {
        if (value != null) {
            payload.put(key, value);
        }
    }

    private Map<String, Object> mapOf(String key, Object value) {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put(key, value);
        return map;
    }
}
