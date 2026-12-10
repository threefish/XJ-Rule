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
package cn.xjbpm.rule.agentx.session;

import cn.xjbpm.rule.agentx.AgentXException;
import cn.xjbpm.rule.repository.AgentXTurnRepository;
import cn.xjbpm.rule.repository.entity.AgentXTurnEntity;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * 轮次状态与 token 汇总。
 * <p>
 * token 汇总本轮父代理与全部子代理的 {@code ModelCallEndEvent.usage}，不按 source 归属，
 * 避免漏计辅助调用；source 只用于前端展示。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class AgentXTurnService {

    private final AgentXTurnRepository turnRepository;

    @Transactional(rollbackFor = Exception.class)
    public AgentXTurnEntity start(String turnId, String sessionId, String model, Long providerId) {
        return start(turnId, sessionId, model, providerId, null);
    }

    @Transactional(rollbackFor = Exception.class)
    public AgentXTurnEntity start(String turnId, String sessionId, String model, Long providerId,
                                  String selectionJson) {
        return start(turnId, sessionId, model, providerId, selectionJson, null);
    }

    @Transactional(rollbackFor = Exception.class)
    public AgentXTurnEntity start(String turnId, String sessionId, String model, Long providerId,
                                  String selectionJson, String permissionJson) {
        LocalDateTime now = LocalDateTime.now();
        AgentXTurnEntity entity = new AgentXTurnEntity();
        entity.setTurnId(turnId == null || turnId.isBlank() ? UUID.randomUUID().toString() : turnId);
        entity.setSessionId(sessionId);
        entity.setStatus(AgentXTurnEntity.STATUS_RUNNING);
        entity.setModel(model);
        entity.setProviderId(providerId);
        entity.setSelectionJson(selectionJson);
        entity.setPermissionJson(permissionJson);
        entity.setCreateTime(now);
        entity.setUpdateTime(now);
        return turnRepository.save(entity);
    }

    @Transactional(rollbackFor = Exception.class)
    public void bindRunId(String turnId, String runId) {
        turnRepository.findById(turnId).ifPresent(entity -> {
            entity.setRunId(runId);
            entity.setUpdateTime(LocalDateTime.now());
            turnRepository.save(entity);
        });
    }

    @Transactional(rollbackFor = Exception.class)
    public void addUsage(String turnId, long tokensIn, long tokensOut) {
        if (tokensIn <= 0 && tokensOut <= 0) {
            return;
        }
        turnRepository.findById(turnId).ifPresent(entity -> {
            entity.setTokensIn(entity.getTokensIn() + tokensIn);
            entity.setTokensOut(entity.getTokensOut() + tokensOut);
            entity.setUpdateTime(LocalDateTime.now());
            turnRepository.save(entity);
        });
    }

    @Transactional(rollbackFor = Exception.class)
    public AgentXTurnEntity finish(String turnId, String status, String errorCode, String errorMessage) {
        AgentXTurnEntity entity = turnRepository.findById(turnId)
                .orElseThrow(() -> new AgentXException(AgentXException.CODE_INVALID_STATE, "轮次不存在: " + turnId));
        LocalDateTime now = LocalDateTime.now();
        entity.setStatus(status);
        entity.setErrorCode(errorCode);
        entity.setErrorMessage(errorMessage);
        entity.setUpdateTime(now);
        entity.setFinishedAt(now);
        return turnRepository.save(entity);
    }

    /** HITL 应答后把挂起轮次重新置为运行中，保持单一终态只有一次落定。 */
    @Transactional(rollbackFor = Exception.class)
    public AgentXTurnEntity resume(String turnId) {
        AgentXTurnEntity entity = require(turnId);
        entity.setStatus(AgentXTurnEntity.STATUS_RUNNING);
        entity.setErrorCode(null);
        entity.setErrorMessage(null);
        entity.setFinishedAt(null);
        entity.setUpdateTime(LocalDateTime.now());
        return turnRepository.save(entity);
    }

    public List<AgentXTurnEntity> listBySession(String sessionId) {
        return turnRepository.findBySessionIdOrderByCreateTimeAsc(sessionId);
    }

    public Optional<AgentXTurnEntity> currentRunning(String sessionId) {
        return turnRepository.findFirstBySessionIdAndStatusOrderByCreateTimeDesc(
                sessionId, AgentXTurnEntity.STATUS_RUNNING);
    }

    /** 挂起轮次仍占用框架会话状态，新消息必须先处理完它。 */
    public Optional<AgentXTurnEntity> currentSuspended(String sessionId) {
        return turnRepository.findFirstBySessionIdAndStatusOrderByCreateTimeDesc(
                sessionId, AgentXTurnEntity.STATUS_SUSPENDED);
    }

    public AgentXTurnEntity require(String turnId) {
        return turnRepository.findById(turnId)
                .orElseThrow(() -> new AgentXException(AgentXException.CODE_INVALID_STATE, "轮次不存在: " + turnId));
    }

    /**
     * 进程重启后把遗留 RUNNING 标记为 INTERRUPTED，前端据此展示「已中断，可继续」。
     *
     * @return 被标记的轮次 ID，供调度统计收敛对应开放子运行
     */
    @Transactional(rollbackFor = Exception.class)
    public List<String> markRunningAsInterrupted() {
        List<String> turnIds = turnRepository.findTurnIdsByStatus(AgentXTurnEntity.STATUS_RUNNING);
        int updated = turnRepository.markStatus(AgentXTurnEntity.STATUS_RUNNING,
                AgentXTurnEntity.STATUS_INTERRUPTED, "PROCESS_RESTARTED", LocalDateTime.now());
        if (updated > 0) {
            log.warn("AgentX 启动恢复: 轮次中断标记, count={}", updated);
        }
        return turnIds;
    }

    /** 调度统计：回合结束时标记主/子 Token 拆分已完成。 */
    @Transactional(rollbackFor = Exception.class)
    public void markTokenSplitComplete(String turnId) {
        if (turnId == null) {
            return;
        }
        turnRepository.markTokenSplitComplete(turnId, LocalDateTime.now());
    }

    /**
     * 调度统计：写入本轮实际生效的主智能体快照，首个写入为准。
     * <p>
     * 由事件流线程调用，可能没有事务上下文，也可能处在对话事务内；用独立事务收口，
     * 统计写失败只回滚本方法，不得把调用方事务标成回滚。
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW, rollbackFor = Exception.class)
    public void snapshotMainAgent(String turnId, Long mainAgentId, String mainAgentName) {
        if (turnId == null || turnId.isBlank()) {
            return;
        }
        turnRepository.snapshotMainAgent(turnId, mainAgentId, mainAgentName, LocalDateTime.now());
    }

    /** 调度统计：按事件 seq 幂等累加主智能体用量，事务边界同 {@link #snapshotMainAgent}。 */
    @Transactional(propagation = Propagation.REQUIRES_NEW, rollbackFor = Exception.class)
    public void addMainUsage(String turnId, long tokensIn, long tokensOut, Long seq) {
        if (turnId == null || turnId.isBlank() || seq == null) {
            return;
        }
        turnRepository.addMainUsage(turnId, Math.max(0L, tokensIn), Math.max(0L, tokensOut), seq,
                LocalDateTime.now());
    }
}
