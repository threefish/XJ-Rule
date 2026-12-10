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
 * 定时任务调度服务
 * 管理SCHEDULED类型触发器的Quartz定时任务
 */
package cn.xjbpm.rule.service;

import cn.xjbpm.rule.common.utils.JsonUtils;
import cn.xjbpm.rule.job.DynamicJob;
import cn.xjbpm.rule.node.model.TriggerRule;
import cn.xjbpm.rule.repository.entity.TriggerEntity;
import cn.xjbpm.rule.utils.RuleParserUtil;
import lombok.AllArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.quartz.*;
import org.quartz.impl.matchers.GroupMatcher;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * SchedulerService服务
 * <p>
 * Quartz 使用 JDBC JobStore 集群模式，任务与触发状态可跨实例共享。
 * 单实例限定来自会话/SSE 运行态与插件执行等进程内状态，而非调度存储（见 SECURITY_CHECKLIST.md）。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
@Service
@Slf4j
@AllArgsConstructor
public class SchedulerService {

    private final Scheduler scheduler;

    /**
     * 为指定触发器的所有绑定流程创建定时任务
     *
     * @param trigger      触发器实体（type=SCHEDULED）
     * @param ruleFlowKeys 绑定的规则流标识列表
     */
    public void addScheduledTasks(TriggerEntity trigger, List<String> ruleFlowKeys) {
        if (ruleFlowKeys == null || ruleFlowKeys.isEmpty()) {
            return;
        }
        ScheduledTriggerConfig config = parseConfig(trigger.getContent());
        if (config == null || config.triggers == null || config.triggers.isEmpty()) {
            log.warn("触发器配置为空或无有效定时规则: triggerId={}", trigger.getId());
            return;
        }

        for (String ruleFlowKey : ruleFlowKeys) {
            for (int i = 0; i < config.triggers.size(); i++) {
                TriggerRule rule = config.triggers.get(i);
                try {
                    String cronExpression = RuleParserUtil.generateCronExpression(rule);
                    if (!CronExpression.isValidExpression(cronExpression)) {
                        log.error("Cron表达式无效，跳过: triggerId={}, ruleFlowKey={}, cron={}", trigger.getId(), ruleFlowKey, cronExpression);
                        continue;
                    }
                    scheduleJob(trigger.getId(), ruleFlowKey, i, cronExpression, config.requestParams);
                } catch (Exception e) {
                    log.error("调度任务失败: triggerId={}, ruleFlowKey={}", trigger.getId(), ruleFlowKey, e);
                }
            }
        }
    }

    /**
     * 清除指定规则流的所有定时任务
     * 当规则流被禁用或删除时调用
     */
    public void clearScheduledTasksByFlow(String ruleFlowKey) {
        try {
            List<String> groups = scheduler.getJobGroupNames();
            for (String group : groups) {
                if (group.endsWith("_flow_" + ruleFlowKey)) {
                    Set<JobKey> jobKeys = scheduler.getJobKeys(GroupMatcher.jobGroupEquals(group));
                    if (jobKeys != null && !jobKeys.isEmpty()) {
                        scheduler.deleteJobs(new ArrayList<>(jobKeys));
                        log.info("已清除 ruleFlowKey=[{}] 下的 {} 个定时任务", ruleFlowKey, jobKeys.size());
                    }
                }
            }
        } catch (SchedulerException e) {
            log.error("清除定时任务失败 ruleFlowKey={}", ruleFlowKey, e);
        }
    }

    /**
     * 清除指定触发器的所有定时任务
     * 当触发器被禁用或删除时调用
     */
    public void clearScheduledTasksByTrigger(Long triggerId) {
        try {
            List<String> groups = scheduler.getJobGroupNames();
            for (String group : groups) {
                if (group.startsWith("trigger_" + triggerId + "_")) {
                    Set<JobKey> jobKeys = scheduler.getJobKeys(GroupMatcher.jobGroupEquals(group));
                    if (jobKeys != null && !jobKeys.isEmpty()) {
                        scheduler.deleteJobs(new ArrayList<>(jobKeys));
                        log.info("已清除 triggerId=[{}] 下的 {} 个定时任务", triggerId, jobKeys.size());
                    }
                }
            }
        } catch (SchedulerException e) {
            log.error("清除定时任务失败 triggerId={}", triggerId, e);
        }
    }

