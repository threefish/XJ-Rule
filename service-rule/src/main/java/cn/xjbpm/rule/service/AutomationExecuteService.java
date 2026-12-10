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
import cn.xjbpm.rule.service.AutomationRunClaimService;
import cn.xjbpm.rule.service.llm.LlmQuotaService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;

/**
 * 自动化执行服务
 * <p>
 * 编排无头执行流程：抢占（过期/并发/超时回收）→ 建 run 记录 → 以创建者身份在 AgentX 会话上跑一轮 → 更新状态。
 * 执行身份始终是任务创建者（owner），不是触发者或 system，工具面与数据归属随之收敛。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class AutomationExecuteService {

    private final AutomationRepository automationRepository;
    private final AutomationRunRepository runRepository;
    private final AutomationRunClaimService claimService;
    private final SysUserService sysUserService;
    private final AutomationAgentRunner agentXRunner;
    private final LlmQuotaService quotaService;
    private final RuleServiceProperties properties;

    /**
     * 触发执行（异步）
     *
     * @param automationId 自动化 ID
     * @param triggerType  触发类型：SCHEDULED / MANUAL
     */
    @Async
    public void trigger(Long automationId, String triggerType) {
        log.info("开始执行自动化：id={}, triggerType={}", automationId, triggerType);

        AutomationRunClaimService.ClaimResult claim = claimService.claim(automationId, triggerType);
        switch (claim.status()) {
            case NOT_FOUND -> {
                log.warn("自动化不存在：id={}", automationId);
                return;
            }
            case DISABLED -> {
                log.warn("自动化未启用：id={}", automationId);
                return;
            }
            case EXPIRED -> {
                log.info("自动化已过期，自动暂停：id={}", automationId);
                return;
            }
            case SKIPPED -> {
                log.info("自动化正在执行，跳过本次触发：id={}", automationId);
                return;
            }
            case CLAIMED -> {
            }
        }

        AutomationEntity entity = claim.automation();
        AutomationRunEntity run = claim.run();
        String sessionId = claim.sessionId();

        // 存量数据兜底：归属为空时按初始管理员执行
        String owner = entity.getOwnerId() == null || entity.getOwnerId().isBlank()
                ? properties.getBootstrapAdminAccount() : entity.getOwnerId();

        try {
            SysUserService.UserWithRole creator = sysUserService.findActiveByUsername(owner);
            if (creator == null) {
                throw new IllegalStateException("创建者已停用或不存在");
            }
            // 以创建者身份执行：记忆、技能、会话归属与工具白名单都随之确定
            UserContext.setCurrent(new UserContext.CurrentUser(
                    creator.user().getUsername(), creator.roleCode(), creator.admin()));
            // 每用户自动化并发 + 预算预检；拒绝时本次运行直接标记 FAILED
            LlmQuotaService.Rejection quotaRejection = quotaService.tryStartAutomation(owner);
            if (quotaRejection != null) {
                throw new IllegalStateException(quotaRejection.message());
            }
            AutomationAgentRunner.RunOutcome outcome;
            try {
                outcome = agentXRunner.run(entity, run, sessionId, owner);
            } finally {
                quotaService.releaseAutomation(owner);
                UserContext.clear();
            }

            // 更新 run：wait_for 挂起同样视为本轮成功，后续恢复轮次仍在同一会话内继续
            run.setStatus(AutomationRunClaimService.STATUS_SUCCESS);
            run.setIterations(outcome.iterations());
            run.setFinishedAt(LocalDateTime.now());
            runRepository.save(run);

            // 更新 automation
            entity.setLastRunAt(LocalDateTime.now());
            entity.setLastRunStatus(AutomationRunClaimService.STATUS_SUCCESS);
            automationRepository.save(entity);

            log.info("自动化执行成功：id={}, runId={}, sessionId={}, owner={}, iterations={}, waiting={}",
                    automationId, run.getId(), sessionId, owner, outcome.iterations(), outcome.waiting());
        } catch (Exception e) {
            log.error("自动化执行失败：id={}, runId={}, owner={}", automationId, run.getId(), owner, e);
            run.setStatus(AutomationRunClaimService.STATUS_FAILED);
            run.setFinishedAt(LocalDateTime.now());
            run.setErrorMsg(errorMessage(e));
            runRepository.save(run);

            entity.setLastRunAt(LocalDateTime.now());
            entity.setLastRunStatus(AutomationRunClaimService.STATUS_FAILED);
            automationRepository.save(entity);
        }
    }

    private String errorMessage(Exception e) {
        String message = e.getMessage();
        return message == null || message.isBlank() ? e.getClass().getSimpleName() : message;
    }
}
