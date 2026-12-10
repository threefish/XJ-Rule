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

/**
 * 触发器资源恢复启动器
 * 应用启动时恢复计划任务与长连接运行时资源
 */
package cn.xjbpm.rule.runner;

import cn.xjbpm.rule.repository.AutomationRepository;
import cn.xjbpm.rule.repository.entity.AutomationEntity;
import cn.xjbpm.rule.service.AutomationScheduleService;
import cn.xjbpm.rule.service.ConnectionRuntimeService;
import cn.xjbpm.rule.service.TriggerService;
import lombok.AllArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.CommandLineRunner;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.List;

/**
 * LoadTriggerRunner服务
 *
 * @author 黄川 huchuc@vip.qq.com
 */
@Service
@Slf4j
@AllArgsConstructor
@Order(100)
public class LoadTriggerRunner implements CommandLineRunner {

    private final TriggerService triggerService;
    private final ConnectionRuntimeService connectionRuntimeService;
    private final AutomationRepository automationRepository;
    private final AutomationScheduleService automationScheduleService;

    @Override
    public void run(String... args) {
        // 恢复计划任务资源
        try {
            triggerService.recoverAllResources();
        } catch (Exception e) {
            log.error("恢复计划任务资源失败", e);
        }

        // 恢复长连接与消息路由
        try {
            connectionRuntimeService.recoverAll();
        } catch (Exception e) {
            log.error("恢复连接资源失败", e);
        }

        // 加载自动化任务
        try {
            log.info("开始加载自动化任务...");
            List<AutomationEntity> automations = automationRepository.findByEnabledTrue();
            for (AutomationEntity automation : automations) {
                if (!isExpired(automation)) {
                    automationScheduleService.schedule(automation);
                } else {
                    // JDBC JobStore 重启不清空，过期任务必须显式卸载
                    automationScheduleService.unschedule(automation.getId());
                    log.info("自动化已过期，跳过加载并卸载调度：id={}", automation.getId());
                }
            }
            log.info("自动化任务加载完成，共加载 {} 个", automations.size());
        } catch (Exception e) {
            log.error("加载自动化任务失败", e);
        }
    }

    private boolean isExpired(AutomationEntity a) {
        return Boolean.TRUE.equals(a.getExpiryEnabled()) && a.getExpiresAt() != null
                && a.getExpiresAt().isBefore(LocalDateTime.now());
    }
}
