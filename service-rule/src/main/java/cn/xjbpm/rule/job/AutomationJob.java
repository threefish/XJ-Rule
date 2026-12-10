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

package cn.xjbpm.rule.job;

import cn.xjbpm.rule.service.AutomationExecuteService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.quartz.DisallowConcurrentExecution;
import org.quartz.Job;
import org.quartz.JobExecutionContext;
import org.springframework.stereotype.Component;

/**
 * 自动化任务 Job
 *
 * @author 黄川 huchuc@vip.qq.com
 */
@Component
@DisallowConcurrentExecution
@RequiredArgsConstructor
@Slf4j
public class AutomationJob implements Job {

    private final AutomationExecuteService executeService;

    @Override
    public void execute(JobExecutionContext context) {
        Long automationId = context.getJobDetail().getJobDataMap().getLong("automationId");
        log.info("自动化任务触发：id={}", automationId);
        executeService.trigger(automationId, "SCHEDULED");
    }
}
