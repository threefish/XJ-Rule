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

import cn.xjbpm.rule.common.utils.TimeFormatUtil;
import cn.xjbpm.rule.node.enums.TriggerMode;
import cn.xjbpm.rule.repository.ExcuteLogRepository;
import cn.xjbpm.rule.repository.RuleFlowRepository;
import cn.xjbpm.rule.repository.entity.ExcuteLogEntity;
import cn.xjbpm.rule.repository.entity.RuleFlowEntity;
import cn.xjbpm.rule.vo.DashboardVO;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.stream.Collectors;

/**
 * Dashboard 业务服务
 *
 * @author qoder
 */
@Service
public class DashboardService {

    private final RuleFlowRepository ruleFlowRepository;
    private final ExcuteLogRepository excuteLogRepository;
    private final LocalDateTime serviceStartTime;

    private static final DateTimeFormatter DATE_FORMATTER = DateTimeFormatter.ofPattern("MM-dd");

    public DashboardService(RuleFlowRepository ruleFlowRepository, ExcuteLogRepository excuteLogRepository) {
        this.ruleFlowRepository = ruleFlowRepository;
        this.excuteLogRepository = excuteLogRepository;
        this.serviceStartTime = LocalDateTime.now();
    }

    /**
     * 获取概览统计数据
     */
    public DashboardVO.OverviewStats getOverviewStats() {
        DashboardVO.OverviewStats stats = new DashboardVO.OverviewStats();

        // 规则总数
        stats.setTotalRules(ruleFlowRepository.count());

        // 已部署规则数
        stats.setDeployedRules(ruleFlowRepository.countByStatus().stream()
                .filter(row -> row[0] == cn.xjbpm.rule.repository.enums.RuleFlowStatus.DEPLOYED)
                .mapToLong(row -> (Long) row[1])
                .sum());

        // 今日执行统计
        LocalDateTime todayStart = LocalDate.now().atStartOfDay();
        LocalDateTime todayEnd = todayStart.plusDays(1);

        Long todayTotal = excuteLogRepository.countByTimeRange(todayStart, todayEnd);
        Long todaySuccess = excuteLogRepository.countByTimeRangeAndStatus(todayStart, todayEnd, cn.xjbpm.rule.dto.RuleFlowStatus.COMPLETED);

        stats.setTodayExecutions(todayTotal);
        stats.setTodaySuccessCount(todaySuccess);
        stats.setSuccessRate(todayTotal > 0 ? Math.round(todaySuccess * 10000.0 / todayTotal) / 100.0 : 0.0);

        // 昨日执行统计（用于趋势对比）
        LocalDateTime yesterdayStart = todayStart.minusDays(1);
        Long yesterdayTotal = excuteLogRepository.countByTimeRange(yesterdayStart, todayStart);
        Long yesterdaySuccess = excuteLogRepository.countByTimeRangeAndStatus(yesterdayStart, todayStart, cn.xjbpm.rule.dto.RuleFlowStatus.COMPLETED);

        stats.setYesterdayExecutions(yesterdayTotal);
        stats.setYesterdaySuccessRate(yesterdayTotal > 0 ? Math.round(yesterdaySuccess * 10000.0 / yesterdayTotal) / 100.0 : 0.0);

        return stats;
    }

    /**
     * 获取近 N 日执行趋势
     */
    public List<DashboardVO.TrendItem> getExecutionTrend(int days) {
        LocalDateTime endTime = LocalDate.now().plusDays(1).atStartOfDay();
        LocalDateTime startTime = endTime.minusDays(days);

        // 分别查询每日总数和每日失败数
        List<Object[]> totalData = excuteLogRepository.countDailyTotal(startTime, endTime);
        List<Object[]> failedData = excuteLogRepository.countDailyByStatus(startTime, endTime, cn.xjbpm.rule.dto.RuleFlowStatus.FAILED);

        // 转换为 Map 方便查找
        Map<String, Long> totalMap = totalData.stream()
                .collect(Collectors.toMap(row -> row[0].toString(), row -> ((Number) row[1]).longValue()));
        Map<String, Long> failedMap = failedData.stream()
                .collect(Collectors.toMap(row -> row[0].toString(), row -> ((Number) row[1]).longValue()));

        // 生成完整的日期序列（包含无数据的日期）
        List<DashboardVO.TrendItem> result = new ArrayList<>();
        for (int i = days - 1; i >= 0; i--) {
            LocalDate date = LocalDate.now().minusDays(i);
            String dateKey = date.format(DateTimeFormatter.ISO_LOCAL_DATE);
            DashboardVO.TrendItem item = new DashboardVO.TrendItem();
            item.setDate(date.format(DATE_FORMATTER));
            item.setExecutions(totalMap.getOrDefault(dateKey, 0L));
            item.setFailed(failedMap.getOrDefault(dateKey, 0L));
            long successCount = item.getExecutions() - item.getFailed();
            item.setSuccessRate(item.getExecutions() > 0
                    ? Math.round(successCount * 10000.0 / item.getExecutions()) / 100.0
                    : 0.0);
            result.add(item);
        }

        return result;
    }

