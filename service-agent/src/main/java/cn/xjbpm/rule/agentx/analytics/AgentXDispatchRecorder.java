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
package cn.xjbpm.rule.agentx.analytics;

import cn.xjbpm.rule.agentx.config.AgentXProperties;
import cn.xjbpm.rule.agentx.session.AgentXTurnService;
import cn.xjbpm.rule.repository.AgentXDispatchRepository;
import cn.xjbpm.rule.repository.AgentXSessionRepository;
import cn.xjbpm.rule.repository.AgentXTurnRepository;
import cn.xjbpm.rule.repository.entity.AgentXDispatchEntity;
import cn.xjbpm.rule.repository.entity.AgentXSessionEntity;
import cn.xjbpm.rule.repository.entity.AgentXToolCallEntity;
import cn.xjbpm.rule.repository.entity.AgentXTurnEntity;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 子智能体调度埋点：把父子调度生命周期落成 {@code agentx_dispatch} 事实。
 * <p>
 * 子运行终态以父 {@code agent_spawn} 最终结果和子 AgentEnd 两条权威来源合并：
 * 父结果可修正临时 AgentEnd，但两者矛盾（父成功、子失败）时不按最后写入者取胜，置 UNKNOWN 并留痕。<br>
 * 框架未提供父 toolCallId → runId 的精确字段，同 Turn 同 agent 只有唯一未匹配请求时才推断绑定，
 * 多候选标记 AMBIGUOUS 并停止推断。<br>
 * 统计链路永远不能影响对话：所有入口吞异常，总开关关闭时直接跳过。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class AgentXDispatchRecorder {

    private static final int MAX_ERROR_MESSAGE = 1000;

    private static final int MAX_NAME_LENGTH = 128;

    private static final int MAX_SOURCE_LENGTH = 128;

    private static final int MAX_TURN_CACHE = 5000;

    private static final String STATUS_OK = "ok";

    private static final String STATUS_TIMEOUT = "timeout";

    private static final String STATUS_ERROR = "error";

    private static final String STATUS_CANCELLED = "cancelled";

    private static final String CODE_SPAWN_TOOL_ERROR = "SPAWN_TOOL_ERROR";

    private static final String CODE_SPAWN_TIMEOUT = "SPAWN_TIMEOUT";

    private static final String CODE_SPAWN_ERROR = "SPAWN_ERROR";

    private static final String CODE_SPAWN_CANCELLED = "SPAWN_CANCELLED";

    private static final String CODE_USER_DENIED = "USER_DENIED";

    private static final String CODE_PARENT_CHILD_CONFLICT = "PARENT_CHILD_CONFLICT";

    private static final String PARENT_STATUS_ACCEPTED = "accepted";

    private static final String PARENT_STATUS_EXPOSED = "exposed";

    private static final String PARENT_STATUS_REUSED = "reused";

    private static final String PARENT_STATUS_RUNNING = "running";

    private final AgentXDispatchRepository repository;

    private final AgentXTurnRepository turnRepository;

    private final AgentXSessionRepository sessionRepository;

    /** 回合大字段更新走业务层事务：事件流线程可能没有事务，且统计写不得污染对话事务。 */
    private final AgentXTurnService turnService;

    private final AgentXProperties properties;

    private final Map<String, TurnMeta> turnMeta = new ConcurrentHashMap<>();

    // ---- 父 spawn 请求与结果 ----

    public void onSpawnRequest(String sessionId, String turnId, String toolCallId, String agentKey,
                               String agentName, Long eventSeq) {
        if (!enabled() || turnId == null || toolCallId == null) {
            return;
        }
        try {
            if (repository.findByTurnIdAndParentSpawnToolCallId(turnId, toolCallId).isPresent()) {
                return;
            }
            LocalDateTime now = LocalDateTime.now();
            AgentXDispatchEntity row = newRow(sessionId, turnId, now);
            row.setParentSpawnToolCallId(toolCallId);
            row.setAgentKey(truncate(agentKey, 64));
            row.setAgentName(displayName(agentKey, agentName));
            row.setDispatchStatus(AgentXDispatchEntity.DISPATCH_REQUESTED);
            row.setRequestedAt(now);
            row.setRequestEventSeq(eventSeq);
            repository.save(row);
        } catch (DataIntegrityViolationException e) {
            log.debug("子智能体调度请求重复，已忽略: turnId={}, toolCallId={}", turnId, toolCallId);
        } catch (Exception e) {
            log.warn("记录子智能体调度请求失败: turnId={}, reason={}", turnId, e.getMessage());
        }
    }

    /**
     * 父 spawn 工具结束：保存父工具状态与文本状态，并按父最终结果收敛或修正子终态。
     *
     * @param toolState 工具结果状态 SUCCESS/ERROR/DENIED 等
     * @param resultStatus 父结果文本中的状态 ok/timeout/error/cancelled/accepted 等
     */
    public void onSpawnResult(String sessionId, String turnId, String toolCallId, String agentKey,
                              String agentName, String toolState, String resultStatus,
                              String errorText, Long eventSeq) {
        if (!enabled() || turnId == null || toolCallId == null) {
            return;
        }
        try {
            Optional<AgentXDispatchEntity> existing =
                    repository.findByTurnIdAndParentSpawnToolCallId(turnId, toolCallId);
            LocalDateTime now = LocalDateTime.now();
            AgentXDispatchEntity row;
            if (existing.isPresent()) {
                row = existing.get();
            } else {
                row = newRow(sessionId, turnId, now);
                row.setParentSpawnToolCallId(toolCallId);
                row.setAgentKey(truncate(agentKey, 64));
                row.setAgentName(displayName(agentKey, agentName));
                row.setDispatchStatus(AgentXDispatchEntity.DISPATCH_REQUESTED);
                row.setRequestedAt(now);
                row.setRequestEventSeq(eventSeq);
            }
            row.setParentToolState(truncate(toolState, 16));
            row.setParentResultStatus(truncate(resultStatus, 32));
            row.setParentResultEventSeq(eventSeq);
            if (!locked(row)) {
                applyParentResult(row, toolState, resultStatus, errorText, now);
            }
            persist(row, now);
        } catch (DataIntegrityViolationException e) {
            log.debug("子智能体调度结果重复，已忽略: turnId={}, toolCallId={}", turnId, toolCallId);
        } catch (Exception e) {
            log.warn("记录子智能体调度结果失败: turnId={}, reason={}", turnId, e.getMessage());
        }
    }

    // ---- 子运行生命周期 ----

    public void onChildStart(String sessionId, String turnId, String runId, String agentKey,
                             String agentName, String childSessionId, String source, Long eventSeq) {
        if (!enabled() || turnId == null) {
            return;
        }
        try {
            LocalDateTime now = LocalDateTime.now();
            if (runId != null) {
                Optional<AgentXDispatchEntity> existing =
                        repository.findByTurnIdAndFrameworkRunId(turnId, runId);
                if (existing.isPresent()) {
                    AgentXDispatchEntity row = existing.get();
                    if (row.getStartedAt() == null) {
                        startRun(row, runId, agentKey, agentName, childSessionId, source, eventSeq, now);
                    }
                    persist(row, now);
                    return;
                }
            }
            List<AgentXDispatchEntity> candidates = agentKey == null
                    ? List.of()
                    : repository.findPendingRequests(turnId, agentKey, AgentXDispatchEntity.LINK_NONE);

            if (runId != null && candidates.size() == 1) {
                AgentXDispatchEntity row = candidates.get(0);
                row.setLinkStatus(AgentXDispatchEntity.LINK_INFERRED);
                startRun(row, runId, agentKey, agentName, childSessionId, source, eventSeq, now);
                persist(row, now);
                return;
            }

            boolean ambiguous = candidates.size() > 1;
            if (ambiguous) {
                for (AgentXDispatchEntity candidate : candidates) {
                    candidate.setLinkStatus(AgentXDispatchEntity.LINK_AMBIGUOUS);
                    candidate.setParentResultAmbiguous(true);
                    persist(candidate, now);
                }
            }

            AgentXDispatchEntity row = newRow(sessionId, turnId, now);
            row.setAgentKey(truncate(agentKey, 64));
            row.setAgentName(displayName(agentKey, agentName));
            row.setLinkStatus(ambiguous
                    ? AgentXDispatchEntity.LINK_AMBIGUOUS : AgentXDispatchEntity.LINK_UNLINKED);
            row.setParentResultAmbiguous(ambiguous);
            row.setRequestedAt(null);
            startRun(row, runId, agentKey, agentName, childSessionId, source, eventSeq, now);
            repository.save(row);
        } catch (DataIntegrityViolationException e) {
            log.debug("子智能体开始事件重复，已忽略: turnId={}, runId={}", turnId, runId);
        } catch (Exception e) {
            log.warn("记录子智能体开始失败: turnId={}, reason={}", turnId, e.getMessage());
        }
    }

    public void onChildToolCall(String turnId, String runId) {
        if (!enabled() || turnId == null || runId == null) {
            return;
        }
        try {
            Optional<AgentXDispatchEntity> existing = repository.findByTurnIdAndFrameworkRunId(turnId, runId);
            if (existing.isEmpty()) {
                return;
            }
            AgentXDispatchEntity row = existing.get();
            row.setToolCalls((row.getToolCalls() == null ? 0 : row.getToolCalls()) + 1);
            persist(row, LocalDateTime.now());
        } catch (Exception e) {
            log.warn("记录子智能体工具调用数失败: turnId={}, reason={}", turnId, e.getMessage());
        }
    }

    public void onChildUsage(String turnId, String runId, long tokensIn, long tokensOut, Long eventSeq) {
        if (!enabled() || turnId == null || runId == null || (tokensIn <= 0 && tokensOut <= 0)) {
            return;
        }
        try {
            Optional<AgentXDispatchEntity> existing = repository.findByTurnIdAndFrameworkRunId(turnId, runId);
            if (existing.isEmpty()) {
                return;
            }
            AgentXDispatchEntity row = existing.get();
            Long lastSeq = row.getLastUsageEventSeq();
            if (eventSeq != null && lastSeq != null && eventSeq <= lastSeq) {
                return;
            }
            row.setTokensIn((row.getTokensIn() == null ? 0L : row.getTokensIn()) + Math.max(0L, tokensIn));
            row.setTokensOut((row.getTokensOut() == null ? 0L : row.getTokensOut()) + Math.max(0L, tokensOut));
            if (eventSeq != null) {
                row.setLastUsageEventSeq(eventSeq);
            }
            persist(row, LocalDateTime.now());
        } catch (Exception e) {
            log.warn("记录子智能体用量失败: turnId={}, reason={}", turnId, e.getMessage());
        }
    }

    public void onChildBlocked(String turnId, String runId) {
        if (!enabled() || turnId == null || runId == null) {
            return;
        }
        try {
            Optional<AgentXDispatchEntity> existing = repository.findByTurnIdAndFrameworkRunId(turnId, runId);
            if (existing.isEmpty()) {
                return;
            }
            AgentXDispatchEntity row = existing.get();
            row.setEverBlocked(true);
            if (AgentXDispatchEntity.RUN_RUNNING.equals(row.getRunStatus())) {
                row.setRunStatus(AgentXDispatchEntity.RUN_BLOCKED);
            }
            persist(row, LocalDateTime.now());
        } catch (Exception e) {
            log.warn("记录子智能体阻断失败: turnId={}, reason={}", turnId, e.getMessage());
        }
    }

    public void onChildEnd(String turnId, String runId, String summary, Long eventSeq) {
        if (!enabled() || turnId == null || runId == null) {
            return;
        }
        try {
            Optional<AgentXDispatchEntity> existing = repository.findByTurnIdAndFrameworkRunId(turnId, runId);
            if (existing.isEmpty()) {
                return;
            }
            LocalDateTime now = LocalDateTime.now();
            AgentXDispatchEntity row = existing.get();
            row.setEndEventSeq(eventSeq);
            if (!locked(row) && row.getTerminalOutcome() == null) {
                String outcome = summary == null || summary.isBlank()
                        ? AgentXDispatchEntity.OUTCOME_EMPTY : AgentXDispatchEntity.OUTCOME_DONE;
                row.setTerminalOutcome(outcome);
                row.setRunStatus(outcome);
                row.setTerminalAuthority(AgentXDispatchEntity.AUTHORITY_AGENT_END);
                closeRun(row, now);
                row.setTerminalAt(now);
            }
            persist(row, now);
        } catch (Exception e) {
            log.warn("记录子智能体结束失败: turnId={}, reason={}", turnId, e.getMessage());
        }
    }

    // ---- 主智能体用量与身份 ----

    public void onTurnMainAgent(String turnId, Long mainAgentId, String mainAgentName) {
        if (!enabled() || turnId == null || mainAgentName == null || mainAgentName.isBlank()) {
            return;
        }
        try {
            turnService.snapshotMainAgent(turnId, mainAgentId,
                    truncate(mainAgentName, MAX_NAME_LENGTH));
        } catch (Exception e) {
            log.warn("记录回合主智能体快照失败: turnId={}, reason={}", turnId, e.getMessage());
        }
    }

    public void onMainUsage(String turnId, long tokensIn, long tokensOut, Long eventSeq) {
        if (!enabled() || turnId == null || eventSeq == null || (tokensIn <= 0 && tokensOut <= 0)) {
            return;
        }
        try {
            turnService.addMainUsage(turnId, tokensIn, tokensOut, eventSeq);
        } catch (Exception e) {
            log.warn("记录主智能体用量失败: turnId={}, reason={}", turnId, e.getMessage());
        }
    }

    // ---- 回合收尾与启动恢复 ----

    /**
     * 收敛本回合仍开放的调度；成功返回 true 表示可标记 Token 拆分完成。
     */
    public boolean onTurnFinished(String sessionId, String turnId, String turnStatus) {
        if (!enabled() || turnId == null) {
            return false;
        }
        try {
            String outcome = AgentXTurnEntity.STATUS_CANCELLED.equals(turnStatus)
                    ? AgentXDispatchEntity.OUTCOME_CANCELLED
                    : AgentXTurnEntity.STATUS_ERROR.equals(turnStatus)
                    ? AgentXDispatchEntity.OUTCOME_ERROR
                    : AgentXDispatchEntity.OUTCOME_INTERRUPTED;
            converge(repository.findByTurnIdAndTerminalAtIsNull(turnId), outcome,
                    AgentXDispatchEntity.AUTHORITY_TURN_FINISH);
            return true;
        } catch (Exception e) {
            log.warn("收敛回合调度统计失败: sessionId={}, turnId={}, reason={}",
                    sessionId, turnId, e.getMessage());
            return false;
        }
    }

    /** 进程重启后收敛被标记为 INTERRUPTED 的回合；SUSPENDED 不在入参中。 */
    public void onStartupRecovery(Collection<String> turnIds) {
        if (!enabled() || turnIds == null || turnIds.isEmpty()) {
            return;
        }
        try {
            List<AgentXDispatchEntity> open =
                    repository.findByTurnIdInAndTerminalAtIsNull(turnIds);
            converge(open, AgentXDispatchEntity.OUTCOME_INTERRUPTED,
                    AgentXDispatchEntity.AUTHORITY_STARTUP_RECOVERY);
            if (!open.isEmpty()) {
                log.warn("AgentX 启动恢复: 收敛开放子调度, count={}, turns={}", open.size(), turnIds.size());
            }
        } catch (Exception e) {
            log.warn("启动恢复收敛子调度失败: turns={}, reason={}", turnIds.size(), e.getMessage());
        }
    }

    // ---- 内部合并规则 ----

    private void applyParentResult(AgentXDispatchEntity row, String toolState, String resultStatus,
                                   String errorText, LocalDateTime now) {
        boolean toolSuccess = AgentXToolCallEntity.STATE_SUCCESS.equals(toolState);
        String status = resultStatus == null ? "" : resultStatus.trim().toLowerCase(Locale.ROOT);
        if (STATUS_OK.equals(status)) {
            if (toolSuccess) {
                applyParentOk(row, now);
            } else {
                applyParentTerminal(row, AgentXDispatchEntity.OUTCOME_ERROR,
                        CODE_SPAWN_TOOL_ERROR, errorText, now);
            }
            return;
        }
        if (STATUS_TIMEOUT.equals(status)) {
            applyParentTerminal(row, AgentXDispatchEntity.OUTCOME_TIMEOUT,
                    CODE_SPAWN_TIMEOUT, errorText, now);
            return;
        }
        if (STATUS_ERROR.equals(status)) {
            applyParentTerminal(row, AgentXDispatchEntity.OUTCOME_ERROR,
                    CODE_SPAWN_ERROR, errorText, now);
            return;
        }
        if (STATUS_CANCELLED.equals(status)) {
            applyParentTerminal(row, AgentXDispatchEntity.OUTCOME_CANCELLED,
                    CODE_SPAWN_CANCELLED, errorText, now);
            return;
        }
        if (!toolSuccess) {
            applyParentTerminal(row, AgentXDispatchEntity.OUTCOME_ERROR,
                    AgentXToolCallEntity.STATE_DENIED.equals(toolState) ? CODE_USER_DENIED : CODE_SPAWN_TOOL_ERROR,
                    errorText, now);
            return;
        }
        if (PARENT_STATUS_ACCEPTED.equals(status) || PARENT_STATUS_EXPOSED.equals(status)
                || PARENT_STATUS_REUSED.equals(status) || PARENT_STATUS_RUNNING.equals(status)) {
            row.setDispatchStatus(AgentXDispatchEntity.DISPATCH_ACCEPTED);
        }
    }

    /** 父成功：子已成功则保留子权威；子已失败则视为矛盾，不按最后写入者取胜。 */
    private void applyParentOk(AgentXDispatchEntity row, LocalDateTime now) {
        row.setDispatchStatus(AgentXDispatchEntity.DISPATCH_ACCEPTED);
        String existing = row.getTerminalOutcome();
        if (existing == null) {
            row.setTerminalOutcome(AgentXDispatchEntity.OUTCOME_DONE);
            row.setTerminalAuthority(AgentXDispatchEntity.AUTHORITY_PARENT_RESULT);
            row.setRunStatus(AgentXDispatchEntity.RUN_DONE);
            closeRun(row, now);
            row.setTerminalAt(now);
            return;
        }
        if (AgentXDispatchEntity.OUTCOME_DONE.equals(existing)
                || AgentXDispatchEntity.OUTCOME_EMPTY.equals(existing)) {
            return;
        }
        row.setTerminalOutcome(AgentXDispatchEntity.OUTCOME_UNKNOWN);
        row.setTerminalAuthority(AgentXDispatchEntity.AUTHORITY_PARENT_RESULT);
        row.setConflictFlag(true);
        row.setErrorCode(CODE_PARENT_CHILD_CONFLICT);
        row.setErrorMessage("父工具返回成功，但子运行已判定为 " + existing);
        row.setTerminalAt(now);
    }

    /** 父失败/超时/取消：权威结果覆盖临时 AgentEnd。 */
    private void applyParentTerminal(AgentXDispatchEntity row, String outcome, String code,
                                     String errorText, LocalDateTime now) {
        row.setTerminalOutcome(outcome);
        row.setRunStatus(outcome);
        row.setTerminalAuthority(AgentXDispatchEntity.AUTHORITY_PARENT_RESULT);
        row.setErrorCode(code);
        row.setErrorMessage(truncate(errorText, MAX_ERROR_MESSAGE));
        boolean neverStarted = row.getStartedAt() == null;
        row.setDispatchStatus(neverStarted && AgentXDispatchEntity.OUTCOME_ERROR.equals(outcome)
                ? AgentXDispatchEntity.DISPATCH_REJECTED : AgentXDispatchEntity.DISPATCH_ACCEPTED);
        closeRun(row, now);
        row.setTerminalAt(now);
    }

    private void converge(List<AgentXDispatchEntity> open, String outcome, String authority) {
        LocalDateTime now = LocalDateTime.now();
        for (AgentXDispatchEntity row : open) {
            if (row.getStartedAt() == null) {
                row.setTerminalOutcome(AgentXDispatchEntity.OUTCOME_NO_START);
            } else {
                row.setTerminalOutcome(outcome);
                row.setRunStatus(outcome);
                closeRun(row, now);
            }
            row.setTerminalAuthority(authority);
            row.setTerminalAt(now);
            persist(row, now);
        }
    }

    private void startRun(AgentXDispatchEntity row, String runId, String agentKey, String agentName,
                          String childSessionId, String source, Long eventSeq, LocalDateTime now) {
        if (runId != null) {
            row.setFrameworkRunId(runId);
        }
        if (row.getAgentKey() == null) {
            row.setAgentKey(truncate(agentKey, 64));
        }
        if (row.getAgentName() == null) {
            row.setAgentName(displayName(agentKey, agentName));
        }
        row.setChildSessionId(truncate(childSessionId, 64));
        row.setSourceRaw(truncate(source, MAX_SOURCE_LENGTH));
        row.setStartedAt(now);
        row.setRunStatus(AgentXDispatchEntity.RUN_RUNNING);
        row.setDispatchStatus(AgentXDispatchEntity.DISPATCH_ACCEPTED);
        row.setStartEventSeq(eventSeq);
        if (row.getToolCalls() == null) {
            row.setToolCalls(0);
        }
    }

    private AgentXDispatchEntity newRow(String sessionId, String turnId, LocalDateTime now) {
        TurnMeta meta = meta(sessionId, turnId);
        AgentXDispatchEntity row = new AgentXDispatchEntity();
        row.setDispatchId(UUID.randomUUID().toString());
        row.setSessionId(sessionId);
        row.setTurnId(turnId);
        row.setOwnerId(meta.ownerId());
        row.setResolvedMainAgentId(meta.mainAgentId());
        row.setDepth(1);
        row.setLinkStatus(AgentXDispatchEntity.LINK_NONE);
        row.setParentResultAmbiguous(Boolean.FALSE);
        row.setDispatchStatus(AgentXDispatchEntity.DISPATCH_UNKNOWN);
        row.setRunStatus(AgentXDispatchEntity.RUN_NOT_STARTED);
        row.setEverBlocked(Boolean.FALSE);
        row.setConflictFlag(Boolean.FALSE);
        row.setCohortAt(now);
        row.setCreateTime(now);
        row.setUpdateTime(now);
        row.setRevision(0);
        return row;
    }

    private TurnMeta meta(String sessionId, String turnId) {
        if (turnMeta.size() > MAX_TURN_CACHE) {
            turnMeta.clear();
        }
        return turnMeta.computeIfAbsent(String.valueOf(turnId), key -> {
            Long resolvedMainAgentId = null;
            if (turnId != null) {
                resolvedMainAgentId = turnRepository.findById(turnId)
                        .map(AgentXTurnEntity::getResolvedMainAgentId)
                        .orElse(null);
            }
            String ownerId = null;
            if (sessionId != null) {
                AgentXSessionEntity session = sessionRepository.findById(sessionId).orElse(null);
                if (session != null) {
                    ownerId = session.getOwnerId();
                    if (resolvedMainAgentId == null) {
                        resolvedMainAgentId = session.getMainAgentId();
                    }
                }
            }
            return new TurnMeta(ownerId, resolvedMainAgentId);
        });
    }

    private void persist(AgentXDispatchEntity row, LocalDateTime now) {
        row.setUpdateTime(now);
        row.setRevision(row.getRevision() == null ? 1 : row.getRevision() + 1);
        repository.save(row);
    }

    /** 已由回合收尾/启动恢复定稿的行，父结果和子结束事件只补审计字段。 */
    private static boolean locked(AgentXDispatchEntity row) {
        return AgentXDispatchEntity.AUTHORITY_TURN_FINISH.equals(row.getTerminalAuthority())
                || AgentXDispatchEntity.AUTHORITY_STARTUP_RECOVERY.equals(row.getTerminalAuthority());
    }

    private static void closeRun(AgentXDispatchEntity row, LocalDateTime now) {
        if (row.getStartedAt() != null && row.getEndedAt() == null) {
            row.setEndedAt(now);
            row.setDurationMs(Math.max(0L, Duration.between(row.getStartedAt(), now).toMillis()));
        }
        if (row.getRequestedAt() != null) {
            row.setDispatchDurationMs(
                    Math.max(0L, Duration.between(row.getRequestedAt(), now).toMillis()));
        }
    }

    private boolean enabled() {
        return properties.getAnalytics().isEnabled();
    }

    private static String displayName(String agentKey, String agentName) {
        String text = agentName == null || agentName.isBlank() ? agentKey : agentName;
        return truncate(text, MAX_NAME_LENGTH);
    }

    private static String truncate(String value, int maxLength) {
        if (value == null) {
            return null;
        }
        String text = value.trim();
        if (text.isEmpty()) {
            return null;
        }
        return text.length() > maxLength ? text.substring(0, maxLength) : text;
    }

    private record TurnMeta(String ownerId, Long mainAgentId) {
    }
}