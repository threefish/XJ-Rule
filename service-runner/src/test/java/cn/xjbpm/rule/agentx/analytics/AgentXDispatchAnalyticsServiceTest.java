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
import cn.xjbpm.rule.vo.AgentXDispatchAnalyticsVO;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * 调度分析口径：已知终态作分母、REJECTED/NO_START 只进调度口径、Token 不伪造、fan-out 与覆盖率。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
class AgentXDispatchAnalyticsServiceTest {

    private AgentXDispatchRepository dispatchRepository;
    private AgentXTurnRepository turnRepository;
    private AgentXDispatchAnalyticsService service;

    @BeforeEach
    void setUp() {
        dispatchRepository = mock(AgentXDispatchRepository.class);
        turnRepository = mock(AgentXTurnRepository.class);
        service = new AgentXDispatchAnalyticsService(dispatchRepository, turnRepository,
                mock(AgentXSessionRepository.class), mock(MainAgentDefinitionRepository.class),
                mock(SubagentDefinitionRepository.class));
        when(dispatchRepository.outcomeCounts(any(), any())).thenReturn(List.of());
        when(dispatchRepository.dailyDispatch(any(), any())).thenReturn(List.of());
        when(dispatchRepository.routes(any(), any(), any())).thenReturn(List.of());
        when(dispatchRepository.routeP95(any(), any())).thenReturn(List.of());
        when(dispatchRepository.fanOut(any(), any())).thenReturn(List.of());
        when(dispatchRepository.failureReasons(any(), any(), anyInt())).thenReturn(List.of());
        when(dispatchRepository.concurrencyIntervals(any(), any(), any())).thenReturn(List.of());
        when(turnRepository.dailyTurns(any(), any())).thenReturn(List.of());
        when(turnRepository.latency(any(), any())).thenReturn(null);
        when(dispatchRepository.subLatency(any(), any())).thenReturn(null);
        when(dispatchRepository.minCohortAt()).thenReturn(LocalDateTime.of(2026, 11, 26, 10, 0));
    }

    @Test
    void normalizeDaysUsesDefaultAndCap() {
        assertEquals(7, AgentXDispatchAnalyticsService.normalizeDays(null));
        assertEquals(7, AgentXDispatchAnalyticsService.normalizeDays(0));
        assertEquals(30, AgentXDispatchAnalyticsService.normalizeDays(30));
        assertEquals(90, AgentXDispatchAnalyticsService.normalizeDays(120));
    }

    @Test
    void rateAndFanOutIndexFollowNearestRules() {
        assertEquals(0D, AgentXDispatchAnalyticsService.rate(0, 0));
        assertEquals(0.3333D, AgentXDispatchAnalyticsService.rate(1, 3));
        assertEquals(0, AgentXDispatchAnalyticsService.fanOutIndex(0));
        assertEquals(1, AgentXDispatchAnalyticsService.fanOutIndex(1));
        assertEquals(2, AgentXDispatchAnalyticsService.fanOutIndex(2));
        assertEquals(3, AgentXDispatchAnalyticsService.fanOutIndex(5));
        assertEquals(4, AgentXDispatchAnalyticsService.fanOutIndex(10));
        assertEquals(5, AgentXDispatchAnalyticsService.fanOutIndex(11));
    }

    @Test
    void peakConcurrencyEndsBeforeStartsAtSameInstantAndClipsWindow() {
        LocalDateTime since = LocalDateTime.of(2026, 11, 20, 0, 0);
        LocalDateTime until = LocalDateTime.of(2026, 11, 27, 0, 0);
        LocalDateTime boundary = LocalDateTime.of(2026, 11, 21, 10, 0);
        List<AgentXDispatchRepository.IntervalRow> intervals = new ArrayList<>();
        intervals.add(interval(boundary.minusHours(2), boundary));
        intervals.add(interval(boundary, boundary.plusHours(1)));
        intervals.add(interval(since.minusHours(5), boundary.plusMinutes(10)));
        intervals.add(interval(until.minusMinutes(10), null));

        assertEquals(2L, AgentXDispatchAnalyticsService.peakConcurrency(intervals, since, until));
    }