    /**
     * 获取规则状态分布
     */
    public List<DashboardVO.StatusDistributionItem> getStatusDistribution() {
        List<Object[]> rawData = ruleFlowRepository.countByStatus();

        Map<cn.xjbpm.rule.repository.enums.RuleFlowStatus, Long> statusCountMap = new HashMap<>();
        for (Object[] row : rawData) {
            statusCountMap.put((cn.xjbpm.rule.repository.enums.RuleFlowStatus) row[0], ((Number) row[1]).longValue());
        }

        List<DashboardVO.StatusDistributionItem> result = new ArrayList<>();
        for (cn.xjbpm.rule.repository.enums.RuleFlowStatus status : cn.xjbpm.rule.repository.enums.RuleFlowStatus.values()) {
            DashboardVO.StatusDistributionItem item = new DashboardVO.StatusDistributionItem();
            item.setStatus(status.name());
            item.setLabel(getStatusLabel(status));
            item.setCount(statusCountMap.getOrDefault(status, 0L));
            result.add(item);
        }

        return result;
    }

    /**
     * 获取最近执行日志
     */
    public List<DashboardVO.RecentLog> getRecentLogs(int limit, String status) {
        List<ExcuteLogEntity> logs;
        if (status != null && !status.isBlank()) {
            try {
                cn.xjbpm.rule.dto.RuleFlowStatus statusEnum = cn.xjbpm.rule.dto.RuleFlowStatus.valueOf(status.toUpperCase());
                logs = excuteLogRepository.findRecentLogsByStatus(statusEnum, PageRequest.of(0, limit));
            } catch (IllegalArgumentException e) {
                logs = excuteLogRepository.findRecentLogs(PageRequest.of(0, limit));
            }
        } else {
            logs = excuteLogRepository.findRecentLogs(PageRequest.of(0, limit));
        }

        // 批量查询规则名称
        Set<String> ruleKeys = logs.stream().map(ExcuteLogEntity::getRuleFlowKey).collect(Collectors.toSet());
        Map<String, String> ruleNameMap = getRuleNameMap(ruleKeys);

        return logs.stream()
                .map(log -> DashboardVO.RecentLog.create(log, ruleNameMap.getOrDefault(log.getRuleFlowKey(), log.getRuleFlowKey())))
                .collect(Collectors.toList());
    }

    /**
     * 获取热门规则 TOP N
     */
    public List<DashboardVO.TopRule> getTopRules(int limit) {
        LocalDateTime todayStart = LocalDate.now().atStartOfDay();
        LocalDateTime todayEnd = todayStart.plusDays(1);

        List<Object[]> rawData = excuteLogRepository.countExecutionsByRuleKey(todayStart, todayEnd);

        // 批量查询规则名称
        Set<String> ruleKeys = rawData.stream()
                .map(row -> (String) row[0])
                .limit(limit)
                .collect(Collectors.toSet());
        Map<String, String> ruleNameMap = getRuleNameMap(ruleKeys);

        return rawData.stream()
                .limit(limit)
                .map(row -> {
                    DashboardVO.TopRule topRule = new DashboardVO.TopRule();
                    String key = (String) row[0];
                    topRule.setKey(key);
                    topRule.setName(ruleNameMap.getOrDefault(key, key));
                    topRule.setExecutions(((Number) row[1]).longValue());
                    Long avgTime = ((Number) row[2]).longValue();
                    topRule.setAvgTimeConsuming(avgTime);
                    topRule.setAvgTimeStr(TimeFormatUtil.formatMs(avgTime));
                    topRule.setFailCount(((Number) row[3]).longValue());
                    return topRule;
                })
                .collect(Collectors.toList());
    }

    /**
     * 获取系统运行概况
     */
    public DashboardVO.SystemSummary getSystemSummary() {
        DashboardVO.SystemSummary summary = new DashboardVO.SystemSummary();
        summary.setServiceStatus("NORMAL");

        LocalDateTime todayStart = LocalDate.now().atStartOfDay();
        LocalDateTime todayEnd = todayStart.plusDays(1);

        List<Object[]> stats = excuteLogRepository.countAndAvgTimeByTimeRange(todayStart, todayEnd);
        if (!stats.isEmpty() && stats.get(0)[0] != null) {
            Long count = ((Number) stats.get(0)[0]).longValue();
            Double avgTime = stats.get(0)[1] != null ? ((Number) stats.get(0)[1]).doubleValue() : 0.0;
            summary.setTodayTotalExecutions(count);
            summary.setAvgResponseTime(Math.round(avgTime));
            summary.setAvgResponseTimeStr(TimeFormatUtil.formatMs(Math.round(avgTime)));
        } else {
            summary.setTodayTotalExecutions(0L);
            summary.setAvgResponseTime(0L);
            summary.setAvgResponseTimeStr("0ms");
        }

        ruleFlowRepository.findLatestUpdateTime().ifPresentOrElse(
                lastUpdate -> summary.setLastDeployTimeStr(formatRelativeTime(lastUpdate)),
                () -> summary.setLastDeployTimeStr("暂无部署")
        );

        summary.setUptimeDays(Duration.between(serviceStartTime, LocalDateTime.now()).toDays() + 1);

        return summary;
    }

