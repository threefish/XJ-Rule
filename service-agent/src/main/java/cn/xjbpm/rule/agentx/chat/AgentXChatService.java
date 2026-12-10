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
package cn.xjbpm.rule.agentx.chat;

import cn.xjbpm.rule.agentx.AgentXException;
import cn.xjbpm.rule.agentx.analytics.AgentXDispatchRecorder;
import cn.xjbpm.rule.agentx.compaction.AgentXCompactionService;
import cn.xjbpm.rule.agentx.config.AgentXBeans;
import cn.xjbpm.rule.agentx.config.AgentXProperties;
import cn.xjbpm.rule.agentx.kernel.AgentXSelection;
import cn.xjbpm.rule.agentx.kernel.AgentXToolContext;
import cn.xjbpm.rule.agentx.kernel.HarnessAgentFactory;
import cn.xjbpm.rule.agentx.permission.AgentXPermissionPolicy;
import cn.xjbpm.rule.agentx.schedule.AgentXScheduleService;
import cn.xjbpm.rule.agentx.session.AgentXMessageService;
import cn.xjbpm.rule.agentx.session.AgentXSessionService;
import cn.xjbpm.rule.agentx.session.AgentXSnapshotService;
import cn.xjbpm.rule.agentx.session.AgentXTurnService;
import cn.xjbpm.rule.agentx.stream.AgentXEventBridge;
import cn.xjbpm.rule.agentx.stream.AgentXEventPublisher;
import cn.xjbpm.rule.agentx.stream.AgentXEventRecord;
import cn.xjbpm.rule.agentx.stream.AgentXEventStore;
import cn.xjbpm.rule.agentx.stream.AgentXEventType;
import cn.xjbpm.rule.agentx.stream.AgentXOutboundHook;
import cn.xjbpm.rule.agentx.stream.AgentXRunContext;
import cn.xjbpm.rule.agentx.stream.AgentXRunRegistry;
import cn.xjbpm.rule.agentx.stream.AgentXStreamRegistry;
import cn.xjbpm.rule.agentx.stream.AgentXTurnBuffer;
import cn.xjbpm.rule.agentx.tools.hitl.AgentXAskUserQuestionTool;
import cn.xjbpm.rule.repository.entity.AgentXJobEntity;
import cn.xjbpm.rule.repository.entity.AgentXMessageEntity;
import cn.xjbpm.rule.repository.entity.AgentXSessionEntity;
import cn.xjbpm.rule.repository.entity.AgentXTurnEntity;
import cn.xjbpm.rule.service.config.SysConfigChangedEvent;
import cn.xjbpm.rule.service.llm.LlmBillingContext;
import cn.xjbpm.rule.service.llm.LlmBillingSubject;
import cn.xjbpm.rule.service.llm.LlmQuotaService;
import cn.xjbpm.rule.service.llm.LlmUsageSource;
import cn.xjbpm.rule.vo.AgentXChatVO;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.agentscope.core.agent.RuntimeContext;
import io.agentscope.core.event.ConfirmResult;
import io.agentscope.core.message.ContentBlock;
import io.agentscope.core.message.Msg;
import io.agentscope.core.message.MsgRole;
import io.agentscope.core.message.TextBlock;
import io.agentscope.core.message.ToolResultBlock;
import io.agentscope.core.message.ToolUseBlock;
import io.agentscope.core.state.AgentState;
import io.agentscope.core.state.AgentStateStore;
import io.agentscope.core.state.VersionedState;
import io.agentscope.extensions.jdbc.JdbcDistributedStore;
import io.agentscope.harness.agent.HarnessAgent;
import io.agentscope.harness.agent.tool.AgentSpawnTool;
import jakarta.annotation.PreDestroy;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.annotation.Lazy;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Service;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.atomic.AtomicLong;
import java.util.stream.Collectors;

