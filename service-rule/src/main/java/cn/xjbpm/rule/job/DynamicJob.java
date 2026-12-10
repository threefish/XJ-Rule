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
 * 动态定时任务
 * 由Quartz调度，触发规则流执行
 */
package cn.xjbpm.rule.job;

import cn.hutool.core.util.IdUtil;
import cn.xjbpm.rule.common.utils.JsonUtils;
import cn.xjbpm.rule.dto.ExcuteRuleFlow;
import cn.xjbpm.rule.engine.aviator.AviatorContext;
import cn.xjbpm.rule.engine.aviator.AviatorExecutor;
import cn.xjbpm.rule.engine.runtime.RuleFlowExcuteService;
import lombok.AllArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.quartz.DisallowConcurrentExecution;
import org.quartz.Job;
import org.quartz.JobDataMap;
import org.quartz.JobExecutionContext;
import org.springframework.stereotype.Component;

import java.util.Map;

/**
 * DynamicJob服务
 *
 * @author 黄川 huchuc@vip.qq.com
 */
@Slf4j
@Component
@DisallowConcurrentExecution
@AllArgsConstructor
public class DynamicJob implements Job {

    private final RuleFlowExcuteService ruleFlowExcuteService;

    @Override
    public void execute(JobExecutionContext context) {
        JobDataMap jobDataMap = context.getJobDetail().getJobDataMap();
        Long triggerId = jobDataMap.getLong("triggerId");
        String ruleFlowKey = jobDataMap.getString("ruleFlowKey");
        String cronExpression = jobDataMap.getString("cronExpression");
        String requestParams = jobDataMap.getString("requestParams");
        log.info("触发器ID:{} 规则流:{} 调度:{}", triggerId, ruleFlowKey, cronExpression);
        String realRequestParams = AviatorExecutor.evaluateString(AviatorContext.create(requestParams, null));
        ExcuteRuleFlow excuteRuleFlow = new ExcuteRuleFlow();
        excuteRuleFlow.setKey(ruleFlowKey);
        excuteRuleFlow.setRequestId(IdUtil.getSnowflakeNextIdStr());
        excuteRuleFlow.setVariables(JsonUtils.json2Obj(realRequestParams, Map.class));
        excuteRuleFlow.setAsyncExcute(true);
        ruleFlowExcuteService.startFlow(excuteRuleFlow);
    }
}