    /**
     * 获取触发方式分布
     */
    public List<DashboardVO.TriggerModeItem> getTriggerModeDistribution() {
        List<Object[]> rawData = ruleFlowRepository.countByTriggerMode();

        Map<TriggerMode, Long> modeCountMap = new HashMap<>();
        for (Object[] row : rawData) {
            if (row[0] != null) {
                modeCountMap.put((TriggerMode) row[0], ((Number) row[1]).longValue());
            }
        }

        List<DashboardVO.TriggerModeItem> result = new ArrayList<>();
        for (TriggerMode mode : TriggerMode.values()) {
            DashboardVO.TriggerModeItem item = new DashboardVO.TriggerModeItem();
            item.setMode(mode.name());
            item.setLabel(getTriggerModeLabel(mode));
            item.setCount(modeCountMap.getOrDefault(mode, 0L));
            result.add(item);
        }
        return result;
    }

    /**
     * 获取失败规则 TOP N
     */
    public List<DashboardVO.TopRule> getTopFailedRules(int limit) {
        LocalDateTime todayStart = LocalDate.now().atStartOfDay();
        LocalDateTime todayEnd = todayStart.plusDays(1);

        List<Object[]> rawData = excuteLogRepository.countFailedByRuleKey(todayStart, todayEnd, cn.xjbpm.rule.dto.RuleFlowStatus.FAILED);

        Set<String> ruleKeys = rawData.stream()
                .map(row -> (String) row[0])
                .limit(limit)
                .collect(Collectors.toSet());
        Map<String, String> ruleNameMap = getRuleNameMap(ruleKeys);

        return rawData.stream()
                .limit(limit)
                .map(row -> {
                    DashboardVO.TopRule topRule = new DashboardVO.TopRule();
                    String key = (String) row[0];
                    topRule.setKey(key);
                    topRule.setName(ruleNameMap.getOrDefault(key, key));
                    long failCount = ((Number) row[1]).longValue();
                    topRule.setExecutions(failCount);
                    topRule.setFailCount(failCount);
                    Long avgTime = row[2] != null ? ((Number) row[2]).longValue() : 0L;
                    topRule.setAvgTimeConsuming(avgTime);
                    topRule.setAvgTimeStr(TimeFormatUtil.formatMs(avgTime));
                    return topRule;
                })
                .collect(Collectors.toList());
    }

    /**
     * 批量获取规则名称
     */
    private Map<String, String> getRuleNameMap(Set<String> ruleKeys) {
        if (ruleKeys == null || ruleKeys.isEmpty()) {
            return Collections.emptyMap();
        }
        return ruleFlowRepository.findAll().stream()
                .filter(entity -> ruleKeys.contains(entity.getKey()))
                .collect(Collectors.toMap(RuleFlowEntity::getKey, RuleFlowEntity::getName, (a, b) -> a));
    }

    /**
     * 获取状态标签
     */
    private String getStatusLabel(cn.xjbpm.rule.repository.enums.RuleFlowStatus status) {
        return switch (status) {
            case DEPLOYED -> "已部署";
            case UNDEPLOYED -> "未部署";
            case DISABLED -> "已禁用";
        };
    }

    private String formatRelativeTime(LocalDateTime time) {
        Duration duration = Duration.between(time, LocalDateTime.now());
        long minutes = duration.toMinutes();
        if (minutes < 1) return "刚刚";
        if (minutes < 60) return minutes + " 分钟前";
        long hours = duration.toHours();
        if (hours < 24) return hours + " 小时前";
        long days = duration.toDays();
        if (days < 30) return days + " 天前";
        return time.format(DateTimeFormatter.ofPattern("yyyy-MM-dd"));
    }

    private String getTriggerModeLabel(TriggerMode mode) {
        return switch (mode) {
            case MANUAL -> "手动触发";
            case SCHEDULED -> "定时执行";
            case KAFKA -> "Kafka";
            case RABBIT_MQ -> "RabbitMQ";
            case MQTT -> "MQTT";
            case DINGTALK -> "钉钉";
            case FEISHU -> "飞书";
            case ROCKETMQ -> "RocketMQ";
            case WECOM_AIBOT -> "企微机器人";
            case WECHAT -> "微信";
        };
    }
}
