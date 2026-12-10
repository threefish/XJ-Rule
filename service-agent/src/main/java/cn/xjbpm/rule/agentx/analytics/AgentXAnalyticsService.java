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

import cn.xjbpm.rule.agentx.tools.AgentXToolDescriptorService;
import cn.xjbpm.rule.repository.AgentXSessionRepository;
import cn.xjbpm.rule.repository.AgentXToolCallRepository;
import cn.xjbpm.rule.repository.AgentXTurnRepository;
import cn.xjbpm.rule.repository.SubagentDefinitionRepository;
import cn.xjbpm.rule.repository.entity.AgentXSessionEntity;
import cn.xjbpm.rule.repository.entity.AgentXToolCallEntity;
import cn.xjbpm.rule.repository.entity.SubagentDefinitionEntity;
import cn.xjbpm.rule.vo.AgentXAnalyticsVO;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.stream.Collectors;

/**
 * 智能助手使用分析聚合。
 * <p>
 * 工具调用来自事实表 {@code agentx_tool_call}，轮次与 token 来自 {@code agentx_turn}；
 * 时间窗口按 JVM 默认时区划分，响应回传时区供页面核对。缺数据日补 0，保证折线连续。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class AgentXAnalyticsService {

    static final int DEFAULT_DAYS = 7;

    static final int MAX_DAYS = 90;

    private static final int MAX_PAGE_SIZE = 200;

    private static final int TOP_TOOLS = 50;

    private static final int TOP_FAILED_TOOLS = 10;

    private static final int TOP_FAILURE_REASONS = 10;

    private static final int TOP_AGENTS = 20;

    private static final int TOP_SESSIONS = 10;

    private static final int TOP_OWNERS = 20;

    private static final String[] BUCKET_LABELS = {"<100ms", "100-500ms", "0.5-1s", "1-2s", "2-5s",
            "5-10s", "10-30s", "30-60s", "1-5min", "≥5min"};

    private static final long[] BUCKET_FROM_MS = {0, 100, 500, 1000, 2000, 5000, 10000, 30000, 60000, 300000};

    private static final long[] BUCKET_TO_MS = {100, 500, 1000, 2000, 5000, 10000, 30000, 60000, 300000,
            Long.MAX_VALUE};

    private static final String HEAT_FORMULA =
            "热力值 = 1.0×工具调用 + 0.5×对话轮次 + 0.2×(token/1000) + 2.0×活跃用户";

    private final AgentXToolCallRepository toolCallRepository;

    private final AgentXTurnRepository turnRepository;

    private final AgentXSessionRepository sessionRepository;

    private final SubagentDefinitionRepository subagentRepository;

    private final AgentXToolDescriptorService toolDescriptorService;

    // ---- 汇总 ----

    public AgentXAnalyticsVO summary(Integer days) {
        int window = normalizeDays(days);
        LocalDateTime until = LocalDateTime.now();
        LocalDateTime since = until.minusDays(window);

        AgentXToolCallRepository.WindowStats stats = toolCallRepository.windowStats(since, until);
        AgentXTurnRepository.TurnTotals turns = turnRepository.totals(since, until);

        long toolCalls = stats == null ? 0 : stats.getCalls();
        long success = stats == null ? 0 : valueOrZero(stats.getSuccess());
        long errors = stats == null ? 0 : valueOrZero(stats.getErrors());
        long denied = stats == null ? 0 : valueOrZero(stats.getDenied());
        long avgExecMs = stats == null || stats.getAvgExecMs() == null ? 0 : Math.round(stats.getAvgExecMs());
        long maxExecMs = stats == null || stats.getMaxExecMs() == null ? 0 : stats.getMaxExecMs();

        long turnCount = turns == null ? 0 : turns.getTurns();
        long doneTurns = turns == null ? 0 : valueOrZero(turns.getDoneTurns());
        long terminalTurns = turns == null ? 0 : valueOrZero(turns.getTerminalTurns());
        long tokensIn = turns == null ? 0 : valueOrZero(turns.getTokensIn());
        long tokensOut = turns == null ? 0 : valueOrZero(turns.getTokensOut());

        List<AgentXToolCallRepository.ToolRow> toolRows =
                toolCallRepository.topTools(since, until, PageRequest.of(0, TOP_TOOLS));
        List<AgentXToolCallRepository.ToolRow> failedToolRows =
                toolCallRepository.failedTools(since, until, PageRequest.of(0, TOP_FAILED_TOOLS));
        List<AgentXToolCallRepository.FailureReasonRow> reasonRows =
                toolCallRepository.failureReasons(since, until, TOP_FAILURE_REASONS);
        List<AgentXToolCallRepository.AgentRow> agentRows =
                toolCallRepository.byAgent(since, until, PageRequest.of(0, TOP_AGENTS));
        List<AgentXToolCallRepository.SessionRow> sessionRows =
                toolCallRepository.topSessions(since, until, PageRequest.of(0, TOP_SESSIONS));
        List<AgentXToolCallRepository.OwnerRow> ownerRows =
                toolCallRepository.topOwners(since, until, PageRequest.of(0, TOP_OWNERS));
        List<AgentXToolCallRepository.DayStatRow> dayStats = toolCallRepository.dailyStats(since, until);
        List<AgentXToolCallRepository.HeatRow> heatRows = toolCallRepository.heatMatrix(since, until);
        List<AgentXToolCallRepository.BucketRow> bucketRows = toolCallRepository.execBuckets(since, until);
        List<AgentXTurnRepository.TurnDayRow> turnDays = turnRepository.dailyTurns(since, until);

        Map<String, AgentXToolCallRepository.DayStatRow> statByDay = new HashMap<>();
        for (AgentXToolCallRepository.DayStatRow row : dayStats) {
            statByDay.put(dayKey(row.getDay()), row);
        }
        Map<String, AgentXTurnRepository.TurnDayRow> turnByDay = new HashMap<>();
        for (AgentXTurnRepository.TurnDayRow row : turnDays) {
            turnByDay.put(dayKey(row.getDay()), row);
        }

        double totalHeat = 0;
        double peakHeat = 0;
        String peakDay = null;
        List<AgentXAnalyticsVO.TrendPoint> trend = new ArrayList<>();
        List<AgentXAnalyticsVO.HeatDay> heatDaily = new ArrayList<>();
        for (LocalDate day = since.toLocalDate(); !day.isAfter(until.toLocalDate()); day = day.plusDays(1)) {
            String key = day.toString();
            AgentXToolCallRepository.DayStatRow stat = statByDay.get(key);
            AgentXTurnRepository.TurnDayRow turn = turnByDay.get(key);
            long calls = stat == null ? 0 : stat.getCalls();
            long daySuccess = stat == null ? 0 : valueOrZero(stat.getSuccess());
            long dayErrors = stat == null ? 0 : valueOrZero(stat.getErrors());
            long dayDenied = stat == null ? 0 : valueOrZero(stat.getDenied());
            long dayAvg = stat == null || stat.getAvgExecMs() == null ? 0 : Math.round(stat.getAvgExecMs());
            long users = stat == null ? 0 : stat.getActiveUsers();
            long dayTurns = turn == null ? 0 : turn.getTurns();
            long tokens = turn == null ? 0 : valueOrZero(turn.getTokensIn()) + valueOrZero(turn.getTokensOut());
            double heat = heatValue(calls, dayTurns, tokens, users);
            totalHeat += heat;
            if (heat > peakHeat) {
                peakHeat = heat;
                peakDay = key;
            }
            trend.add(AgentXAnalyticsVO.TrendPoint.builder()
                    .day(key)
                    .calls(calls)
                    .success(daySuccess)
                    .errors(dayErrors)
                    .denied(dayDenied)
                    .avgExecMs(dayAvg)
                    .turns(dayTurns)
                    .tokensTotal(tokens)
                    .heatIndex(round1(heat))
                    .build());
            heatDaily.add(AgentXAnalyticsVO.HeatDay.builder().day(key).value(round1(heat)).build());
        }
        double avgHeat = trend.isEmpty() ? 0 : totalHeat / trend.size();

        Map<String, String> toolLabels = toolLabels();
        List<AgentXAnalyticsVO.ToolRow> tools = toolRows.stream()
                .map(row -> toolRow(row, toolLabels, toolCalls))
                .toList();
        List<AgentXAnalyticsVO.ToolRow> failedTools = failedToolRows.stream()
                .map(row -> toolRow(row, toolLabels, errors + denied))
                .toList();
        List<AgentXAnalyticsVO.FailureReasonRow> failureReasons = reasonRows.stream()
                .map(row -> AgentXAnalyticsVO.FailureReasonRow.builder()
                        .code(row.getCode())
                        .label(failureLabel(row.getCode()))
                        .count(row.getCnt())
                        .share(errors + denied == 0 ? 0 : percent(row.getCnt(), errors + denied))
                        .sample(sampleMessage(row.getSample()))
                        .build())
                .toList();

        Map<String, String> agentNames = agentNames(agentRows.stream()
                .map(AgentXToolCallRepository.AgentRow::getSource).toList());
        List<AgentXAnalyticsVO.AgentRow> agents = agentRows.stream()
                .map(row -> AgentXAnalyticsVO.AgentRow.builder()
                        .source(row.getSource())
                        .agentName(agentName(row.getSource(), agentNames))
                        .calls(row.getCalls())
                        .errors(valueOrZero(row.getErrors()))
                        .denied(valueOrZero(row.getDenied()))
                        .avgExecMs(row.getAvgExecMs() == null ? 0 : Math.round(row.getAvgExecMs()))
                        .build())
                .toList();

        Map<String, String> titles = sessionTitles(sessionRows.stream()
                .map(AgentXToolCallRepository.SessionRow::getSessionId).toList());
        List<AgentXAnalyticsVO.SessionRow> sessions = sessionRows.stream()
                .map(row -> AgentXAnalyticsVO.SessionRow.builder()
                        .sessionId(row.getSessionId())
                        .sessionTitle(titleOf(row.getSessionId(), titles))
                        .ownerId(row.getOwnerId())
                        .calls(row.getCalls())
                        .errors(valueOrZero(row.getErrors()))
                        .denied(valueOrZero(row.getDenied()))
                        .avgExecMs(row.getAvgExecMs() == null ? 0 : Math.round(row.getAvgExecMs()))
                        .lastAt(row.getLastAt())
                        .build())
                .toList();

        List<AgentXAnalyticsVO.OwnerRow> owners = ownerRows.stream()
                .map(row -> AgentXAnalyticsVO.OwnerRow.builder()
                        .ownerId(row.getOwnerId() == null ? "(unknown)" : row.getOwnerId())
                        .calls(row.getCalls())
                        .errors(valueOrZero(row.getErrors()))
                        .denied(valueOrZero(row.getDenied()))
                        .avgExecMs(row.getAvgExecMs() == null ? 0 : Math.round(row.getAvgExecMs()))
                        .build())
                .toList();

        AgentXAnalyticsVO.DurationStats duration = duration(bucketRows, avgExecMs, maxExecMs);
        AgentXAnalyticsVO.HeatStats heat = heat(avgHeat, peakDay, peakHeat, heatRows, heatDaily);

        AgentXAnalyticsVO.Overview overview = AgentXAnalyticsVO.Overview.builder()
                .toolCalls(toolCalls)
                .successCalls(success)
                .errorCalls(errors)
                .deniedCalls(denied)
                .failureRate(rate(errors + denied, toolCalls))
                .successRate(rate(success, toolCalls))
                .avgExecMs(avgExecMs)
                .p95ApproxMs(duration.getP95ApproxMs())
                .maxExecMs(maxExecMs)
                .turns(turnCount)
                .doneTurns(doneTurns)
                .turnSuccessRate(rate(doneTurns, terminalTurns))
                .tokensIn(tokensIn)
                .tokensOut(tokensOut)
                .tokensTotal(tokensIn + tokensOut)
                .activeUsers(stats == null ? 0 : stats.getActiveUsers())
                .activeSessions(stats == null ? 0 : stats.getActiveSessions())
                .build();

        AgentXAnalyticsVO vo = new AgentXAnalyticsVO();
        vo.setMeta(AgentXAnalyticsVO.Meta.builder()
                .days(window)
                .since(since)
                .until(until)
                .timezone(ZoneId.systemDefault().getId())
                .generatedAt(until)
                .build());
        vo.setOverview(overview);
        vo.setTrend(trend);
        vo.setTools(tools);
        vo.setFailedTools(failedTools);
        vo.setFailureReasons(failureReasons);
        vo.setAgents(agents);
        vo.setSessions(sessions);
        vo.setOwners(owners);
        vo.setDuration(duration);
        vo.setHeat(heat);
        return vo;
    }

    // ---- 工具调用分页 ----

    public AgentXAnalyticsVO.ToolCallPage toolCalls(Integer days, String toolName, String state,
                                                    String source, String sessionId, Boolean failedOnly,
                                                    Integer page, Integer pageSize) {
        int window = normalizeDays(days);
        LocalDateTime until = LocalDateTime.now();
        LocalDateTime since = until.minusDays(window);
        int current = page == null || page < 1 ? 1 : page;
        int size = pageSize == null || pageSize < 1 ? 20 : Math.min(pageSize, MAX_PAGE_SIZE);

        Page<AgentXToolCallEntity> result = toolCallRepository.search(since, until, blankToNull(toolName),
                blankToNull(state), blankToNull(source), blankToNull(sessionId),
                Boolean.TRUE.equals(failedOnly), PageRequest.of(current - 1, size));

        Map<String, String> titles = sessionTitles(result.getContent().stream()
                .map(AgentXToolCallEntity::getSessionId).collect(Collectors.toSet()));
        Map<String, String> agentNames = agentNames(result.getContent().stream()
                .map(AgentXToolCallEntity::getSource).collect(Collectors.toSet()));
        Map<String, String> toolLabels = toolLabels();

        List<AgentXAnalyticsVO.ToolCallRow> items = result.getContent().stream()
                .map(entity -> AgentXAnalyticsVO.ToolCallRow.builder()
                        .id(entity.getId())
                        .startedAt(entity.getStartedAt())
                        .toolName(entity.getToolName())
                        .toolLabel(toolLabel(toolLabels, entity.getToolName()))
                        .source(entity.getSource())
                        .agentName(agentName(entity.getSource(), agentNames))
                        .sessionId(entity.getSessionId())
                        .sessionTitle(titleOf(entity.getSessionId(), titles))
                        .state(entity.getState())
                        .errorCode(entity.getErrorCode())
                        .errorLabel(entity.getErrorCode() == null ? null : failureLabel(entity.getErrorCode()))
                        .errorMessage(entity.getErrorMessage())
                        .execMs(entity.getExecMs())
                        .totalMs(entity.getTotalMs())
                        .argsChars(entity.getArgsChars())
                        .resultChars(entity.getResultChars())
                        .build())
                .toList();
        return AgentXAnalyticsVO.ToolCallPage.builder()
                .items(items)
                .total(result.getTotalElements())
                .page(current)
                .pageSize(size)
                .build();
    }

    // ---- 展示名与标签 ----

    private static AgentXAnalyticsVO.ToolRow toolRow(AgentXToolCallRepository.ToolRow row,
                                                     Map<String, String> labels, long total) {
        String toolName = row.getToolName() == null ? "(unknown)" : row.getToolName();
        return AgentXAnalyticsVO.ToolRow.builder()
                .toolName(toolName)
                .toolLabel(toolLabel(labels, toolName))
                .calls(row.getCalls())
                .success(valueOrZero(row.getSuccess()))
                .errors(valueOrZero(row.getErrors()))
                .denied(valueOrZero(row.getDenied()))
                .avgExecMs(row.getAvgExecMs() == null ? 0 : Math.round(row.getAvgExecMs()))
                .maxExecMs(valueOrZero(row.getMaxExecMs()))
                .share(total == 0 ? 0 : percent(row.getCalls(), total))
                .build();
    }

    /** 工具中文名来自运行时注册的工具；取不到时退回原始名，统计不因描述缺失失败。 */
    private Map<String, String> toolLabels() {
        try {
            return toolDescriptorService.labels();
        } catch (Exception e) {
            log.warn("分析页生成工具中文名失败: {}", e.getMessage());
            return Map.of();
        }
    }

    private static String toolLabel(Map<String, String> labels, String toolName) {
        if (toolName == null || toolName.isBlank()) {
            return "(unknown)";
        }
        return labels.getOrDefault(toolName, toolName);
    }

    private static String failureLabel(String code) {
        if (code == null) {
            return "未归类错误";
        }
        return switch (code) {
            case "TOOL_ERROR" -> "工具执行异常";
            case "TOOL_BAD_ARGUMENT" -> "参数不合法";
            case "TOOL_CONTEXT_MISSING" -> "运行上下文缺失";
            case "USER_DENIED" -> "用户拒绝";
            case "INTERRUPTED" -> "执行被中断";
            case "UNKNOWN" -> "未归类错误";
            default -> code;
        };
    }

    private static String sampleMessage(String sample) {
        if (sample == null || sample.isBlank()) {
            return null;
        }
        String text = sample.trim();
        return text.length() > 200 ? text.substring(0, 200) + "…" : text;
    }

    // ---- 耗时与热度 ----

    private AgentXAnalyticsVO.DurationStats duration(List<AgentXToolCallRepository.BucketRow> rows,
                                                     long avgExecMs, long maxExecMs) {
        long[] counts = new long[BUCKET_LABELS.length];
        for (AgentXToolCallRepository.BucketRow row : rows) {
            int bucket = row.getBucket();
            if (bucket >= 0 && bucket < counts.length) {
                counts[bucket] += row.getCnt();
            }
        }
        long measured = 0;
        List<AgentXAnalyticsVO.Bucket> buckets = new ArrayList<>();
        for (int i = 0; i < counts.length; i++) {
            measured += counts[i];
            buckets.add(AgentXAnalyticsVO.Bucket.builder()
                    .label(BUCKET_LABELS[i])
                    .fromMs(BUCKET_FROM_MS[i])
                    .toMs(BUCKET_TO_MS[i] == Long.MAX_VALUE ? maxExecMs : BUCKET_TO_MS[i])
                    .count(counts[i])
                    .build());
        }
        long p95 = 0;
        if (measured > 0) {
            long threshold = (long) Math.ceil(measured * 0.95D);
            long cumulative = 0;
            for (int i = 0; i < counts.length; i++) {
                cumulative += counts[i];
                if (cumulative >= threshold) {
                    p95 = BUCKET_TO_MS[i] == Long.MAX_VALUE ? maxExecMs : BUCKET_TO_MS[i];
                    break;
                }
            }
        }
        return AgentXAnalyticsVO.DurationStats.builder()
                .avgExecMs(avgExecMs)
                .p95ApproxMs(p95)
                .approx(true)
                .buckets(buckets)
                .build();
    }

    private AgentXAnalyticsVO.HeatStats heat(double avgHeat, String peakDay, double peakHeat,
                                             List<AgentXToolCallRepository.HeatRow> rows,
                                             List<AgentXAnalyticsVO.HeatDay> daily) {
        long[][] matrix = new long[7][24];
        for (AgentXToolCallRepository.HeatRow row : rows) {
            int mondayFirst = (row.getDow() + 5) % 7;
            int hour = Math.max(0, Math.min(23, row.getHr()));
            matrix[mondayFirst][hour] += row.getCnt();
        }
        List<List<Long>> matrixView = new ArrayList<>();
        for (long[] day : matrix) {
            List<Long> line = new ArrayList<>(24);
            for (long value : day) {
                line.add(value);
            }
            matrixView.add(line);
        }
        Map<String, Object> weights = new HashMap<>();
        weights.put("calls", 1.0);
        weights.put("turns", 0.5);
        weights.put("tokensPerThousand", 0.2);
        weights.put("activeUsers", 2.0);
        return AgentXAnalyticsVO.HeatStats.builder()
                .index(round1(avgHeat))
                .level(heatLevel(avgHeat))
                .avgDaily(round1(avgHeat))
                .peakDay(peakDay)
                .peakValue(round1(peakHeat))
                .weights(weights)
                .formula(HEAT_FORMULA)
                .matrix(matrixView)
                .daily(daily)
                .build();
    }

    // ---- 内部工具方法 ----

    private Map<String, String> sessionTitles(Collection<String> sessionIds) {
        List<String> ids = sessionIds.stream().filter(Objects::nonNull).distinct().toList();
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

    private Map<String, String> agentNames(Collection<String> sources) {
        List<String> keys = sources.stream().filter(Objects::nonNull).distinct().toList();
        if (keys.isEmpty()) {
            return Map.of();
        }
        Map<String, String> map = new HashMap<>();
        for (SubagentDefinitionEntity entity : subagentRepository.findByAgentKeyIn(keys)) {
            String name = entity.getName() == null || entity.getName().isBlank()
                    ? entity.getAgentKey() : entity.getName();
            map.put(entity.getAgentKey(), name);
        }
        return map;
    }

    private static String agentName(String source, Map<String, String> names) {
        if (source == null) {
            return "主智能体";
        }
        return names.getOrDefault(source, source);
    }

    private static String titleOf(String sessionId, Map<String, String> titles) {
        String title = titles.get(sessionId);
        if (title != null) {
            return title;
        }
        return sessionId == null || sessionId.length() <= 8 ? sessionId : sessionId.substring(0, 8);
    }

    private static double heatValue(long calls, long turns, long tokens, long users) {
        return calls * 1.0D + turns * 0.5D + (tokens / 1000D) * 0.2D + users * 2.0D;
    }

    private static String heatLevel(double index) {
        if (index < 10) {
            return "冷清";
        }
        if (index < 30) {
            return "平稳";
        }
        if (index < 60) {
            return "活跃";
        }
        return "高热";
    }

    private static double percent(long part, long total) {
        return round1(part * 100D / total);
    }

    private static double rate(long part, long total) {
        return total == 0 ? 0D : Math.round(part * 10000D / total) / 10000D;
    }

    private static double round1(double value) {
        return Math.round(value * 10D) / 10D;
    }

    private static long valueOrZero(Long value) {
        return value == null ? 0L : value;
    }

    private static long valueOrZero(Integer value) {
        return value == null ? 0L : value;
    }

    private static int normalizeDays(Integer days) {
        return days == null || days <= 0 ? DEFAULT_DAYS : Math.min(days, MAX_DAYS);
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value.trim();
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
}
