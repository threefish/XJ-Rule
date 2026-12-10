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
package cn.xjbpm.rule.api;

import cn.xjbpm.rule.agentx.metrics.AgentXMetricsService;
import cn.xjbpm.rule.security.RequireRole;
import cn.xjbpm.rule.vo.AgentXMetricsVO;
import cn.xjbpm.rule.vo.common.ResultVO;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 智能助手：运行指标。
 * <p>
 * 指标跨用户汇总，仅管理员可读；窗口默认 7 天、上限 90 天。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
@RequireRole(RequireRole.Role.ADMIN)
@RestController
@RequestMapping("/api/agentx/metrics")
@RequiredArgsConstructor
public class AgentXMetricsApi {

    private final AgentXMetricsService metricsService;

    @PostMapping("/summary")
    public ResultVO<AgentXMetricsVO.Summary> summary(
            @RequestBody(required = false) AgentXMetricsVO.SummaryRequest request) {
        return ResultVO.success(metricsService.summary(request == null ? null : request.getDays()));
    }
}
