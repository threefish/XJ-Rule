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
package cn.xjbpm.rule.agentx.analytics;

import cn.xjbpm.rule.repository.AgentXDispatchRepository;
import cn.xjbpm.rule.repository.AgentXSessionRepository;
import cn.xjbpm.rule.repository.AgentXTurnRepository;
import cn.xjbpm.rule.repository.MainAgentDefinitionRepository;
import cn.xjbpm.rule.repository.SubagentDefinitionRepository;
import cn.xjbpm.rule.repository.entity.AgentXDispatchEntity;
import cn.xjbpm.rule.repository.entity.AgentXSessionEntity;
import cn.xjbpm.rule.repository.entity.MainAgentDefinitionEntity;
import cn.xjbpm.rule.repository.entity.SubagentDefinitionEntity;
import cn.xjbpm.rule.vo.AgentXDispatchAnalyticsVO;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * 主/子智能体调度分析聚合。
 * <p>
 * 调度事实来自 {@code agentx_dispatch}，主运行与主 Token 来自 {@code agentx_turn}。
 * 时间窗口统一为 {@code [since, until)}；所有查询只读结构化列，不扫描事件或消息 JSON。
 * Token 未观测保持 null，不伪造 0；不返回价格或成本字段。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class AgentXDispatchAnalyticsService {

    static final int DEFAULT_DAYS = 7;

    static final int MAX_DAYS = 90;

    static final int MAX_PAGE_SIZE = 200;

    private static final int TOP_ROUTES = 20;

    private static final int TOP_FAILURE_REASONS = 10;

    private static final int MAX_CONCURRENCY_SAMPLES = 20000;

    private static final List<String> DISPATCH_OUTCOMES = List.of(
            "DONE", "EMPTY", "ERROR", "TIMEOUT", "CANCELLED", "INTERRUPTED", "REJECTED", "NO_START");

    private static final Map<String, String> OUTCOME_LABELS = Map.of(
            "DONE", "成功",
            "EMPTY", "空产出",
            "ERROR", "错误",
            "TIMEOUT", "超时",
            "CANCELLED", "取消",
            "INTERRUPTED", "中断",
            "REJECTED", "拒绝",
            "NO_START", "未开始",
            "UNKNOWN", "未知",
            "RUNNING", "未终态");

    private static final Map<String, String> FAILURE_LABELS = Map.of(
            "SPAWN_TOOL_ERROR", "调度工具失败",
            "SPAWN_TIMEOUT", "子代理超时",
            "SPAWN_ERROR", "子代理错误",
            "SPAWN_CANCELLED", "子代理取消",
            "USER_DENIED", "用户拒绝",
            "PARENT_CHILD_CONFLICT", "父子终态冲突",
            "UNKNOWN", "未分类");

    private final AgentXDispatchRepository dispatchRepository;

    private final AgentXTurnRepository turnRepository;

    private final AgentXSessionRepository sessionRepository;

    private final MainAgentDefinitionRepository mainAgentRepository;

    private final SubagentDefinitionRepository subagentRepository;

    public AgentXDispatchAnalyticsVO.Summary summary(Integer days) {
        int window = normalizeDays(days);
        LocalDateTime until = LocalDateTime.now();
        LocalDateTime since = until.minusDays(window);

        AgentXDispatchRepository.DispatchTotals totals = dispatchRepository.totals(since, until);
        AgentXTurnRepository.DispatchTurnTotals turnTotals = turnRepository.dispatchTotals(since, until);
        AgentXTurnRepository.DispatchLatencyRow mainLatency = turnRepository.latency(since, until);
        AgentXDispatchRepository.LatencyRow subLatency = dispatchRepository.subLatency(since, until);

        long attempts = valueOrZero(totals == null ? null : totals.getAttempts());
        long runs = valueOrZero(totals == null ? null : totals.getRuns());
        long dispatchKnown = valueOrZero(totals == null ? null : totals.getDispatchKnown());
        long dispatchDone = valueOrZero(totals == null ? null : totals.getDispatchDone());
        long runKnown = valueOrZero(totals == null ? null : totals.getRunKnown());
        long runDone = valueOrZero(totals == null ? null : totals.getRunDone());
        long mainTurns = turnTotals == null ? 0L : turnTotals.getTurns();
        long mainTerminal = valueOrZero(turnTotals == null ? null : turnTotals.getTerminalTurns());
        long mainDone = valueOrZero(turnTotals == null ? null : turnTotals.getDoneTurns());
        long mainTokensIn = valueOrZero(turnTotals == null ? null : turnTotals.getMainTokensIn());
        long mainTokensOut = valueOrZero(turnTotals == null ? null : turnTotals.getMainTokensOut());
        long subTokensIn = valueOrZero(totals == null ? null : totals.getTokensIn());
        long subTokensOut = valueOrZero(totals == null ? null : totals.getTokensOut());

        AgentXDispatchAnalyticsVO.Overview overview = AgentXDispatchAnalyticsVO.Overview.builder()
                .mainRuns(mainTurns)
                .mainTerminalRuns(mainTerminal)
                .mainDoneRuns(mainDone)
                .mainSuccessRate(rate(mainDone, mainTerminal))
                .mainAvgMs(round(mainLatency == null ? null : mainLatency.getAvgMs()))
                .mainP50Ms(valueOrZero(mainLatency == null ? null : mainLatency.getP50()))
                .mainP95Ms(valueOrZero(mainLatency == null ? null : mainLatency.getP95()))
                .mainP99Ms(valueOrZero(mainLatency == null ? null : mainLatency.getP99()))
                .mainLatencySamples(valueOrZero(mainLatency == null ? null : mainLatency.getSamples()))
                .subAvgMs(round(subLatency == null ? null : subLatency.getAvgMs()))
                .subP50Ms(valueOrZero(subLatency == null ? null : subLatency.getP50()))
                .subP95Ms(valueOrZero(subLatency == null ? null : subLatency.getP95()))
                .subP99Ms(valueOrZero(subLatency == null ? null : subLatency.getP99()))
                .subLatencySamples(valueOrZero(subLatency == null ? null : subLatency.getSamples()))
                .dispatchAttempts(attempts)
                .actualRuns(runs)
                .dispatchKnown(dispatchKnown)
                .dispatchDone(dispatchDone)
                .dispatchSuccessRate(rate(dispatchDone, dispatchKnown))
                .runKnown(runKnown)
                .runDone(runDone)
                .runSuccessRate(rate(runDone, runKnown))
                .openDispatches(valueOrZero(totals == null ? null : totals.getOpen()))
                .mainTokensIn(mainTokensIn)
                .mainTokensOut(mainTokensOut)
                .subTokensIn(subTokensIn)
                .subTokensOut(subTokensOut)
                .tokensIn(valueOrZero(turnTotals == null ? null : turnTotals.getTokensIn()))
                .tokensOut(valueOrZero(turnTotals == null ? null : turnTotals.getTokensOut()))
                .peakConcurrency(peakConcurrency(
                        dispatchRepository.concurrencyIntervals(since, until,
                                PageRequest.of(0, MAX_CONCURRENCY_SAMPLES)), since, until))
                .build();
        return AgentXDispatchAnalyticsVO.Summary.builder()
                .meta(AgentXDispatchAnalyticsVO.Meta.builder()
                        .days(window)
                        .since(since)
                        .until(until)
                        .timezone(ZoneId.systemDefault().getId())
                        .generatedAt(until)
                        .build())
                .overview(overview)
                .outcomes(outcomes(since, until))
                .trend(trend(since, until, turnRepository.dailyTurns(since, until)))
                .routes(routes(since, until))
                .fanOut(fanOut(since, until, turnTotals == null ? 0L : turnTotals.getTurns()))
                .failureReasons(failureReasons(since, until))
                .coverage(coverage(totals, turnTotals, mainTurns, runs,
                        mainTokensIn + mainTokensOut + subTokensIn + subTokensOut,
                        valueOrZero(turnTotals == null ? null : turnTotals.getTokensIn())
                                + valueOrZero(turnTotals == null ? null : turnTotals.getTokensOut())))
                .build();
    }

    public AgentXDispatchAnalyticsVO.RunPage runs(Integer days, Long mainAgentId, String agentKey,
                                                  String outcome, String sessionId, String linkStatus,
                                                  Integer page, Integer pageSize) {
        int window = normalizeDays(days);
        LocalDateTime until = LocalDateTime.now();
        LocalDateTime since = until.minusDays(window);
        int size = pageSize == null || pageSize <= 0 ? 20 : Math.min(pageSize, MAX_PAGE_SIZE);
        int index = page == null || page <= 0 ? 0 : page - 1;

        Page<AgentXDispatchEntity> result = dispatchRepository.search(since, until,
                mainAgentId, blankToNull(agentKey), blankToNull(outcome), blankToNull(sessionId),
                blankToNull(linkStatus), PageRequest.of(index, size));

        List<AgentXDispatchEntity> rows = result.getContent();
        Map<String, String> titles = sessionTitles(rows.stream()
                .map(AgentXDispatchEntity::getSessionId).filter(Objects::nonNull).distinct().toList());
        Map<Long, String> mainNames = mainAgentNames(rows.stream()
                .map(AgentXDispatchEntity::getResolvedMainAgentId).filter(Objects::nonNull).distinct().toList());

        List<AgentXDispatchAnalyticsVO.RunRow> items = rows.stream()
                .map(row -> AgentXDispatchAnalyticsVO.RunRow.builder()
                        .dispatchId(row.getDispatchId())
                        .turnId(row.getTurnId())
                        .sessionId(row.getSessionId())
                        .sessionTitle(titleOf(row.getSessionId(), titles))
                        .mainAgentId(row.getResolvedMainAgentId())
                        .mainAgentName(mainAgentName(row.getResolvedMainAgentId(), mainNames))
                        .agentKey(row.getAgentKey())
                        .agentName(row.getAgentName())
                        .runId(row.getFrameworkRunId())
                        .linkStatus(row.getLinkStatus())
                        .outcome(row.getTerminalOutcome())
                        .terminalAuthority(row.getTerminalAuthority())
                        .everBlocked(Boolean.TRUE.equals(row.getEverBlocked()))
                        .conflictFlag(Boolean.TRUE.equals(row.getConflictFlag()))
                        .requestedAt(row.getRequestedAt())
                        .startedAt(row.getStartedAt())
                        .endedAt(row.getEndedAt())
                        .terminalAt(row.getTerminalAt())
                        .durationMs(row.getDurationMs())
                        .dispatchDurationMs(row.getDispatchDurationMs())
                        .tokensIn(row.getTokensIn())
                        .tokensOut(row.getTokensOut())
                        .toolCalls(row.getToolCalls())
                        .errorCode(row.getErrorCode())
                        .errorMessage(row.getErrorMessage())
                        .build())
                .toList();
        return AgentXDispatchAnalyticsVO.RunPage.builder()
                .items(items)
                .total(result.getTotalElements())
                .page(index + 1)
                .pageSize(size)
                .build();
    }

    private List<AgentXDispatchAnalyticsVO.OutcomePoint> outcomes(LocalDateTime since, LocalDateTime until) {
        Map<String, Long> counts = new HashMap<>();
        for (AgentXDispatchRepository.OutcomeRow row : dispatchRepository.outcomeCounts(since, until)) {
            counts.put(row.getOutcome() == null ? "RUNNING" : row.getOutcome(), row.getCount());
        }
        List<AgentXDispatchAnalyticsVO.OutcomePoint> points = new ArrayList<>();
        long known = DISPATCH_OUTCOMES.stream().mapToLong(key -> counts.getOrDefault(key, 0L)).sum();
        for (String key : DISPATCH_OUTCOMES) {
            long count = counts.getOrDefault(key, 0L);
            points.add(AgentXDispatchAnalyticsVO.OutcomePoint.builder()
                    .outcome(key)
                    .label(OUTCOME_LABELS.get(key))
                    .count(count)
                    .share(percent(count, known))
                    .build());
        }
        for (String key : List.of("RUNNING", "UNKNOWN")) {
            long count = counts.getOrDefault(key, 0L);
            if (count > 0) {
                points.add(AgentXDispatchAnalyticsVO.OutcomePoint.builder()
                        .outcome(key)
                        .label(OUTCOME_LABELS.get(key))
                        .count(count)
                        .share(0D)
                        .build());
            }
        }
        return points;
    }

    private List<AgentXDispatchAnalyticsVO.TrendPoint> trend(LocalDateTime since, LocalDateTime until,
                                                             List<AgentXTurnRepository.TurnDayRow> turnDays) {
        Map<String, AgentXTurnRepository.TurnDayRow> turnByDay = new HashMap<>();
        for (AgentXTurnRepository.TurnDayRow row : turnDays) {
            turnByDay.put(dayKey(row.getDay()), row);
        }
        Map<String, AgentXDispatchRepository.DayRow> dispatchByDay = new HashMap<>();
        for (AgentXDispatchRepository.DayRow row : dispatchRepository.dailyDispatch(since, until)) {
            dispatchByDay.put(dayKey(row.getDay()), row);
        }
        List<AgentXDispatchAnalyticsVO.TrendPoint> points = new ArrayList<>();
        for (LocalDate day = since.toLocalDate(); !day.isAfter(until.toLocalDate()); day = day.plusDays(1)) {
            String key = day.toString();
            AgentXDispatchRepository.DayRow dispatch = dispatchByDay.get(key);
            AgentXTurnRepository.TurnDayRow turn = turnByDay.get(key);
            points.add(AgentXDispatchAnalyticsVO.TrendPoint.builder()
                    .day(key)
                    .mainRuns(turn == null ? 0L : turn.getTurns())
                    .dispatchAttempts(dispatch == null ? 0L : valueOrZero(dispatch.getAttempts()))
                    .actualRuns(dispatch == null ? 0L : valueOrZero(dispatch.getRuns()))
                    .done(dispatch == null ? 0L : valueOrZero(dispatch.getDone()))
                    .failed(dispatch == null ? 0L : valueOrZero(dispatch.getFailed()))
                    .build());
        }
        return points;
    }

    private List<AgentXDispatchAnalyticsVO.RouteRow> routes(LocalDateTime since, LocalDateTime until) {
        List<AgentXDispatchRepository.RouteRow> rows = dispatchRepository.routes(since, until,
                PageRequest.of(0, TOP_ROUTES));
        Map<Long, String> mainNames = mainAgentNames(rows.stream()
                .map(AgentXDispatchRepository.RouteRow::getMainAgentId)
                .filter(Objects::nonNull).distinct().toList());
        Map<String, String> agentNames = subagentNames(rows.stream()
                .map(AgentXDispatchRepository.RouteRow::getAgentKey)
                .filter(Objects::nonNull).distinct().toList());
        Map<String, Long> p95ByRoute = new HashMap<>();
        for (AgentXDispatchRepository.RouteP95Row row : dispatchRepository.routeP95(since, until)) {
            p95ByRoute.put(routeKey(row.getMainAgentId(), row.getAgentKey()), valueOrZero(row.getP95()));
        }
        List<AgentXDispatchAnalyticsVO.RouteRow> result = new ArrayList<>();
        for (AgentXDispatchRepository.RouteRow row : rows) {
            result.add(AgentXDispatchAnalyticsVO.RouteRow.builder()
                    .mainAgentId(row.getMainAgentId())
                    .mainAgentName(mainAgentName(row.getMainAgentId(), mainNames))
                    .agentKey(row.getAgentKey())
                    .agentName(agentName(row.getAgentKey(), agentNames))
                    .dispatchAttempts(valueOrZero(row.getDispatchAttempts()))
                    .actualRuns(valueOrZero(row.getActualRuns()))
                    .done(valueOrZero(row.getDone()))
                    .failed(valueOrZero(row.getFailed()))
                    .successRate(rate(valueOrZero(row.getDone()), valueOrZero(row.getDispatchKnown())))
                    .p95Ms(p95ByRoute.getOrDefault(routeKey(row.getMainAgentId(), row.getAgentKey()), 0L))
                    .tokensIn(valueOrZero(row.getTokensIn()))
                    .tokensOut(valueOrZero(row.getTokensOut()))
                    .build());
        }
        return result;
    }

    private AgentXDispatchAnalyticsVO.FanOutStats fanOut(LocalDateTime since, LocalDateTime until, long mainTurns) {
        List<AgentXDispatchRepository.FanOutRow> rows = dispatchRepository.fanOut(since, until);
        long turnsWithDispatch = rows.size();
        long zeros = Math.max(0L, mainTurns - turnsWithDispatch);
        long[] buckets = new long[6];
        buckets[0] = zeros;
        long totalRuns = zeros;
        long maxRuns = 0L;
        for (AgentXDispatchRepository.FanOutRow row : rows) {
            long count = valueOrZero(row.getRuns());
            totalRuns += count;
            maxRuns = Math.max(maxRuns, count);
            buckets[fanOutIndex(count)]++;
        }
        String[] labels = {"0", "1", "2", "3-5", "6-10", "10+"};
        List<AgentXDispatchAnalyticsVO.FanOutBucket> distribution = new ArrayList<>();
        for (int i = 0; i < labels.length; i++) {
            distribution.add(AgentXDispatchAnalyticsVO.FanOutBucket.builder()
                    .label(labels[i]).count(buckets[i]).build());
        }
        return AgentXDispatchAnalyticsVO.FanOutStats.builder()
                .average(mainTurns == 0 ? 0D : Math.round(totalRuns * 100D / mainTurns) / 100D)
                .max(maxRuns)
                .turnsWithDispatch(turnsWithDispatch)
                .turnsWithoutDispatch(zeros)
                .distribution(distribution)
                .build();
    }

    private List<AgentXDispatchAnalyticsVO.FailureReason> failureReasons(LocalDateTime since,
                                                                         LocalDateTime until) {
        List<AgentXDispatchRepository.FailureRow> rows =
                dispatchRepository.failureReasons(since, until, TOP_FAILURE_REASONS);
        long total = rows.stream().mapToLong(AgentXDispatchRepository.FailureRow::getCnt).sum();
        List<AgentXDispatchAnalyticsVO.FailureReason> result = new ArrayList<>();
        for (AgentXDispatchRepository.FailureRow row : rows) {
            result.add(AgentXDispatchAnalyticsVO.FailureReason.builder()
                    .code(row.getCode())
                    .label(FAILURE_LABELS.getOrDefault(row.getCode(), row.getCode()))
                    .count(row.getCnt())
                    .share(percent(row.getCnt(), total))
                    .sample(row.getSample())
                    .build());
        }
        return result;
    }

    private AgentXDispatchAnalyticsVO.Coverage coverage(AgentXDispatchRepository.DispatchTotals totals,
                                                        AgentXTurnRepository.DispatchTurnTotals turnTotals,
                                                        long mainTurns, long runs, long attributedTokens,
                                                        long aggregateTokens) {
        long attempts = valueOrZero(totals == null ? null : totals.getAttempts());
        long inferred = valueOrZero(totals == null ? null : totals.getInferred());
        long tokenSamples = valueOrZero(totals == null ? null : totals.getRunTokenSamples());
        return AgentXDispatchAnalyticsVO.Coverage.builder()
                .dataSince(dispatchRepository.minCohortAt())
                .historyBackfilled(false)
                .mainIdentityRate(rate(valueOrZero(turnTotals == null ? null : turnTotals.getIdentityTurns()),
                        mainTurns))
                .mainTokenSplitRate(rate(valueOrZero(turnTotals == null ? null : turnTotals.getSplitTurns()),
                        mainTurns))
                .linkRate(rate(inferred, attempts))
                .subTokenCoverage(rate(tokenSamples, runs))
                .tokenReconcileDiff(aggregateTokens - attributedTokens)
                .ambiguousCount(valueOrZero(totals == null ? null : totals.getAmbiguous()))
                .unlinkedRuns(valueOrZero(totals == null ? null : totals.getUnlinkedRuns()))
                .unknownOutcomes(valueOrZero(totals == null ? null : totals.getUnknownOutcomes()))
                .conflictCount(valueOrZero(totals == null ? null : totals.getConflicts()))
                .build();
    }

    private Map<String, String> sessionTitles(List<String> ids) {
        if (ids.isEmpty()) {
            return Map.of();
        }
        Map<String, String> map = new HashMap<>();
        for (AgentXSessionEntity session : sessionRepository.findAllById(ids)) {
            String title = session.getTitle() == null || session.getTitle().isBlank()
                    ? "(未命名会话)" : session.getTitle();
            if (Boolean.TRUE.equals(session.getDeleted())) {
                title = title + "（已删除）";
            }
            map.put(session.getSessionId(), title);
        }
        return map;
    }

    private Map<Long, String> mainAgentNames(List<Long> ids) {
        if (ids.isEmpty()) {
            return Map.of();
        }
        Map<Long, String> map = new HashMap<>();
        for (MainAgentDefinitionEntity entity : mainAgentRepository.findAllById(ids)) {
            map.put(entity.getId(), entity.getName() == null || entity.getName().isBlank()
                    ? "未命名主智能体" : entity.getName());
        }
        return map;
    }

    private Map<String, String> subagentNames(List<String> keys) {
        if (keys.isEmpty()) {
            return Map.of();
        }
        Map<String, String> map = new HashMap<>();
        for (SubagentDefinitionEntity entity : subagentRepository.findByAgentKeyIn(keys)) {
            map.put(entity.getAgentKey(), entity.getName() == null || entity.getName().isBlank()
                    ? entity.getAgentKey() : entity.getName());
        }
        return map;
    }

    static long peakConcurrency(List<AgentXDispatchRepository.IntervalRow> intervals,
                                LocalDateTime since, LocalDateTime until) {
        List<Map.Entry<LocalDateTime, Integer>> events = new ArrayList<>();
        for (AgentXDispatchRepository.IntervalRow row : intervals) {
            if (row.getStartedAt() == null) {
                continue;
            }
            LocalDateTime start = row.getStartedAt().isBefore(since) ? since : row.getStartedAt();
            LocalDateTime end = row.getEndedAt() == null || row.getEndedAt().isAfter(until)
                    ? until : row.getEndedAt();
            if (!end.isAfter(start)) {
                continue;
            }
            events.add(Map.entry(start, 1));
            events.add(Map.entry(end, -1));
        }
        events.sort(Comparator
                .<Map.Entry<LocalDateTime, Integer>, LocalDateTime>comparing(Map.Entry::getKey)
                .thenComparingInt(Map.Entry::getValue));
        long current = 0;
        long peak = 0;
        for (Map.Entry<LocalDateTime, Integer> event : events) {
            current += event.getValue();
            peak = Math.max(peak, current);
        }
        return peak;
    }

    static int fanOutIndex(long runs) {
        if (runs <= 0) {
            return 0;
        }
        if (runs == 1) {
            return 1;
        }
        if (runs == 2) {
            return 2;
        }
        if (runs <= 5) {
            return 3;
        }
        if (runs <= 10) {
            return 4;
        }
        return 5;
    }

    private static String routeKey(Long mainAgentId, String agentKey) {
        return String.valueOf(mainAgentId) + '\u0000' + String.valueOf(agentKey);
    }

    private static String titleOf(String sessionId, Map<String, String> titles) {
        String title = titles.get(sessionId);
        if (title != null) {
            return title;
        }
        return sessionId == null || sessionId.length() <= 8 ? sessionId : sessionId.substring(0, 8);
    }

    private static String mainAgentName(Long id, Map<Long, String> names) {
        if (id == null) {
            return "系统默认主智能体";
        }
        String name = names.get(id);
        return name == null ? "已删除主智能体" : name;
    }

    private static String agentName(String key, Map<String, String> names) {
        if (key == null || key.isBlank()) {
            return "未识别子智能体";
        }
        return names.getOrDefault(key, key);
    }

    private static String dayKey(Object day) {
        if (day == null) {
            return "";
        }
        if (day instanceof java.sql.Date date) {
            return date.toLocalDate().toString();
        }
        if (day instanceof LocalDate date) {
            return date.toString();
        }
        String text = String.valueOf(day);
        return text.length() >= 10 ? text.substring(0, 10) : text;
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }

    static int normalizeDays(Integer days) {
        return days == null || days <= 0 ? DEFAULT_DAYS : Math.min(days, MAX_DAYS);
    }

    static double rate(long part, long total) {
        return total == 0 ? 0D : Math.round(part * 10000D / total) / 10000D;
    }

    static double percent(long part, long total) {
        return total == 0 ? 0D : Math.round(part * 1000D / total) / 10D;
    }

    private static long round(Double value) {
        return value == null ? 0L : Math.round(value);
    }

    private static long valueOrZero(Long value) {
        return value == null ? 0L : value;
    }
}