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

package cn.xjbpm.rule.vo;

import cn.xjbpm.rule.common.utils.TimeFormatUtil;
import cn.xjbpm.rule.dto.RuleFlowStatus;
import cn.xjbpm.rule.repository.entity.ExcuteLogEntity;
import cn.xjbpm.rule.repository.entity.RuleFlowEntity;
import cn.xjbpm.rule.constant.TimeFormats;
import com.fasterxml.jackson.annotation.JsonFormat;
import lombok.Data;

import java.time.LocalDateTime;
import java.util.List;

/**
 * Dashboard 视图对象
 *
 * @author qoder
 */
public class DashboardVO {

    /**
     * 概览统计数据
     */
    @Data
    public static class OverviewStats {
        /** 规则总数 */
        private Long totalRules;
        /** 已部署规则数 */
        private Long deployedRules;
        /** 今日执行次数 */
        private Long todayExecutions;
        /** 今日成功次数 */
        private Long todaySuccessCount;
        /** 执行成功率(百分比) */
        private Double successRate;
        /** 昨日执行次数 */
        private Long yesterdayExecutions;
        /** 昨日执行成功率(百分比) */
        private Double yesterdaySuccessRate;
    }

    /**
     * 执行趋势 - 单日数据
     */
    @Data
    public static class TrendItem {
        /** 日期 (MM-dd) */
        private String date;
        /** 执行总数 */
        private Long executions;
        /** 失败数 */
        private Long failed;
        /** 成功率(百分比) */
        private Double successRate;
    }

    /**
     * 规则状态分布 - 单项
     */
    @Data
    public static class StatusDistributionItem {
        /** 状态 */
        private String status;
        /** 状态标签 */
        private String label;
        /** 数量 */
        private Long count;
    }

    /**
     * 最近执行记录
     */
    @Data
    public static class RecentLog {
        @JsonFormat(shape = JsonFormat.Shape.STRING)
        private Long id;
        /** 规则名称 */
        private String ruleName;
        /** 规则编码 */
        private String ruleKey;
        /** 执行状态 */
        private RuleFlowStatus status;
        /** 执行时间 */
        @JsonFormat(pattern = TimeFormats.DATE_TIME_PATTERN, timezone = TimeFormats.ZONE_GMT8)
        private LocalDateTime time;
        /** 耗时(毫秒) */
        private Long timeConsuming;
        /** 耗时(格式化) */
        private String timeConsumingStr;

        public static RecentLog create(ExcuteLogEntity entity, String ruleName) {
            RecentLog log = new RecentLog();
            log.setId(entity.getId());
            log.setRuleName(ruleName);
            log.setRuleKey(entity.getRuleFlowKey());
            log.setStatus(entity.getStatus());
            log.setTime(entity.getCreateTime());
            log.setTimeConsuming(entity.getTimeConsuming());
            log.setTimeConsumingStr(TimeFormatUtil.formatMs(entity.getTimeConsuming()));
            return log;
        }
    }

    /**
     * 热门规则
     */
    @Data
    public static class TopRule {
        /** 规则名称 */
        private String name;
        /** 规则编码 */
        private String key;
        /** 执行次数 */
        private Long executions;
        /** 失败次数 */
        private Long failCount;
        /** 平均耗时(毫秒) */
        private Long avgTimeConsuming;
        /** 平均耗时(格式化) */
        private String avgTimeStr;
    }

    /**
     * 系统运行概况
     */
    @Data
    public static class SystemSummary {
        /** 服务状态 */
        private String serviceStatus;
        /** 平均响应时间(毫秒) */
        private Long avgResponseTime;
        /** 平均响应时间(格式化) */
        private String avgResponseTimeStr;
        /** 最近部署时间描述 */
        private String lastDeployTimeStr;
        /** 连续运行天数 */
        private Long uptimeDays;
        /** 今日总执行次数 */
        private Long todayTotalExecutions;
    }

    /**
     * 触发方式分布 - 单项
     */
    @Data
    public static class TriggerModeItem {
        /** 触发方式枚举名 */
        private String mode;
        /** 显示标签 */
        private String label;
        /** 规则数量 */
        private Long count;
    }
}
