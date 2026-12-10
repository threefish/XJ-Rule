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

import cn.xjbpm.rule.security.RequireRole;
import cn.xjbpm.rule.service.DashboardService;
import cn.xjbpm.rule.vo.DashboardVO;
import cn.xjbpm.rule.vo.common.ResultVO;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;

/**
 * Dashboard API 控制器
 *
 * @author qoder
 */
@RequireRole(RequireRole.Role.ADMIN)
@RestController
@RequestMapping("/manage/ruleflow/dashboard")
@RequiredArgsConstructor
public class DashboardApi {

    private final DashboardService dashboardService;

    /**
     * 获取概览统计数据
     */
    @PostMapping("/overview")
    public ResultVO<DashboardVO.OverviewStats> overview() {
        return ResultVO.success(dashboardService.getOverviewStats());
    }

    /**
     * 获取近 N 日执行趋势
     */
    @PostMapping("/trend")
    public ResultVO<List<DashboardVO.TrendItem>> trend(@RequestBody(required = false) Map<String, Object> params) {
        int days = 7;
        if (params != null && params.containsKey("days")) {
            days = ((Number) params.get("days")).intValue();
        }
        return ResultVO.success(dashboardService.getExecutionTrend(days));
    }

    /**
     * 获取规则状态分布
     */
    @PostMapping("/statusDistribution")
    public ResultVO<List<DashboardVO.StatusDistributionItem>> statusDistribution() {
        return ResultVO.success(dashboardService.getStatusDistribution());
    }

    /**
     * 获取最近执行日志
     */
    @PostMapping("/recentLogs")
    public ResultVO<List<DashboardVO.RecentLog>> recentLogs(@RequestBody(required = false) Map<String, Object> params) {
        int limit = 10;
        String status = null;
        if (params != null) {
            if (params.containsKey("limit")) {
                limit = ((Number) params.get("limit")).intValue();
            }
            if (params.containsKey("status")) {
                status = (String) params.get("status");
            }
        }
        return ResultVO.success(dashboardService.getRecentLogs(limit, status));
    }

    /**
     * 获取热门规则 TOP N
     */
    @PostMapping("/topRules")
    public ResultVO<List<DashboardVO.TopRule>> topRules(@RequestBody(required = false) Map<String, Object> params) {
        int limit = 5;
        if (params != null && params.containsKey("limit")) {
            limit = ((Number) params.get("limit")).intValue();
        }
        return ResultVO.success(dashboardService.getTopRules(limit));
    }

    /**
     * 获取系统运行概况
     */
    @PostMapping("/systemSummary")
    public ResultVO<DashboardVO.SystemSummary> systemSummary() {
        return ResultVO.success(dashboardService.getSystemSummary());
    }

    /**
     * 获取触发方式分布
     */
    @PostMapping("/triggerModeDistribution")
    public ResultVO<List<DashboardVO.TriggerModeItem>> triggerModeDistribution() {
        return ResultVO.success(dashboardService.getTriggerModeDistribution());
    }

    /**
     * 获取失败规则 TOP N
     */
    @PostMapping("/topFailedRules")
    public ResultVO<List<DashboardVO.TopRule>> topFailedRules(@RequestBody(required = false) Map<String, Object> params) {
        int limit = 5;
        if (params != null && params.containsKey("limit")) {
            limit = ((Number) params.get("limit")).intValue();
        }
        return ResultVO.success(dashboardService.getTopFailedRules(limit));
    }
}