    @Test
    void summaryUsesKnownTerminalsAndKeepsRejectedOutOfRunDenominator() {
        AgentXDispatchRepository.DispatchTotals totals = totals();
        AgentXTurnRepository.DispatchTurnTotals turnTotals = turnTotals();
        when(dispatchRepository.totals(any(), any())).thenReturn(totals);
        when(turnRepository.dispatchTotals(any(), any())).thenReturn(turnTotals);
        when(turnRepository.latency(any(), any())).thenReturn(mainLatency());
        when(dispatchRepository.subLatency(any(), any())).thenReturn(latency(5L, 800.6, 700L, 1200L, 1600L));
        when(dispatchRepository.outcomeCounts(any(), any())).thenReturn(List.of(
                outcome("DONE", 3), outcome("ERROR", 2), outcome("REJECTED", 1), outcome(null, 2)));

        AgentXDispatchAnalyticsVO.Summary summary = service.summary(null);

        AgentXDispatchAnalyticsVO.Overview overview = summary.getOverview();
        assertEquals(8L, overview.getDispatchAttempts());
        assertEquals(6L, overview.getActualRuns());
        assertEquals(0.5D, overview.getDispatchSuccessRate());
        assertEquals(0.5D, overview.getRunSuccessRate());
        assertEquals(0.6667D, overview.getMainSuccessRate());
        assertEquals(1200L, overview.getMainAvgMs());
        assertEquals(1200L, overview.getSubP95Ms());
        assertEquals(801L, overview.getSubAvgMs());
        assertEquals(5L, overview.getSubLatencySamples());

        AgentXDispatchAnalyticsVO.OutcomePoint rejected = summary.getOutcomes().stream()
                .filter(point -> "REJECTED".equals(point.getOutcome())).findFirst().orElseThrow();
        assertEquals(6, summary.getOutcomes().stream()
                .filter(point -> !"RUNNING".equals(point.getOutcome())
                        && !"UNKNOWN".equals(point.getOutcome()))
                .mapToLong(AgentXDispatchAnalyticsVO.OutcomePoint::getCount).sum());
        assertEquals(16.7D, rejected.getShare());
        AgentXDispatchAnalyticsVO.OutcomePoint running = summary.getOutcomes().stream()
                .filter(point -> "RUNNING".equals(point.getOutcome())).findFirst().orElseThrow();
        assertEquals(2L, running.getCount());
        assertEquals(0D, running.getShare());

        AgentXDispatchAnalyticsVO.Coverage coverage = summary.getCoverage();
        assertEquals(0.5D, coverage.getLinkRate());
        assertEquals(0.8333D, coverage.getSubTokenCoverage());
        assertEquals(1D, coverage.getMainIdentityRate());
        assertEquals(0.75D, coverage.getMainTokenSplitRate());
        assertEquals(-100L, coverage.getTokenReconcileDiff());
        assertEquals(1L, coverage.getAmbiguousCount());
        assertEquals(1L, coverage.getUnlinkedRuns());
        assertEquals(false, coverage.isHistoryBackfilled());
        assertEquals(7, summary.getMeta().getDays());
    }

    @Test
    void fanOutCountsTurnsWithoutDispatchAsZeroButKeepsAveragePerTurn() {
        when(dispatchRepository.totals(any(), any())).thenReturn(totals());
        when(turnRepository.dispatchTotals(any(), any())).thenReturn(turnTotals());
        when(dispatchRepository.fanOut(any(), any())).thenReturn(List.of(fanOut("t1", 1), fanOut("t2", 3)));

        AgentXDispatchAnalyticsVO.FanOutStats fanOut = service.summary(7).getFanOut();

        assertEquals(1.5D, fanOut.getAverage());
        assertEquals(3L, fanOut.getMax());
        assertEquals(2L, fanOut.getTurnsWithDispatch());
        assertEquals(2L, fanOut.getTurnsWithoutDispatch());
        assertEquals(2L, fanOut.getDistribution().get(0).getCount());
        assertEquals(1L, fanOut.getDistribution().get(1).getCount());
        assertEquals(1L, fanOut.getDistribution().get(3).getCount());
    }

    @Test
    void trendFillsEveryDayInWindow() {
        LocalDate day1 = LocalDate.now().minusDays(2);
        LocalDate day2 = LocalDate.now().minusDays(1);
        when(dispatchRepository.totals(any(), any())).thenReturn(totals());
        when(turnRepository.dispatchTotals(any(), any())).thenReturn(turnTotals());
        when(turnRepository.dailyTurns(any(), any())).thenReturn(List.of(
                turnDay(java.sql.Date.valueOf(day1), 2)));
        when(dispatchRepository.dailyDispatch(any(), any())).thenReturn(List.of(
                day(java.sql.Date.valueOf(day2), 4, 4, 2, 1, 1)));

        List<AgentXDispatchAnalyticsVO.TrendPoint> trend = service.summary(7).getTrend();

        assertTrue(trend.size() >= 3);
        AgentXDispatchAnalyticsVO.TrendPoint first = trend.stream()
                .filter(point -> day1.toString().equals(point.getDay())).findFirst().orElseThrow();
        assertEquals(2L, first.getMainRuns());
        AgentXDispatchAnalyticsVO.TrendPoint second = trend.stream()
                .filter(point -> day2.toString().equals(point.getDay())).findFirst().orElseThrow();
        assertEquals(4L, second.getDispatchAttempts());
        assertEquals(1L, second.getDone());
        assertEquals(1L, second.getFailed());
    }

