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

import cn.xjbpm.rule.job.AutomationJob;
import cn.xjbpm.rule.repository.entity.AutomationEntity;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.quartz.*;
import org.springframework.stereotype.Service;

import java.util.Arrays;
import java.util.TimeZone;
import java.util.stream.Collectors;

/**
 * 自动化任务调度服务
 *
 * @author 黄川 huchuc@vip.qq.com
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class AutomationScheduleService {

    private final Scheduler scheduler;

    /**
     * 结构化配置 → Quartz cron 表达式
     */
    public String buildCron(AutomationEntity entity) {
        String[] parts = entity.getScheduleTime().split(":");
        String mm = parts[1];
        String HH = parts[0];
        return switch (entity.getScheduleType()) {
            case "DAILY" -> "0 " + mm + " " + HH + " * * ?";
            case "WEEKLY" -> "0 " + mm + " " + HH + " ? * " + buildWeekDays(entity.getWeekDays());
            case "MONTHLY" -> "0 " + mm + " " + HH + " " + entity.getDayOfMonth() + " * ?";
            case "CUSTOM" -> entity.getCronExpression();
            default -> throw new IllegalArgumentException("未知调度类型：" + entity.getScheduleType());
        };
    }

    /**
     * UI 周几(1=Mon..7=Sun) → Quartz(1=Sun,2=Mon..7=Sat)：ui%7+1
     */
    private String buildWeekDays(String weekDays) {
        return Arrays.stream(weekDays.split(","))
                .map(s -> String.valueOf(Integer.parseInt(s.trim()) % 7 + 1))
                .collect(Collectors.joining(","));
    }

    /**
     * 注册/更新触发器
     */
    public void schedule(AutomationEntity entity) {
        String jobId = "AUTO_JOB_" + entity.getId();
        String groupName = "AUTOMATION";
        try {
            JobKey jobKey = new JobKey(jobId, groupName);
            TriggerKey triggerKey = new TriggerKey("AUTO_TRIGGER_" + entity.getId(), groupName);
            JobDetail jobDetail = JobBuilder.newJob(AutomationJob.class)
                    .withIdentity(jobId, groupName)
                    .usingJobData("automationId", entity.getId())
                    .build();
            CronTrigger trigger = TriggerBuilder.newTrigger()
                    .withIdentity(triggerKey)
                    .withSchedule(CronScheduleBuilder.cronSchedule(entity.getCronExpression())
                            .inTimeZone(TimeZone.getTimeZone(entity.getTimeZone()))
                            .withMisfireHandlingInstructionDoNothing())
                    .build();
            // 已有触发器时原地替换，避免删除重建期间其他集群实例取不到调度
            if (scheduler.checkExists(triggerKey) && scheduler.rescheduleJob(triggerKey, trigger) != null) {
                log.info("自动化调度更新成功：id={}, cron={}, timeZone={}", entity.getId(), entity.getCronExpression(), entity.getTimeZone());
                return;
            }
            try {
                if (scheduler.checkExists(jobKey)) {
                    scheduler.deleteJob(jobKey);
                }
                scheduler.scheduleJob(jobDetail, trigger);
            } catch (ObjectAlreadyExistsException e) {
                // 多实例同时启动时的竞争：另一实例已注册，改为替换触发器
                if (scheduler.rescheduleJob(triggerKey, trigger) == null) {
                    throw e;
                }
            }
            log.info("自动化调度注册成功：id={}, cron={}, timeZone={}", entity.getId(), entity.getCronExpression(), entity.getTimeZone());
        } catch (SchedulerException e) {
            log.error("自动化调度注册失败：id={}", entity.getId(), e);
            throw new RuntimeException("调度注册失败", e);
        }
    }

    /**
     * 卸载触发器
     */
    public void unschedule(Long automationId) {
        String jobId = "AUTO_JOB_" + automationId;
        String groupName = "AUTOMATION";
        try {
            scheduler.deleteJob(new JobKey(jobId, groupName));
            log.info("自动化调度卸载成功：id={}", automationId);
        } catch (SchedulerException e) {
            log.error("自动化调度卸载失败：id={}", automationId, e);
        }
    }

    /**
     * 获取下次触发时间
     */
    public java.time.LocalDateTime getNextFireTime(Long automationId) {
        String jobId = "AUTO_JOB_" + automationId;
        String groupName = "AUTOMATION";
        try {
            TriggerKey triggerKey = new TriggerKey("AUTO_TRIGGER_" + automationId, groupName);
            Trigger trigger = scheduler.getTrigger(triggerKey);
            if (trigger != null && trigger.getNextFireTime() != null) {
                return java.time.LocalDateTime.ofInstant(
                        trigger.getNextFireTime().toInstant(),
                        java.time.ZoneId.systemDefault());
            }
        } catch (SchedulerException e) {
            log.error("获取下次触发时间失败：id={}", automationId, e);
        }
        return null;
    }
}
