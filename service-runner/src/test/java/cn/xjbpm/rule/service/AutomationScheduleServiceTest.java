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

import cn.xjbpm.rule.repository.entity.AutomationEntity;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.quartz.CronTrigger;
import org.quartz.JobKey;
import org.quartz.Scheduler;
import org.quartz.Trigger;
import org.quartz.TriggerKey;

import java.util.Date;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * AutomationScheduleServiceTest服务
 *
 * @author 黄川 huchuc@vip.qq.com
 */
class AutomationScheduleServiceTest {

    private final Scheduler scheduler = mock(Scheduler.class);
    private final AutomationScheduleService service = new AutomationScheduleService(scheduler);

    @Test
    void existingTriggerIsRescheduledInPlace() throws Exception {
        AutomationEntity entity = automation(7L, "0 0 8 * * ?");
        TriggerKey triggerKey = new TriggerKey("AUTO_TRIGGER_7", "AUTOMATION");
        when(scheduler.checkExists(triggerKey)).thenReturn(true);
        when(scheduler.rescheduleJob(any(TriggerKey.class), any(Trigger.class))).thenReturn(new Date());

        service.schedule(entity);

        ArgumentCaptor<Trigger> triggerCaptor = ArgumentCaptor.forClass(Trigger.class);
        verify(scheduler).rescheduleJob(org.mockito.ArgumentMatchers.eq(triggerKey), triggerCaptor.capture());
        verify(scheduler, never()).deleteJob(any(JobKey.class));
        verify(scheduler, never()).scheduleJob(any(org.quartz.JobDetail.class), any(Trigger.class));

        Trigger trigger = triggerCaptor.getValue();
        assertThat(trigger).isInstanceOf(CronTrigger.class);
        CronTrigger cronTrigger = (CronTrigger) trigger;
        assertThat(cronTrigger.getCronExpression()).isEqualTo("0 0 8 * * ?");
        assertThat(cronTrigger.getMisfireInstruction()).isEqualTo(CronTrigger.MISFIRE_INSTRUCTION_DO_NOTHING);
        assertThat(cronTrigger.getTimeZone().getID()).isEqualTo("Asia/Shanghai");
        assertThat(cronTrigger.getKey()).isEqualTo(triggerKey);
    }

    @Test
    void missingTriggerSchedulesNewJob() throws Exception {
        AutomationEntity entity = automation(7L, "0 0 8 * * ?");
        when(scheduler.checkExists(any(TriggerKey.class))).thenReturn(false);
        when(scheduler.checkExists(any(JobKey.class))).thenReturn(false);

        service.schedule(entity);

        ArgumentCaptor<Trigger> triggerCaptor = ArgumentCaptor.forClass(Trigger.class);
        verify(scheduler).scheduleJob(any(org.quartz.JobDetail.class), triggerCaptor.capture());
        verify(scheduler, never()).deleteJob(any(JobKey.class));
        verify(scheduler, never()).rescheduleJob(any(TriggerKey.class), any(Trigger.class));
        assertThat(triggerCaptor.getValue().getKey().getName()).isEqualTo("AUTO_TRIGGER_7");
    }

    @Test
    void missingTriggerWithOrphanJobReplacesJob() throws Exception {
        AutomationEntity entity = automation(7L, "0 0 8 * * ?");
        when(scheduler.checkExists(any(TriggerKey.class))).thenReturn(false);
        when(scheduler.checkExists(any(JobKey.class))).thenReturn(true);

        service.schedule(entity);

        verify(scheduler).deleteJob(new JobKey("AUTO_JOB_7", "AUTOMATION"));
        verify(scheduler).scheduleJob(any(org.quartz.JobDetail.class), any(Trigger.class));
    }

    @Test
    void vanishedTriggerFallsBackToReschedule() throws Exception {
        AutomationEntity entity = automation(7L, "0 15 9 * * ?");
        when(scheduler.checkExists(any(TriggerKey.class))).thenReturn(true);
        when(scheduler.rescheduleJob(any(TriggerKey.class), any(Trigger.class))).thenReturn(null);
        when(scheduler.checkExists(any(JobKey.class))).thenReturn(true);

        service.schedule(entity);

        verify(scheduler).deleteJob(new JobKey("AUTO_JOB_7", "AUTOMATION"));
        verify(scheduler).scheduleJob(any(org.quartz.JobDetail.class), any(Trigger.class));
    }

    @Test
    void scheduleFailureIsWrapped() throws Exception {
        AutomationEntity entity = automation(7L, "0 0 8 * * ?");
        when(scheduler.checkExists(any(TriggerKey.class))).thenReturn(false);
        when(scheduler.checkExists(any(JobKey.class))).thenReturn(false);
        when(scheduler.scheduleJob(any(org.quartz.JobDetail.class), any(Trigger.class)))
                .thenThrow(new org.quartz.SchedulerException("db down"));

        org.assertj.core.api.Assertions.assertThatThrownBy(() -> service.schedule(entity))
                .isInstanceOf(RuntimeException.class)
                .hasMessage("调度注册失败")
                .hasCauseInstanceOf(org.quartz.SchedulerException.class);
    }

    private AutomationEntity automation(Long id, String cron) {
        AutomationEntity entity = new AutomationEntity();
        entity.setId(id);
        entity.setCronExpression(cron);
        entity.setTimeZone("Asia/Shanghai");
        return entity;
    }
}
