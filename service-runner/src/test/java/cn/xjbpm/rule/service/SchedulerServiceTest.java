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

import cn.xjbpm.rule.common.utils.JsonUtils;
import cn.xjbpm.rule.node.enums.TimeUnit;
import cn.xjbpm.rule.node.model.TriggerRule;
import cn.xjbpm.rule.repository.entity.TriggerEntity;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.quartz.CronTrigger;
import org.quartz.JobKey;
import org.quartz.Scheduler;
import org.quartz.Trigger;
import org.quartz.TriggerKey;

import java.util.Date;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * SchedulerServiceTest服务
 *
 * @author 黄川 huchuc@vip.qq.com
 */
class SchedulerServiceTest {

    private final Scheduler scheduler = mock(Scheduler.class);
    private final SchedulerService service = new SchedulerService(scheduler);

    @Test
    void existingTriggerIsRescheduledOnRecovery() throws Exception {
        TriggerKey triggerKey = new TriggerKey("trigger_9_rule_0", "trigger_9_flow_flowA");
        when(scheduler.checkExists(triggerKey)).thenReturn(true);
        when(scheduler.rescheduleJob(any(TriggerKey.class), any(Trigger.class))).thenReturn(new Date());

        service.addScheduledTasks(trigger(9L), List.of("flowA"));

        ArgumentCaptor<Trigger> captor = ArgumentCaptor.forClass(Trigger.class);
        verify(scheduler).rescheduleJob(org.mockito.ArgumentMatchers.eq(triggerKey), captor.capture());
        verify(scheduler, never()).scheduleJob(any(org.quartz.JobDetail.class), any(Trigger.class));
        verify(scheduler, never()).deleteJob(any(JobKey.class));
        assertThat(captor.getValue().getMisfireInstruction()).isEqualTo(CronTrigger.MISFIRE_INSTRUCTION_DO_NOTHING);
    }

    @Test
    void missingTriggerIsScheduledAndStaleJobCleared() throws Exception {
        when(scheduler.checkExists(any(TriggerKey.class))).thenReturn(false);
        when(scheduler.checkExists(any(JobKey.class))).thenReturn(true);

        service.addScheduledTasks(trigger(9L), List.of("flowA"));

        verify(scheduler).deleteJob(new JobKey("trigger_9_rule_0", "trigger_9_flow_flowA"));
        verify(scheduler).scheduleJob(any(org.quartz.JobDetail.class), any(Trigger.class));
        verify(scheduler, never()).rescheduleJob(any(TriggerKey.class), any(Trigger.class));
    }

    private TriggerEntity trigger(Long id) {
        TriggerRule rule = new TriggerRule();
        rule.setUnit(TimeUnit.CRON);
        rule.setCronExpression("0 0 8 * * ?");
        TriggerEntity entity = new TriggerEntity();
        entity.setId(id);
        entity.setContent(JsonUtils.obj2Json(Map.of(
                "triggers", List.of(rule),
                "requestParams", "{}")));
        return entity;
    }
}