    /**
     * 刷新定时任务（先清除旧任务，再创建新任务）
     *
     * @param trigger      触发器实体
     * @param oldFlowKeys  旧的绑定流程列表
     * @param newFlowKeys  新的绑定流程列表
     */
    public void refreshScheduledTasks(TriggerEntity trigger, List<String> oldFlowKeys, List<String> newFlowKeys) {
        log.info("刷新定时任务: triggerId={}, 旧绑定数={}, 新绑定数={}", trigger.getId(), oldFlowKeys.size(), newFlowKeys.size());
        clearScheduledTasksByTrigger(trigger.getId());
        addScheduledTasks(trigger, newFlowKeys);
    }

    private void scheduleJob(Long triggerId, String ruleFlowKey, int ruleIndex, String cronExpression, String requestParams) throws SchedulerException {
        String groupName = "trigger_" + triggerId + "_flow_" + ruleFlowKey;
        String jobId = "trigger_" + triggerId + "_rule_" + ruleIndex;
        JobKey jobKey = new JobKey(jobId, groupName);
        TriggerKey triggerKey = new TriggerKey(jobId, groupName);

        JobDetail jobDetail = JobBuilder.newJob(DynamicJob.class)
                .withIdentity(jobKey)
                .usingJobData("triggerId", triggerId)
                .usingJobData("ruleFlowKey", ruleFlowKey)
                .usingJobData("cronExpression", cronExpression)
                .usingJobData("requestParams", requestParams != null ? requestParams : "")
                .build();

        CronTrigger trigger = TriggerBuilder.newTrigger()
                .withIdentity(triggerKey)
                .withSchedule(CronScheduleBuilder.cronSchedule(cronExpression)
                        .withMisfireHandlingInstructionDoNothing())
                .build();

        // JDBC JobStore 下重启后任务仍在，已存在时原地更新，避免 ObjectAlreadyExistsException
        try {
            if (scheduler.checkExists(triggerKey) && scheduler.rescheduleJob(triggerKey, trigger) != null) {
                log.info("成功更新定时任务: triggerId={}, ruleFlowKey={}, group={}, cron={}", triggerId, ruleFlowKey, groupName, cronExpression);
                return;
            }
            if (scheduler.checkExists(jobKey)) {
                scheduler.deleteJob(jobKey);
            }
            scheduler.scheduleJob(jobDetail, trigger);
        } catch (ObjectAlreadyExistsException e) {
            // 多实例同时启动时的竞争：另一实例已注册，改为替换触发器
            scheduler.rescheduleJob(triggerKey, trigger);
        }
        log.info("成功添加定时任务: triggerId={}, ruleFlowKey={}, group={}, cron={}", triggerId, ruleFlowKey, groupName, cronExpression);
    }

    private ScheduledTriggerConfig parseConfig(String configJson) {
        try {
            Map<String, Object> map = JsonUtils.json2Obj(configJson, Map.class);
            ScheduledTriggerConfig config = new ScheduledTriggerConfig();
            Object triggersObj = map.get("triggers");
            if (triggersObj instanceof List<?> list) {
                config.triggers = JsonUtils.convertValueToList(list, TriggerRule.class);
            }
            config.requestParams = (String) map.get("requestParams");
            return config;
        } catch (Exception e) {
            log.error("解析定时触发器配置失败: {}", e.getMessage());
            return null;
        }
    }

    private static class ScheduledTriggerConfig {
        List<TriggerRule> triggers;
        String requestParams;
    }
}
