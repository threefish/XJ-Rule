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

import cn.xjbpm.rule.agentx.analytics.AgentXAnalyticsService;
import cn.xjbpm.rule.agentx.analytics.AgentXDispatchAnalyticsService;
import cn.xjbpm.rule.security.RequireRole;
import cn.xjbpm.rule.vo.AgentXAnalyticsVO;
import cn.xjbpm.rule.vo.AgentXDispatchAnalyticsVO;
import cn.xjbpm.rule.vo.common.ResultVO;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 智能助手：使用分析与调度分析。
 * <p>
 * 跨用户汇总，仅管理员可读；窗口默认 7 天、上限 90 天。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
@RequireRole(RequireRole.Role.ADMIN)
@RestController
@RequestMapping("/api/agentx/analytics")
@RequiredArgsConstructor
public class AgentXAnalyticsApi {

    private final AgentXAnalyticsService analyticsService;

    private final AgentXDispatchAnalyticsService dispatchAnalyticsService;

    @PostMapping("/summary")
    public ResultVO<AgentXAnalyticsVO> summary(@RequestBody(required = false) AgentXAnalyticsVO.WindowRequest request) {
        return ResultVO.success(analyticsService.summary(request == null ? null : request.getDays()));
    }

    @PostMapping("/tool-calls")
    public ResultVO<AgentXAnalyticsVO.ToolCallPage> toolCalls(
            @RequestBody(required = false) AgentXAnalyticsVO.ToolCallQuery request) {
        AgentXAnalyticsVO.ToolCallQuery query = request == null
                ? new AgentXAnalyticsVO.ToolCallQuery() : request;
        return ResultVO.success(analyticsService.toolCalls(query.getDays(), query.getToolName(),
                query.getState(), query.getSource(), query.getSessionId(), query.getFailedOnly(),
                query.getPage(), query.getPageSize()));
    }

    @PostMapping("/dispatch/summary")
    public ResultVO<AgentXDispatchAnalyticsVO.Summary> dispatchSummary(
            @RequestBody(required = false) AgentXAnalyticsVO.WindowRequest request) {
        return ResultVO.success(
                dispatchAnalyticsService.summary(request == null ? null : request.getDays()));
    }

    @PostMapping("/dispatch/runs")
    public ResultVO<AgentXDispatchAnalyticsVO.RunPage> dispatchRuns(
            @RequestBody(required = false) AgentXDispatchAnalyticsVO.DispatchQuery request) {
        AgentXDispatchAnalyticsVO.DispatchQuery query = request == null
                ? new AgentXDispatchAnalyticsVO.DispatchQuery() : request;
        return ResultVO.success(dispatchAnalyticsService.runs(query.getDays(), query.getMainAgentId(),
                query.getAgentKey(), query.getOutcome(), query.getSessionId(), query.getLinkStatus(),
                query.getPage(), query.getPageSize()));
    }
}