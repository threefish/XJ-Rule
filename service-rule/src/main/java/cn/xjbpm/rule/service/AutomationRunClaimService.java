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

package cn.xjbpm.rule.service;

import cn.xjbpm.rule.properties.RuleServiceProperties;
import cn.xjbpm.rule.repository.AutomationRepository;
import cn.xjbpm.rule.repository.AutomationRunRepository;
import cn.xjbpm.rule.repository.entity.AutomationEntity;
import cn.xjbpm.rule.repository.entity.AutomationRunEntity;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.Optional;
import java.util.UUID;

/**
 * 自动化执行权抢占。
 * <p>
 * 对 automation 行加悲观写锁，把同一自动化的并发触发串行化；跨实例部署时锁仍由数据库保证。
 * 抢占成功后才创建 RUNNING 记录，避免“先查后写”的竞态。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class AutomationRunClaimService {

    public static final String STATUS_RUNNING = "RUNNING";
    public static final String STATUS_SUCCESS = "SUCCESS";
    public static final String STATUS_SKIPPED = "SKIPPED";
    public static final String STATUS_FAILED = "FAILED";

    private final AutomationRepository automationRepository;
    private final AutomationRunRepository runRepository;
    private final RuleServiceProperties properties;

    public enum ClaimStatus {
        CLAIMED, NOT_FOUND, DISABLED, EXPIRED, SKIPPED
    }

    public record ClaimResult(ClaimStatus status, AutomationEntity automation,
                              AutomationRunEntity run, String sessionId) {
        static ClaimResult of(ClaimStatus status, AutomationEntity automation) {
            return new ClaimResult(status, automation, null, null);
        }
    }

    /**
     * 在事务内完成：过期检查、并发检查、RUNNING 记录创建、MERGED 会话初始化。
     * RUNNING 超过配置时长仍未结束的，视为进程中断，标记失败后允许重新抢占。
     */
    @Transactional
    public ClaimResult claim(Long automationId, String triggerType) {
        AutomationEntity entity = automationRepository.findByIdForUpdate(automationId).orElse(null);
        if (entity == null) {
            return ClaimResult.of(ClaimStatus.NOT_FOUND, null);
        }
        if (!Boolean.TRUE.equals(entity.getEnabled())) {
            return ClaimResult.of(ClaimStatus.DISABLED, entity);
        }
        LocalDateTime now = LocalDateTime.now();
        if (isExpired(entity, now)) {
            entity.setEnabled(false);
            automationRepository.save(entity);
            return ClaimResult.of(ClaimStatus.EXPIRED, entity);
        }

        Optional<AutomationRunEntity> running = runRepository
                .findFirstByAutomationIdAndStatusOrderByStartedAtDesc(automationId, STATUS_RUNNING);
        if (running.isPresent()) {
            AutomationRunEntity current = running.get();
            if (isStale(current, now)) {
                current.setStatus(STATUS_FAILED);
                current.setFinishedAt(now);
                current.setErrorMsg("执行超时或进程中断，已自动标记失败");
                runRepository.save(current);
                log.warn("自动化存在超时 RUNNING 记录，已标记失败：id={}, runId={}", automationId, current.getId());
            } else {
                pruneSkipped(automationId, now);
                return ClaimResult.of(ClaimStatus.SKIPPED, entity);
            }
        }

        String sessionId = resolveSessionId(entity);
        AutomationRunEntity run = new AutomationRunEntity();
        run.setAutomationId(automationId);
        run.setSessionId(sessionId);
        run.setTriggerType(triggerType);
        run.setStatus(STATUS_RUNNING);
        run.setStartedAt(now);
        runRepository.save(run);
        return new ClaimResult(ClaimStatus.CLAIMED, entity, run, sessionId);
    }

    /**
     * agentx_session.session_id 为 varchar(36)：历史遗留的 64 位会话 ID（或缺失）无法在建会话时落库，
     * 合并模式下直接重建，后续轮次沿新 ID 累积历史。
     */
    private String resolveSessionId(AutomationEntity entity) {
        if ("MERGED".equals(entity.getOutputMode())) {
            String sessionId = entity.getSessionId();
            if (sessionId == null || sessionId.isBlank() || sessionId.length() > 36) {
                sessionId = UUID.randomUUID().toString();
                entity.setSessionId(sessionId);
                automationRepository.save(entity);
            }
            return sessionId;
        }
        return UUID.randomUUID().toString();
    }

    private void pruneSkipped(Long automationId, LocalDateTime now) {
        int retentionDays = properties.getAutomationSkippedRetentionDays() == null
                ? 7 : properties.getAutomationSkippedRetentionDays();
        long deleted = runRepository.deleteByAutomationIdAndStatusAndStartedAtBefore(
                automationId, STATUS_SKIPPED, now.minusDays(retentionDays));
        if (deleted > 0) {
            log.debug("清理过期 SKIPPED 记录：automationId={}, count={}", automationId, deleted);
        }
    }

    private boolean isStale(AutomationRunEntity run, LocalDateTime now) {
        if (run.getStartedAt() == null) {
            return true;
        }
        int timeoutMinutes = properties.getAutomationRunningTimeoutMinutes() == null
                ? 120 : properties.getAutomationRunningTimeoutMinutes();
        return run.getStartedAt().isBefore(now.minusMinutes(timeoutMinutes));
    }

    private boolean isExpired(AutomationEntity entity, LocalDateTime now) {
        return Boolean.TRUE.equals(entity.getExpiryEnabled()) && entity.getExpiresAt() != null
                && entity.getExpiresAt().isBefore(now);
    }
}