/**
 * 会话发送、运行编排、快照与订阅。
 * <p>
 * 发送接口只负责建立轮次并提交后台运行，事件通过独立的 SSE 接口订阅：请求与连接解耦，
 * 断线、刷新、切换会话都不影响正在进行的回合。收尾逻辑严格按「先落库后广播」，
 * 保证前端重放时看到的状态与数据库一致。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
@Slf4j
@Service
public class AgentXChatService {

    private final AgentXProperties properties;
    private final AgentXSessionService sessionService;
    private final AgentXTurnService turnService;
    private final AgentXMessageService messageService;
    private final AgentXSnapshotService snapshotService;
    private final AgentXStreamRegistry streamRegistry;
    private final AgentXEventPublisher eventPublisher;
    private final AgentXRunRegistry runRegistry;
    private final HarnessAgentFactory agentFactory;
    private final AgentXEventBridge eventBridge;
    private final AgentXEventStore eventStore;
    private final ObjectMapper objectMapper;
    private final AgentXScheduleService scheduleService;
    private final ObjectProvider<AgentXOutboundHook> outboundHookProvider;
    private final AgentXBeans beans;
    private final AgentXCompactionService compactionService;
    private final LlmQuotaService quotaService;
    private final AgentXDispatchRecorder dispatchRecorder;
    private final ThreadPoolExecutor runExecutor;

    public AgentXChatService(AgentXProperties properties,
                             AgentXSessionService sessionService,
                             AgentXTurnService turnService,
                             AgentXMessageService messageService,
                             AgentXSnapshotService snapshotService,
                             AgentXStreamRegistry streamRegistry,
                             AgentXEventPublisher eventPublisher,
                             AgentXRunRegistry runRegistry,
                             HarnessAgentFactory agentFactory,
                             AgentXEventBridge eventBridge,
                             AgentXEventStore eventStore,
                             ObjectMapper objectMapper,
                             @Lazy AgentXScheduleService scheduleService,
                             ObjectProvider<AgentXOutboundHook> outboundHookProvider,
                             AgentXBeans beans,
                             AgentXCompactionService compactionService,
                             LlmQuotaService quotaService,
                             AgentXDispatchRecorder dispatchRecorder) {
        this.properties = properties;
        this.sessionService = sessionService;
        this.turnService = turnService;
        this.messageService = messageService;
        this.snapshotService = snapshotService;
        this.streamRegistry = streamRegistry;
        this.eventPublisher = eventPublisher;
        this.runRegistry = runRegistry;
        this.agentFactory = agentFactory;
        this.eventBridge = eventBridge;
        this.eventStore = eventStore;
        this.objectMapper = objectMapper;
        this.scheduleService = scheduleService;
        this.outboundHookProvider = outboundHookProvider;
        this.beans = beans;
        this.compactionService = compactionService;
        this.quotaService = quotaService;
        this.dispatchRecorder = dispatchRecorder;
        this.runExecutor = (ThreadPoolExecutor) Executors.newFixedThreadPool(
                Math.max(1, properties.getMaxConcurrentRuns()),
                runnable -> {
                    Thread thread = new Thread(runnable, "agentx-run");
                    thread.setDaemon(true);
                    return thread;
                });
    }

    /** 并发上限变更：同步调整线程池，已在运行的轮次不受影响。 */
    @EventListener
    public void onConfigChanged(SysConfigChangedEvent event) {
        if (!event.keys().contains("rule.agentx.max-concurrent-runs")) {
            return;
        }
        int target = Math.max(1, properties.getMaxConcurrentRuns());
        if (target >= runExecutor.getMaximumPoolSize()) {
            runExecutor.setMaximumPoolSize(target);
            runExecutor.setCorePoolSize(target);
        } else {
            runExecutor.setCorePoolSize(target);
            runExecutor.setMaximumPoolSize(target);
        }
        log.info("AgentX 运行线程池调整: maxConcurrentRuns={}", target);
    }

    // ---- 发送与运行 ----

    /** 发送消息：建立轮次并异步运行，立即返回 turnId。 */
    public AgentXChatVO.SendResult send(String ownerId, String sessionId, String model, Long providerId,
                                        String message) {
        return send(ownerId, sessionId, model, providerId, message, AgentXSelection.empty());
    }

    /** 发送消息：建立轮次并异步运行，立即返回 turnId。 */
    public AgentXChatVO.SendResult send(String ownerId, String sessionId, String model, Long providerId,
                                        String message, AgentXSelection selection) {
        return send(ownerId, sessionId, model, providerId, message, selection, null);
    }

    /**
     * 发送消息：建立轮次并异步运行，立即返回 turnId。
     * <p>
     * {@code planMode} 非空时先落库再建代理，保证本轮与开关状态一致（开关接口失败也不会错轮）。
     */
    public AgentXChatVO.SendResult send(String ownerId, String sessionId, String model, Long providerId,
                                        String message, AgentXSelection selection, Boolean planMode) {
        return send(ownerId, sessionId, model, providerId, message, selection, planMode, null);
    }

    /**
     * @param policyOverride 非空时取代会话列权限（外部路由的审批口径），并写入轮次快照
     */
    public AgentXChatVO.SendResult send(String ownerId, String sessionId, String model, Long providerId,
                                        String message, AgentXSelection selection, Boolean planMode,
                                        AgentXPermissionPolicy policyOverride) {
        requireEnabled();
        if (message == null || message.isBlank()) {
            throw new AgentXException(AgentXException.CODE_INVALID_STATE, "消息不能为空");
        }
        AgentXSelection effectiveSelection = selection == null ? AgentXSelection.empty() : selection;
        AgentXSessionEntity session = resolveSession(ownerId, sessionId, model, providerId, message);
        String resolvedSessionId = session.getSessionId();
        if (planMode != null && planMode != Boolean.TRUE.equals(session.getPlanMode())) {
            session = sessionService.updatePlanMode(resolvedSessionId, planMode);
        }
        AgentXSessionEntity runSession = session;
        if (session.getModel() == null || session.getModel().isBlank()) {
            throw new AgentXException(AgentXException.CODE_MODEL_UNAVAILABLE, "请先选择模型");
        }
        turnService.currentSuspended(resolvedSessionId).ifPresent(turn -> {
            throw new AgentXException(AgentXException.CODE_BUSY,
                    "当前回合正在等待确认，请先允许或拒绝后再发送");
        });

        String turnId = UUID.randomUUID().toString();
        LlmBillingSubject billing = billingSubject(resolvedSessionId, session.getOwnerId());
        boolean chatSlot = acquireChatSlot(billing);
        AgentXRunRegistry.RunLease lease;
        try {
            lease = runRegistry.acquire(resolvedSessionId, ownerId, turnId);
        } catch (RuntimeException e) {
            releaseChatSlot(billing, chatSlot);
            throw e;
        }
        boolean turnStarted = false;
        try {
            AgentXToolContext toolContext = captureToolContext(resolvedSessionId, turnId,
                    effectiveSelection, billing);
            AgentXPermissionPolicy permission = policyOverride != null ? policyOverride
                    : AgentXPermissionPolicy.resolve(null,
                    runSession.getPermissionMode(), runSession.getPermissionToolsJson());
            AgentXTurnEntity turn = turnService.start(turnId, resolvedSessionId,
                    session.getModel(), session.getProviderId(), selectionJson(effectiveSelection),
                    permission.toJson());
            turnStarted = true;
            AgentXMessageEntity userMessage = messageService.append(resolvedSessionId, turnId,
                    "user", message, null);
            sessionService.updateStatus(resolvedSessionId, AgentXSessionEntity.STATUS_RUNNING);
            sessionService.touch(resolvedSessionId);

            Map<String, Object> started = new LinkedHashMap<>();
            started.put("turnId", turnId);
            started.put("model", session.getModel());
            started.put("planMode", Boolean.TRUE.equals(runSession.getPlanMode()));
            eventPublisher.emit(resolvedSessionId, turnId, AgentXEventType.RUN_STARTED, started);

            Long userMessageId = userMessage == null ? null : userMessage.getId();
            runExecutor.submit(() -> runTurn(runSession, turn, lease, toolContext, message,
                    userMessageId, billing, chatSlot));

            AgentXChatVO.SendResult result = new AgentXChatVO.SendResult();
            result.setSessionId(resolvedSessionId);
            result.setTurnId(turnId);
            result.setModel(session.getModel());
            return result;
        } catch (RuntimeException e) {
            if (turnStarted) {
                markStartFailure(resolvedSessionId, turnId, e);
            }
            lease.release();
            releaseChatSlot(billing, chatSlot);
            throw e;
        }
    }

    /** 发送阶段失败（非模型运行失败）：把已建立的轮次收尾为 ERROR，避免遗留 RUNNING。 */
    private void markStartFailure(String sessionId, String turnId, Exception e) {
        try {
            turnService.finish(turnId, AgentXTurnEntity.STATUS_ERROR, "START_FAILED", rootMessage(e));
            sessionService.updateStatus(sessionId, AgentXSessionEntity.STATUS_IDLE);
        } catch (Exception ignored) {
            // 收尾失败不覆盖原始异常
        }
    }

    // ---- 事件流与快照 ----

    /** 订阅会话事件流；after 之后的语义事件会先重放。 */
    public SseEmitter stream(String ownerId, String sessionId, Long after) {
        requireEnabled();
        sessionService.getOwned(sessionId, ownerId, false);
        return streamRegistry.subscribe(sessionId, after);
    }

    /** 断线/刷新快照：会话 + 轮次 + 消息 + 最近事件 + 游标 + 运行中正文。 */
    public AgentXChatVO.Snapshot snapshot(String ownerId, String sessionId) {
        requireEnabled();
        sessionService.getOwned(sessionId, ownerId, false);
        return snapshotService.snapshot(sessionId);
    }

    // ---- 停止 / 压缩 / 插话 ----

    /** 显式停止：请求中断当前回合；等待中的回合改为取消等待并恢复原轮次收尾。 */
    public AgentXChatVO.StopResult stop(String ownerId, String sessionId) {
        requireEnabled();
        sessionService.getOwned(sessionId, ownerId, false);
        return stopResolved(sessionId);
    }

    /** 通道侧停止：归属由通道会话绑定保证，按会话直接取消。 */
    public void stopBySession(String sessionId) {
        requireEnabled();
        stopResolved(sessionId);
    }

    /** 会话是否还有运行中或挂起中的回合，供通道侧判断「停止」是否有效。 */
    public boolean isBusy(String sessionId) {
        return runRegistry.isRunning(sessionId) || turnService.currentSuspended(sessionId).isPresent();
    }

    private AgentXChatVO.StopResult stopResolved(String sessionId) {
        AgentXRunRegistry.RunLease lease = runRegistry.find(sessionId);
        if (lease == null) {
            AgentXTurnEntity suspended = turnService.currentSuspended(sessionId).orElse(null);
            if (suspended != null
                    && scheduleService.cancelActiveWait(sessionId, suspended.getTurnId(), "用户停止等待")) {
                AgentXChatVO.StopResult result = new AgentXChatVO.StopResult();
                result.setSessionId(sessionId);
                result.setTurnId(suspended.getTurnId());
                result.setCancelling(true);
                result.setWaitCancelled(true);
                return result;
            }
            if (suspended != null) {
                throw new AgentXException(AgentXException.CODE_INVALID_STATE,
                        "当前回合等待确认，请先允许或拒绝");
            }
            throw new AgentXException(AgentXException.CODE_INVALID_STATE, "当前没有正在运行的回合");
        }
        lease.cancel();
        AgentXChatVO.StopResult result = new AgentXChatVO.StopResult();
        result.setSessionId(sessionId);
        result.setTurnId(lease.getTurnId());
        result.setCancelling(true);
        return result;
    }

    /**
     * 空闲手动压缩：读取持久化 AgentState，总结早期历史并写回，UI 摘要行随后落库。
     * <p>
     * 只在回合完全空闲时允许；先在存储层用 CAS 写回模型上下文，写回成功后才写摘要投影，
     * 保证分割线与真实上下文一致。挂起轮次必须先处理完，避免恢复输入与压缩交错。
     */
    public AgentXChatVO.CompressResult compress(String ownerId, String sessionId) {
        requireEnabled();
        if (!compactionService.enabled()) {
            throw new AgentXException(AgentXException.CODE_INVALID_STATE, "上下文压缩未启用");
        }
        AgentXSessionEntity session = sessionService.getOwned(sessionId, ownerId, false);
        if (runRegistry.find(sessionId) != null) {
            throw new AgentXException(AgentXException.CODE_BUSY, "当前回合正在运行，请结束后再压缩");
        }
        if (turnService.currentSuspended(sessionId).isPresent()) {
            throw new AgentXException(AgentXException.CODE_INVALID_STATE, "当前回合等待确认，请先处理后压缩");
        }
        Optional<JdbcDistributedStore> distributed = beans.distributedStore();
        if (distributed.isEmpty()) {
            throw new AgentXException(AgentXException.CODE_INVALID_STATE,
                    "当前部署未启用分布式状态库，暂不支持手动压缩");
        }
        AgentStateStore stateStore = distributed.get().agentStateStore();
        VersionedState<AgentState> versioned =
                stateStore.getVersioned(ownerId, sessionId, "agent_state", AgentState.class);
        if (!versioned.isPresent() || versioned.value().getContext().isEmpty()) {
            throw new AgentXException(AgentXException.CODE_INVALID_STATE, "当前会话还没有可压缩的上下文");
        }
        AgentState state = versioned.value();
        int size = state.getContext().size();
        if (size <= compactionService.manualKeepMessages()) {
            throw new AgentXException(AgentXException.CODE_INVALID_STATE,
                    "上下文不足，至少需要 " + (compactionService.manualKeepMessages() + 1) + " 条消息");
        }
        List<AgentXTurnEntity> turns = turnService.listBySession(sessionId);
        if (turns.isEmpty()) {
            throw new AgentXException(AgentXException.CODE_INVALID_STATE, "当前会话还没有可压缩的上下文");
        }
        String turnId = turns.get(turns.size() - 1).getTurnId();
        RuntimeContext runtime = RuntimeContext.builder()
                .userId(ownerId)
                .sessionId(sessionId)
                .build();
        AtomicLong written = new AtomicLong(AgentStateStore.UNVERSIONED);
        LlmBillingSubject previousBilling = LlmBillingContext.current();
        LlmBillingContext.set(chatBilling(session));
        AgentXCompactionService.Outcome outcome;
        try {
            outcome = compactionService.compact(session, turnId, runtime, state.getContext(), null,
                    compactionService.manualKeepMessages(), compactionService.factor(session),
                    "manual", null,
                    compacted -> {
                        state.contextMutable().clear();
                        state.contextMutable().addAll(compacted);
                        long version = stateStore.saveIfVersion(ownerId, sessionId, "agent_state",
                                state, versioned.version());
                        if (version == AgentStateStore.UNVERSIONED) {
                            return false;
                        }
                        written.set(version);
                        return true;
                    }).block(Duration.ofMillis(properties.getSseTimeoutMs()));
        } catch (AgentXException e) {
            throw e;
        } catch (Exception e) {
            log.warn("AgentX 手动压缩失败: sessionId={}, reason={}", sessionId, rootMessage(e), e);
            throw new AgentXException(AgentXException.CODE_MODEL_UNAVAILABLE,
                    "压缩失败：" + rootMessage(e));
        } finally {
            LlmBillingContext.set(previousBilling);
        }
        if (outcome == null || !outcome.present()) {
            if (written.get() == AgentStateStore.UNVERSIONED) {
                throw new AgentXException(AgentXException.CODE_BUSY, "会话状态已变化，请稍后重试");
            }
            throw new AgentXException(AgentXException.CODE_INVALID_STATE, "没有可压缩的历史消息");
        }
        return compactionService.view(session, outcome);
    }

    /**
     * 执行中插话：写入消息投影并入队，在下一次模型调用时作为 USER 消息注入。
     * <p>
     * 不中断当前生成；回合已进入收尾时按「未生效」落库并返回 {@code queued=false}。
     */
    public AgentXChatVO.InterjectResult interject(String ownerId, String sessionId, String message) {
        requireEnabled();
        if (message == null || message.isBlank()) {
            throw new AgentXException(AgentXException.CODE_INVALID_STATE, "插话内容不能为空");
        }
        sessionService.getOwned(sessionId, ownerId, false);
        AgentXRunRegistry.RunLease lease = runRegistry.find(sessionId);
        if (lease == null) {
            boolean suspended = turnService.currentSuspended(sessionId).isPresent();
            throw new AgentXException(AgentXException.CODE_INVALID_STATE,
                    suspended ? "当前回合等待确认，无法插话" : "当前没有正在运行的回合");
        }
        String turnId = lease.getTurnId();
        AgentXMessageEntity entity = messageService.append(sessionId, turnId, "user", message, null,
                AgentXMessageEntity.KIND_INTERJECTION);
        AgentXRunContext runContext = lease.getRunContext();
        boolean queued = runContext != null && runContext.enqueueInterjection(entity.getId(), message);
        if (!queued) {
            messageService.markKind(List.of(entity.getId()), AgentXMessageEntity.KIND_INTERJECTION_DROPPED);
            log.info("AgentX 插话未入队（回合收尾中）: sessionId={}, turnId={}, messageId={}",
                    sessionId, turnId, entity.getId());
        }
        AgentXChatVO.InterjectResult result = new AgentXChatVO.InterjectResult();
        result.setSessionId(sessionId);
        result.setTurnId(turnId);
        result.setMessageId(entity.getId());
        result.setQueued(queued);
        return result;
    }

    /**
     * 撤回尚未注入的插话：从运行队列移除并删除消息投影行。
     * <p>
     * 已被下一次模型调用消费或回合已收尾时返回 {@code cancelled=false}，由前端保留卡片。
     */
    public AgentXChatVO.InterjectCancelResult cancelInterjection(String ownerId, String sessionId, Long messageId) {
        requireEnabled();
        if (messageId == null) {
            throw new AgentXException(AgentXException.CODE_INVALID_STATE, "缺少插话消息标识");
        }
        sessionService.getOwned(sessionId, ownerId, false);
        AgentXRunRegistry.RunLease lease = runRegistry.find(sessionId);
        AgentXRunContext runContext = lease == null ? null : lease.getRunContext();
        boolean cancelled = runContext != null && runContext.removeInterjection(messageId);
        if (cancelled) {
            messageService.deleteInterjection(sessionId, messageId);
            log.info("AgentX 插话已撤回: sessionId={}, turnId={}, messageId={}",
                    sessionId, lease.getTurnId(), messageId);
        }
        AgentXChatVO.InterjectCancelResult result = new AgentXChatVO.InterjectCancelResult();
        result.setSessionId(sessionId);
        result.setMessageId(messageId);
        result.setCancelled(cancelled);
        return result;
    }

    // ---- 审批、作答与恢复 ----

    /**
     * 等待作业结束时恢复原轮次：把结果作为外部工具的结果回填，再驱动框架继续执行。
     * 由扫描器/取消流程在无登录线程上调用，身份取自作业归属。
     *
     * @return false 表示轮次已不在挂起态或会话槽位被占用，调用方负责收尾
     */
    public boolean resumeWaiting(AgentXJobEntity job, String resultText, String eventType,
                                 Map<String, Object> payload) {
        requireEnabled();
        try {
            AgentXSessionEntity session = sessionService.getOwned(job.getSessionId(), job.getOwnerId(), false);
            AgentXTurnEntity turn = requireSuspendedTurn(job.getSessionId(), job.getTurnId());
            ContentBlock block = new ToolResultBlock(job.getToolCallId(), job.getToolName(),
                    TextBlock.builder().text(resultText).build());
            Msg resumeMsg = resumeToolResults(List.of(block));
            resumeTurn(session, turn, resumeMsg, eventType, payload,
                    new LlmBillingSubject(job.getOwnerId(), LlmUsageSource.AUTOMATION,
                            job.getSessionId(), null, null));
            log.info("等待作业恢复挂起轮次: jobId={}, turnId={}, event={}",
                    job.getJobId(), job.getTurnId(), eventType);
            return true;
        } catch (AgentXException e) {
            log.warn("等待作业无法恢复轮次: jobId={}, turnId={}, reason={}",
                    job.getJobId(), job.getTurnId(), e.getMessage());
            return false;
        }
    }

    /**
     * 定时任务到点：在会话上开一个新的轮次并立即异步运行。
     * <p>
     * 与用户发送共用同一会话槽位；会话被占用时抛 {@code CODE_BUSY}，由扫描器顺延。
     */
    public void startScheduledTurn(AgentXSessionEntity session, String turnId, String displayMessage,
                                   String modelInput, AgentXToolContext toolContext) {
        requireEnabled();
        String sessionId = session.getSessionId();
        if (session.getModel() == null || session.getModel().isBlank()) {
            throw new AgentXException(AgentXException.CODE_MODEL_UNAVAILABLE, "会话未配置模型");
        }
        if (turnService.currentSuspended(sessionId).isPresent() || runRegistry.find(sessionId) != null) {
            throw new AgentXException(AgentXException.CODE_BUSY, "会话正在运行，定时任务顺延");
        }

        AgentXRunRegistry.RunLease lease = runRegistry.acquire(sessionId, session.getOwnerId(), turnId);
        boolean turnStarted = false;
        LlmBillingSubject billing = new LlmBillingSubject(session.getOwnerId(),
                LlmUsageSource.AUTOMATION, sessionId, null, null);
        try {
            AgentXTurnEntity turn = turnService.start(turnId, sessionId,
                    session.getModel(), session.getProviderId(), selectionJson(toolContext.selection()),
                    AgentXPermissionPolicy.resolve(null, session.getPermissionMode(),
                            session.getPermissionToolsJson()).toJson());
            turnStarted = true;
            AgentXMessageEntity userMessage = messageService.append(sessionId, turnId, "user",
                    displayMessage, null, AgentXMessageEntity.KIND_SCHEDULE);
            sessionService.updateStatus(sessionId, AgentXSessionEntity.STATUS_RUNNING);
            sessionService.touch(sessionId);

            Map<String, Object> started = new LinkedHashMap<>();
            started.put("turnId", turnId);
            started.put("model", session.getModel());
            started.put("planMode", Boolean.TRUE.equals(session.getPlanMode()));
            started.put("scheduled", true);
            started.put("userText", displayMessage);
            eventPublisher.emit(sessionId, turnId, AgentXEventType.RUN_STARTED, started);
            attachOutbound(session, turnId);

            Long userMessageId = userMessage == null ? null : userMessage.getId();
            runExecutor.submit(() -> runTurn(session, turn, lease, toolContext, modelInput,
                    userMessageId, billing, false));
        } catch (RuntimeException e) {
            if (turnStarted) {
                markStartFailure(sessionId, turnId, e);
            }
            lease.release();
            throw e;
        }
    }

    /** 审批应答：允许或拒绝挂起中的工具调用，并在同一轮次上恢复运行。 */
    public AgentXChatVO.ResumeResult approve(String ownerId, String sessionId, String turnId,
                                             boolean confirmed, String reason) {
        requireEnabled();
        AgentXSessionEntity session = sessionService.getOwned(sessionId, ownerId, false);
        AgentXTurnEntity turn = requireSuspendedTurn(sessionId, turnId);
        AgentXEventRecord record = eventStore
                .lastEvent(sessionId, turnId, AgentXEventType.APPROVAL_REQUIRED)
                .orElseThrow(() -> new AgentXException(AgentXException.CODE_INVALID_STATE,
                        "没有待确认的操作"));
        List<ToolUseBlock> calls = pendingToolCalls(record);
        List<ConfirmResult> results = calls.stream()
                .map(call -> new ConfirmResult(confirmed, call, null, confirmed ? null : reason))
                .toList();
        Msg resumeMsg = Msg.builder()
                .role(MsgRole.USER)
                .metadata(Map.of(Msg.METADATA_CONFIRM_RESULTS, results))
                .build();

        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("replyId", payloadText(record, "replyId"));
        payload.put("kind", payloadText(record, "kind"));
        payload.put("confirmed", confirmed);
        payload.put("reason", reason);
        payload.put("toolCalls", calls.stream().map(this::toolCallView).toList());
        return resumeTurn(session, turn, resumeMsg, AgentXEventType.APPROVAL_RESULT, payload,
                chatBilling(session));
    }

    /** 用户在同一个提问面板里提交的结构化答案。 */
    public record QuestionAnswer(int questionIndex, List<String> selected, String customText) {
    }

    /** 提问应答：把用户回答作为外部工具结果回填，恢复同一轮次。 */
    public AgentXChatVO.ResumeResult answer(String ownerId, String sessionId, String turnId, String answer) {
        return answer(ownerId, sessionId, turnId, answer, null);
    }

    public AgentXChatVO.ResumeResult answer(String ownerId, String sessionId, String turnId, String answer,
                                            List<QuestionAnswer> answers) {
        requireEnabled();
        boolean plainBlank = answer == null || answer.isBlank();
        if (plainBlank && (answers == null || answers.isEmpty())) {
            throw new AgentXException(AgentXException.CODE_INVALID_STATE, "回答不能为空");
        }
        AgentXSessionEntity session = sessionService.getOwned(sessionId, ownerId, false);
        AgentXTurnEntity turn = requireSuspendedTurn(sessionId, turnId);
        AgentXEventRecord record = eventStore
                .lastEvent(sessionId, turnId, AgentXEventType.QUESTION_ASKED)
                .orElseThrow(() -> new AgentXException(AgentXException.CODE_INVALID_STATE,
                        "没有待回答的问题"));
        List<ToolUseBlock> calls = pendingToolCalls(record);
        String resultText = buildAnswerText(calls, answers, answer);
        if (resultText.isBlank()) {
            throw new AgentXException(AgentXException.CODE_INVALID_STATE, "回答不能为空");
        }
        List<ContentBlock> blocks = calls.stream()
                .map(call -> (ContentBlock) new ToolResultBlock(call.getId(), call.getName(),
                        TextBlock.builder().text(resultText).build()))
                .toList();
        Msg resumeMsg = resumeToolResults(blocks);

        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("replyId", payloadText(record, "replyId"));
        payload.put("answer", resultText);
        if (answers != null && !answers.isEmpty()) {
            payload.put("answers", answers.stream().map(this::answerView).toList());
        }
        payload.put("toolCalls", calls.stream().map(this::toolCallView).toList());
        return resumeTurn(session, turn, resumeMsg, AgentXEventType.QUESTION_ANSWERED, payload,
                chatBilling(session));
    }

    // ---- 回答文本拼装 ----

    /**
     * 结构化答案拼成带题号的工具结果文本；没有结构化答案时退回用户原文（旧客户端）。
     * 题干取自最后一轮 QUESTION_ASKED 的提问工具调用，避免只回传一串裸答案。
     */
    static String buildAnswerText(List<ToolUseBlock> calls, List<QuestionAnswer> answers, String fallback) {
        String plain = fallback == null ? "" : fallback.trim();
        if (answers == null || answers.isEmpty()) {
            return plain;
        }
        List<String> questions = questionTexts(calls);
        List<String> lines = new ArrayList<>();
        for (QuestionAnswer answer : answers) {
            String text = answerText(answer.selected(), answer.customText());
            if (text.isBlank()) {
                continue;
            }
            int index = answer.questionIndex();
            String question = index >= 0 && index < questions.size() ? questions.get(index) : "";
            String prefix = (index + 1) + ". ";
            lines.add((question.isBlank() ? prefix + "问题" : prefix + question) + "\n答：" + text);
        }
        return lines.isEmpty() ? plain : String.join("\n", lines);
    }

    /** 兼容批量 questions 数组与旧版单题入参。 */
    private static List<String> questionTexts(List<ToolUseBlock> calls) {
        for (ToolUseBlock call : calls) {
            if (!AgentXAskUserQuestionTool.NAME.equals(call.getName()) || call.getInput() == null) {
                continue;
            }
            Map<String, Object> input = call.getInput();
            if (input.get("questions") instanceof List<?> list) {
                List<String> texts = new ArrayList<>();
                for (Object item : list) {
                    texts.add(item instanceof Map<?, ?> map && map.get("question") instanceof String text
                            ? text.trim() : "");
                }
                if (!texts.isEmpty()) {
                    return texts;
                }
            }
            if (input.get("question") instanceof String question && !question.isBlank()) {
                return List.of(question.trim());
            }
        }
        return List.of();
    }

    private static String answerText(List<String> selected, String customText) {
        String joined = selected == null ? "" : selected.stream()
                .filter(Objects::nonNull)
                .map(String::trim)
                .filter(text -> !text.isEmpty())
                .collect(Collectors.joining("、"));
        String custom = customText == null ? "" : customText.trim();
        if (custom.isEmpty()) {
            return joined;
        }
        return joined.isEmpty() ? custom : joined + "（补充：" + custom + "）";
    }

    private Map<String, Object> answerView(QuestionAnswer answer) {
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("questionIndex", answer.questionIndex());
        view.put("selected", answer.selected() == null ? List.of() : answer.selected());
        if (answer.customText() != null && !answer.customText().isBlank()) {
            view.put("customText", answer.customText().trim());
        }
        return view;
    }

    @PreDestroy
    public void shutdown() {
        runExecutor.shutdownNow();
    }

    // ---- 恢复执行 ----

    /**
     * 外部工具结果回填消息：框架只允许 USER 消息携带文本/图片等块，
     * 工具结果必须用 TOOL 角色，否则构造时直接抛 IllegalArgumentException。
     */
    static Msg resumeToolResults(List<ContentBlock> blocks) {
        return Msg.builder().role(MsgRole.TOOL).content(blocks).build();
    }

    /** 恢复挂起轮次：占用同一会话槽位、置回 RUNNING，再用应答消息驱动框架继续。 */
    private AgentXChatVO.ResumeResult resumeTurn(AgentXSessionEntity session, AgentXTurnEntity turn, Msg resumeMsg,
                                                 String resultType, Map<String, Object> resultPayload,
                                                 LlmBillingSubject billing) {
        String sessionId = session.getSessionId();
        String turnId = turn.getTurnId();
        boolean chatSlot = acquireChatSlot(billing);
        AgentXRunRegistry.RunLease lease;
        try {
            lease = runRegistry.acquire(sessionId, session.getOwnerId(), turnId);
        } catch (RuntimeException e) {
            releaseChatSlot(billing, chatSlot);
            throw e;
        }
        boolean resumed = false;
        try {
            AgentXToolContext toolContext = captureToolContext(sessionId, turnId,
                    readSelection(turn.getSelectionJson()), billing);
            turnService.resume(turnId);
            resumed = true;
            sessionService.updateStatus(sessionId, AgentXSessionEntity.STATUS_RUNNING);
            sessionService.touch(sessionId);

            resultPayload.put("turnId", turnId);
            eventPublisher.emit(sessionId, turnId, resultType, resultPayload);

            Map<String, Object> started = new LinkedHashMap<>();
            started.put("turnId", turnId);
            started.put("model", turn.getModel());
            started.put("planMode", Boolean.TRUE.equals(session.getPlanMode()));
            started.put("resumed", true);
            eventPublisher.emit(sessionId, turnId, AgentXEventType.RUN_STARTED, started);
            attachOutbound(session, turnId);

            runExecutor.submit(() -> runTurn(session, turn, lease, toolContext, List.of(resumeMsg),
                    lastUserMessage(sessionId), true, billing, chatSlot));

            AgentXChatVO.ResumeResult result = new AgentXChatVO.ResumeResult();
            result.setSessionId(sessionId);
            result.setTurnId(turnId);
            result.setResumed(true);
            return result;
        } catch (RuntimeException e) {
            if (resumed) {
                markStartFailure(sessionId, turnId, e);
            }
            lease.release();
            releaseChatSlot(billing, chatSlot);
            throw e;
        }
    }

    /** 恢复时没有新的用户输入，用最近的提问重建记忆注入上下文。 */
    private String lastUserMessage(String sessionId) {
        List<AgentXMessageEntity> messages = messageService.recent(sessionId, 200);
        for (int i = messages.size() - 1; i >= 0; i--) {
            AgentXMessageEntity message = messages.get(i);
            if ("user".equals(message.getRole())
                    && !AgentXMessageEntity.KIND_SCHEDULE.equals(message.getKind())
                    && message.getContent() != null) {
                return message.getContent();
            }
        }
        return "";
    }

    // ---- 内部工具方法 ----

    private AgentXTurnEntity requireSuspendedTurn(String sessionId, String turnId) {
        if (turnId == null || turnId.isBlank()) {
            throw new AgentXException(AgentXException.CODE_INVALID_STATE, "缺少轮次标识");
        }
        AgentXTurnEntity turn = turnService.require(turnId);
        if (!sessionId.equals(turn.getSessionId())) {
            throw new AgentXException(AgentXException.CODE_INVALID_STATE, "轮次不属于当前会话");
        }
        if (!AgentXTurnEntity.STATUS_SUSPENDED.equals(turn.getStatus())) {
            throw new AgentXException(AgentXException.CODE_INVALID_STATE, "当前轮次不在等待确认状态");
        }
        return turn;
    }

    private List<ToolUseBlock> pendingToolCalls(AgentXEventRecord record) {
        JsonNode root = readJson(record.payloadJson());
        JsonNode calls = root == null ? null : root.path("toolCalls");
        List<ToolUseBlock> result = new ArrayList<>();
        if (calls != null && calls.isArray()) {
            for (JsonNode call : calls) {
                String id = call.path("toolCallId").asText("");
                String name = call.path("name").asText("");
                if (id.isBlank() || name.isBlank()) {
                    continue;
                }
                Map<String, Object> input = call.has("input") && call.get("input").isObject()
                        ? objectMapper.convertValue(call.get("input"), new TypeReference<Map<String, Object>>() {
                })
                        : Map.of();
                // 恢复时要带原始参数 JSON：框架按 ToolUseBlock.content 做 schema 校验，缺了会直接报错
                String content;
                try {
                    content = objectMapper.writeValueAsString(input);
                } catch (Exception e) {
                    content = null;
                }
                result.add(new ToolUseBlock(id, name, input, content, Map.of()));
            }
        }
        if (result.isEmpty()) {
            throw new AgentXException(AgentXException.CODE_INVALID_STATE, "找不到待确认的工具调用");
        }
        return result;
    }

    private Map<String, Object> toolCallView(ToolUseBlock call) {
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("toolCallId", call.getId());
        view.put("name", call.getName());
        view.put("input", call.getInput());
        return view;
    }

    private String payloadText(AgentXEventRecord record, String field) {
        JsonNode root = readJson(record.payloadJson());
        return root == null ? "" : root.path(field).asText("");
    }

    private JsonNode readJson(String json) {
        try {
            return json == null ? null : objectMapper.readTree(json);
        } catch (Exception e) {
            log.debug("AgentX 事件负载解析失败: {}", e.getMessage());
            return null;
        }
    }

    private AgentXSelection readSelection(String json) {
        if (json == null || json.isBlank()) {
            return AgentXSelection.empty();
        }
        try {
            return objectMapper.readValue(json, AgentXSelection.class);
        } catch (Exception e) {
            log.warn("AgentX 本轮上下文选择解析失败，按默认授权恢复: {}", e.getMessage());
            return AgentXSelection.empty();
        }
    }

    private AgentXSessionEntity resolveSession(String ownerId, String sessionId, String model,
                                               Long providerId, String message) {
        if (sessionId == null || sessionId.isBlank()) {
            if (model == null || model.isBlank()) {
                throw new AgentXException(AgentXException.CODE_MODEL_UNAVAILABLE, "请先选择模型");
            }
            return sessionService.create(ownerId, titleOf(message), model, providerId);
        }
        AgentXSessionEntity session = sessionService.getOwned(sessionId, ownerId, false);
        boolean modelChanged = model != null && !model.isBlank()
                && (!model.equals(session.getModel()) || !Objects.equals(providerId, session.getProviderId()));
        return modelChanged ? sessionService.updateModel(sessionId, model, providerId) : session;
    }

    // ---- 轮次运行与收尾 ----

    private void runTurn(AgentXSessionEntity session, AgentXTurnEntity turn,
                         AgentXRunRegistry.RunLease lease, AgentXToolContext toolContext, String message,
                         Long userMessageId, LlmBillingSubject billing, boolean chatSlot) {
        runTurn(session, turn, lease, toolContext, List.of(userMsg(message, userMessageId)), message,
                false, billing, chatSlot);
    }

    /** 用户消息带数据库 id，压缩时据此把被摘要的投影行与模型上下文对齐。 */
    static Msg userMsg(String message, Long userMessageId) {
        Msg.Builder builder = Msg.builder().role(MsgRole.USER).textContent(message);
        if (userMessageId != null) {
            builder.metadata(Map.of(AgentXCompactionService.METADATA_MESSAGE_ID, userMessageId));
        }
        return builder.build();
    }

    private void runTurn(AgentXSessionEntity session, AgentXTurnEntity turn, AgentXRunRegistry.RunLease lease,
                         AgentXToolContext toolContext, List<Msg> inputs, String hint, boolean resumed,
                         LlmBillingSubject billing, boolean chatSlot) {
        String sessionId = session.getSessionId();
        String turnId = turn.getTurnId();
        AgentXTurnBuffer buffer = streamRegistry.buffer(turnId);
        AgentXRunContext runContext = new AgentXRunContext(sessionId, turnId, buffer);
        runContext.setBillingSubject(billing);
        if (resumed) {
            runContext.markResumed();
        }
        lease.bindRunContext(runContext);
        // 压缩摘要等内部模型调用在同一运行线程读取该归属
        LlmBillingSubject previousBilling = LlmBillingContext.current();
        LlmBillingContext.set(billing);

        HarnessAgent agent = null;
        String status;
        AgentXErrorPresenter.Presented presentedError = null;
        Long messageId = null;
        try {
            AgentXPermissionPolicy permission = AgentXPermissionPolicy.resolve(turn.getPermissionJson(),
                    session.getPermissionMode(), session.getPermissionToolsJson());
            agent = agentFactory.create(session, toolContext, hint,
                    runContext::setRequestBreakdown, runContext, permission);
            dispatchRecorder.onTurnMainAgent(turnId, runContext.getMainAgentId(),
                    runContext.getMainAgentName());
            lease.bindAgent(agent);
            RuntimeContext.Builder runtimeBuilder = RuntimeContext.builder()
                    .userId(session.getOwnerId())
                    .sessionId(sessionId);
            // 子代理强制同步：父模型只会拿到一条工具结果，超时由框架中断，避免异步任务逃逸
            if (properties.getSubagent().isEnabled()) {
                runtimeBuilder.put(AgentSpawnTool.CTX_FORCE_SYNC, true)
                        .put(AgentSpawnTool.CTX_FORCE_SYNC_TIMEOUT_SECONDS,
                                properties.getSubagent().getForceSyncTimeoutSeconds());
            }
            RuntimeContext runtime = runtimeBuilder.build();
            agent.streamEvents(inputs, runtime)
                    .doOnNext(event -> eventBridge.onEvent(runContext, event))
                    .blockLast(Duration.ofMillis(properties.getSseTimeoutMs()));

            if (lease.isCancelRequested()) {
                status = AgentXTurnEntity.STATUS_CANCELLED;
            } else if (runContext.getSuspended().get()) {
                status = AgentXTurnEntity.STATUS_SUSPENDED;
            } else {
                status = AgentXTurnEntity.STATUS_DONE;
            }
        } catch (Exception e) {
            if (lease.isCancelRequested()) {
                status = AgentXTurnEntity.STATUS_CANCELLED;
            } else {
                status = AgentXTurnEntity.STATUS_ERROR;
                presentedError = AgentXErrorPresenter.present(e, objectMapper);
                log.error("AgentX 回合运行失败: sessionId={}, turnId={}, code={}",
                        sessionId, turnId, presentedError.code(), e);
            }
        } finally {
            closeQuietly(agent);
        }

        List<Long> droppedInterjectionIds = runContext.closeInterjections();
        markInterjectionsDropped(droppedInterjectionIds);
        try {
            if (AgentXTurnEntity.STATUS_CANCELLED.equals(status)) {
                runContext.markPendingToolsFailed("用户停止");
            }
            finishSubagents(runContext, status);
            messageId = persistAssistantMessage(sessionId, turnId, buffer, runContext);
            turnService.finish(turnId, status,
                    presentedError == null ? null : presentedError.code(),
                    presentedError == null ? null : presentedError.message());
            sessionService.updateStatus(sessionId, AgentXTurnEntity.STATUS_SUSPENDED.equals(status)
                    ? AgentXSessionEntity.STATUS_SUSPENDED : AgentXSessionEntity.STATUS_IDLE);
            sessionService.touch(sessionId);
            emitTerminal(sessionId, turnId, status, runContext, messageId, presentedError,
                    droppedInterjectionIds);
        } catch (Exception e) {
            log.error("AgentX 回合收尾失败: sessionId={}, turnId={}, status={}", sessionId, turnId, status, e);
        } finally {
            streamRegistry.releaseBuffer(turnId);
            lease.release();
            releaseChatSlot(billing, chatSlot);
            LlmBillingContext.set(previousBilling);
        }
    }

    /** 回合收尾兜底子代理卡片：框架事件缺失（中断/异常）时也能得到终态并落库。 */
    private void finishSubagents(AgentXRunContext runContext, String turnStatus) {
        String cardStatus = switch (turnStatus) {
            case AgentXTurnEntity.STATUS_CANCELLED -> "cancelled";
            case AgentXTurnEntity.STATUS_ERROR -> "error";
            default -> "interrupted";
        };
        try {
            for (Map<String, Object> card : runContext.finishUnfinishedSubagents(cardStatus)) {
                eventBridge.emitSubagentFinished(runContext, card);
            }
        } catch (Exception e) {
            log.warn("AgentX 子代理卡片收尾失败: sessionId={}, reason={}",
                    runContext.getSessionId(), rootMessage(e));
        }
        try {
            boolean converged = dispatchRecorder.onTurnFinished(runContext.getSessionId(),
                    runContext.getTurnId(), turnStatus);
            if (converged && !AgentXTurnEntity.STATUS_SUSPENDED.equals(turnStatus)) {
                turnService.markTokenSplitComplete(runContext.getTurnId());
            }
        } catch (Exception e) {
            log.warn("AgentX 调度统计收尾失败: sessionId={}, turnId={}, reason={}",
                    runContext.getSessionId(), runContext.getTurnId(), rootMessage(e));
        }
    }

    /** 回合结束仍未注入的插话回标「未生效」，消息保留不自动重发。 */
    private void markInterjectionsDropped(List<Long> messageIds) {
        if (messageIds.isEmpty()) {
            return;
        }
        try {
            messageService.markKind(messageIds, AgentXMessageEntity.KIND_INTERJECTION_DROPPED);
            log.info("AgentX 插话未生效回标: ids={}", messageIds);
        } catch (Exception e) {
            log.warn("AgentX 插话未生效回标失败: ids={}, reason={}", messageIds, e.getMessage());
        }
    }

    private Long persistAssistantMessage(String sessionId, String turnId, AgentXTurnBuffer buffer,
                                         AgentXRunContext runContext) {
        String text = buffer.text();
        String thinking = buffer.thinking();
        List<Map<String, Object>> blocks = runContext.blocksSnapshot();
        // 正文为空但存在工具块时同样落库：纯工具段/等待确认段刷新后仍需可见
        if (blocks.isEmpty() && text.isBlank() && thinking.isBlank()) {
            return null;
        }
        if (blocks.isEmpty()) {
            if (!thinking.isBlank()) {
                blocks.add(Map.of("type", "thinking", "content", thinking, "isStreaming", false));
            }
            if (!text.isBlank()) {
                blocks.add(Map.of("type", "response", "content", text, "isStreaming", false));
            }
        }
        List<Map<String, Object>> citations = runContext.citationsSnapshot();
        if (!citations.isEmpty()) {
            Map<String, Object> citationBlock = new LinkedHashMap<>();
            citationBlock.put("type", "citations");
            citationBlock.put("items", citations);
            blocks.add(citationBlock);
        }
        String blocksJson;
        try {
            blocksJson = objectMapper.writeValueAsString(blocks);
        } catch (Exception e) {
            blocksJson = null;
        }
        AgentXMessageEntity entity = messageService.append(sessionId, turnId, "assistant", text, blocksJson);
        return entity.getId();
    }

    private void emitTerminal(String sessionId, String turnId, String status, AgentXRunContext runContext,
                              Long messageId, AgentXErrorPresenter.Presented error,
                              List<Long> droppedInterjectionIds) {
        switch (status) {
            case AgentXTurnEntity.STATUS_DONE, AgentXTurnEntity.STATUS_CANCELLED -> {
                Map<String, Object> payload = new LinkedHashMap<>();
                payload.put("turnId", turnId);
                payload.put("status", status);
                payload.put("tokensIn", runContext.getTokensIn().get());
                payload.put("tokensOut", runContext.getTokensOut().get());
                if (messageId != null) {
                    payload.put("messageId", messageId);
                }
                putCitations(payload, runContext);
                putDroppedInterjections(payload, droppedInterjectionIds);
                eventPublisher.emit(sessionId, turnId, AgentXEventType.RUN_FINISHED, payload);
            }
            case AgentXTurnEntity.STATUS_SUSPENDED -> {
                Map<String, Object> payload = new LinkedHashMap<>();
                payload.put("turnId", turnId);
                payload.put("status", status);
                putCitations(payload, runContext);
                putDroppedInterjections(payload, droppedInterjectionIds);
                eventPublisher.emit(sessionId, turnId, AgentXEventType.RUN_SUSPENDED, payload);
            }
            default -> {
                AgentXErrorPresenter.Presented presented =
                        error == null ? AgentXErrorPresenter.fallback() : error;
                Map<String, Object> payload = new LinkedHashMap<>();
                payload.put("turnId", turnId);
                payload.put("code", presented.code());
                payload.put("title", presented.title());
                payload.put("message", presented.message());
                if (presented.detail() != null && !presented.detail().isBlank()) {
                    payload.put("detail", presented.detail());
                }
                putDroppedInterjections(payload, droppedInterjectionIds);
                eventPublisher.emit(sessionId, turnId, AgentXEventType.RUN_ERROR, payload);
            }
        }
    }

    /**
     * 通知外部出口补挂观察者：定时触发与恢复运行时，IM 侧很可能已经没有在线监听。
     * 出口不可用只记日志，绝不阻断回合。
     */
    private void attachOutbound(AgentXSessionEntity session, String turnId) {
        try {
            AgentXOutboundHook hook = outboundHookProvider.getIfAvailable();
            if (hook != null) {
                hook.attachIfAbsent(session, turnId);
            }
        } catch (Exception e) {
            log.warn("AgentX 外部出口挂载失败: sessionId={}, turnId={}, reason={}",
                    session.getSessionId(), turnId, e.getMessage());
        }
    }

    private void putDroppedInterjections(Map<String, Object> payload, List<Long> droppedInterjectionIds) {
        if (droppedInterjectionIds != null && !droppedInterjectionIds.isEmpty()) {
            payload.put("droppedInterjectionIds", droppedInterjectionIds);
        }
    }

    /** 本轮引用随终态事件下发，前端无需依赖可能被截断的工具结果原文 */
    private void putCitations(Map<String, Object> payload, AgentXRunContext runContext) {
        List<Map<String, Object>> citations = runContext.citationsSnapshot();
        if (!citations.isEmpty()) {
            payload.put("citations", citations);
        }
    }

    private String selectionJson(AgentXSelection selection) {
        if (selection == null || selection.isUnrestricted()) {
            return null;
        }
        try {
            return objectMapper.writeValueAsString(selection);
        } catch (Exception e) {
            log.warn("AgentX 上下文选择序列化失败，本轮按默认授权执行: {}", e.getMessage());
            return null;
        }
    }

    private String rootMessage(Throwable e) {
        Throwable cursor = e;
        while (cursor.getCause() != null && cursor.getCause() != cursor) {
            cursor = cursor.getCause();
        }
        String message = cursor.getMessage();
        return message == null || message.isBlank() ? cursor.getClass().getSimpleName() : message;
    }

    private void closeQuietly(HarnessAgent agent) {
        if (agent == null) {
            return;
        }
        try {
            agent.close();
        } catch (Exception e) {
            log.debug("AgentX Agent 关闭异常: {}", e.getMessage());
        }
    }

    // ---- 启用检查与配额 ----

    private void requireEnabled() {
        if (!properties.isEnabled()) {
            throw new AgentXException(AgentXException.CODE_DISABLED, "智能助手 未启用");
        }
    }

    /** 调用线程的归属优先（自动化 Runner 已设置）；否则按会话归属 + 交互聊天来源。 */
    private LlmBillingSubject billingSubject(String sessionId, String ownerId) {
        LlmBillingSubject current = LlmBillingContext.current();
        if (current != null) {
            return new LlmBillingSubject(current.userId(), current.source(), sessionId,
                    current.automationId(), current.requestId());
        }
        return new LlmBillingSubject(ownerId, LlmUsageSource.CHAT, sessionId, null, null);
    }

    private LlmBillingSubject chatBilling(AgentXSessionEntity session) {
        return new LlmBillingSubject(session.getOwnerId(), LlmUsageSource.CHAT,
                session.getSessionId(), null, null);
    }

    /** 交互聊天入口占一个每用户并发名额并做预算预检；自动化入口由执行服务自行占位。 */
    private boolean acquireChatSlot(LlmBillingSubject billing) {
        if (billing == null || billing.source() != LlmUsageSource.CHAT) {
            return false;
        }
        LlmQuotaService.Rejection rejection = quotaService.tryStartChat(billing.userId());
        if (rejection != null) {
            throw new AgentXException(rejection.code(), rejection.message());
        }
        return true;
    }

    private void releaseChatSlot(LlmBillingSubject billing, boolean acquired) {
        if (acquired && billing != null) {
            quotaService.releaseChat(billing.userId());
        }
    }

    private AgentXToolContext captureToolContext(String sessionId, String turnId,
                                                 AgentXSelection selection, LlmBillingSubject billing) {
        LlmBillingSubject previous = LlmBillingContext.current();
        LlmBillingContext.set(billing);
        try {
            return AgentXToolContext.capture(sessionId, turnId, selection);
        } finally {
            LlmBillingContext.set(previous);
        }
    }

    /** 首条消息截断为会话标题。 */
    private String titleOf(String message) {
        String text = message.trim().replaceAll("\\s+", " ");
        return text.length() <= 30 ? text : text.substring(0, 30);
    }
}