    private static AgentXDispatchRepository.IntervalRow interval(LocalDateTime start, LocalDateTime end) {
        return new AgentXDispatchRepository.IntervalRow() {
            @Override
            public LocalDateTime getStartedAt() {
                return start;
            }

            @Override
            public LocalDateTime getEndedAt() {
                return end;
            }
        };
    }

    private static AgentXDispatchRepository.OutcomeRow outcome(String code, long count) {
        return new AgentXDispatchRepository.OutcomeRow() {
            @Override
            public String getOutcome() {
                return code;
            }

            @Override
            public long getCount() {
                return count;
            }
        };
    }

    private static AgentXDispatchRepository.FanOutRow fanOut(String turnId, long runs) {
        return new AgentXDispatchRepository.FanOutRow() {
            @Override
            public String getTurnId() {
                return turnId;
            }

            @Override
            public long getTotal() {
                return runs;
            }

            @Override
            public Long getRuns() {
                return runs;
            }
        };
    }

    private static AgentXDispatchRepository.DayRow day(Object day, long total, long attempts, long runs,
                                                       long done, long failed) {
        return new AgentXDispatchRepository.DayRow() {
            @Override
            public Object getDay() {
                return day;
            }

            @Override
            public long getTotal() {
                return total;
            }

            @Override
            public Long getAttempts() {
                return attempts;
            }

            @Override
            public Long getRuns() {
                return runs;
            }

            @Override
            public Long getDone() {
                return done;
            }

            @Override
            public Long getFailed() {
                return failed;
            }
        };
    }

    private static AgentXTurnRepository.TurnDayRow turnDay(Object day, long turns) {
        return new AgentXTurnRepository.TurnDayRow() {
            @Override
            public Object getDay() {
                return day;
            }

            @Override
            public long getTurns() {
                return turns;
            }

            @Override
            public Long getTokensIn() {
                return 0L;
            }

            @Override
            public Long getTokensOut() {
                return 0L;
            }
        };
    }

    private static AgentXTurnRepository.DispatchLatencyRow mainLatency() {
        return new AgentXTurnRepository.DispatchLatencyRow() {
            @Override
            public Long getSamples() {
                return 3L;
            }

            @Override
            public Double getAvgMs() {
                return 1200.4;
            }

            @Override
            public Long getP50() {
                return 1000L;
            }

            @Override
            public Long getP95() {
                return 1500L;
            }

            @Override
            public Long getP99() {
                return 2000L;
            }
        };
    }

    private static AgentXDispatchRepository.LatencyRow latency(long samples, double avg, long p50,
                                                              long p95, long p99) {
        return new AgentXDispatchRepository.LatencyRow() {
            @Override
            public Long getSamples() {
                return samples;
            }

            @Override
            public Double getAvgMs() {
                return avg;
            }

            @Override
            public Long getP50() {
                return p50;
            }

            @Override
            public Long getP95() {
                return p95;
            }

            @Override
            public Long getP99() {
                return p99;
            }
        };
    }

    private static AgentXDispatchRepository.DispatchTotals totals() {
        return new AgentXDispatchRepository.DispatchTotals() {
            @Override
            public long getTotal() {
                return 10;
            }

            @Override
            public Long getAttempts() {
                return 8L;
            }

            @Override
            public Long getRuns() {
                return 6L;
            }

            @Override
            public Long getDispatchDone() {
                return 3L;
            }

            @Override
            public Long getDispatchKnown() {
                return 6L;
            }

            @Override
            public Long getRunDone() {
                return 2L;
            }

            @Override
            public Long getRunKnown() {
                return 4L;
            }

            @Override
            public Long getOpen() {
                return 2L;
            }

            @Override
            public Long getInferred() {
                return 4L;
            }

            @Override
            public Long getAmbiguous() {
                return 1L;
            }

            @Override
            public Long getUnlinkedRuns() {
                return 1L;
            }

            @Override
            public Long getUnknownOutcomes() {
                return 1L;
            }

            @Override
            public Long getConflicts() {
                return 1L;
            }

            @Override
            public Long getTokensIn() {
                return 500L;
            }

            @Override
            public Long getTokensOut() {
                return 100L;
            }

            @Override
            public Long getRunTokenSamples() {
                return 5L;
            }
        };
    }

    private static AgentXTurnRepository.DispatchTurnTotals turnTotals() {
        return new AgentXTurnRepository.DispatchTurnTotals() {
            @Override
            public long getTurns() {
                return 4;
            }

            @Override
            public Long getTokensIn() {
                return 1000L;
            }

            @Override
            public Long getTokensOut() {
                return 200L;
            }

            @Override
            public Long getDoneTurns() {
                return 2L;
            }

            @Override
            public Long getTerminalTurns() {
                return 3L;
            }

            @Override
            public Long getMainTokensIn() {
                return 600L;
            }

            @Override
            public Long getMainTokensOut() {
                return 100L;
            }

            @Override
            public Long getSplitTurns() {
                return 3L;
            }

            @Override
            public Long getIdentityTurns() {
                return 4L;
            }
        };
    }
}