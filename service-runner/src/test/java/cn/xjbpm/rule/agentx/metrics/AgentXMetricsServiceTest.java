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
package cn.xjbpm.rule.agentx.metrics;

import cn.xjbpm.rule.repository.AgentXEventRepository;
import cn.xjbpm.rule.repository.AgentXTurnRepository;
import cn.xjbpm.rule.repository.entity.AgentXTurnEntity;
import cn.xjbpm.rule.vo.AgentXMetricsVO;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 指标口径：成功率只算已结束轮次、时延按已结束轮次的创建到结束跨度、token 汇总、工具错误率。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
class AgentXMetricsServiceTest {

    private static final LocalDateTime BASE = LocalDateTime.of(2026, 11, 1, 10, 0);

    private AgentXTurnRepository turnRepository;
    private AgentXEventRepository eventRepository;
    private AgentXMetricsService service;

    @BeforeEach
    void setUp() {
        turnRepository = mock(AgentXTurnRepository.class);
        eventRepository = mock(AgentXEventRepository.class);
        service = new AgentXMetricsService(turnRepository, eventRepository);
    }

    @Test
    void summaryComputesRatesLatencyTokensAndToolErrors() {
        List<AgentXTurnRepository.MetricsRow> rows = List.of(
                row(AgentXTurnEntity.STATUS_DONE, 100L, 50L, BASE, BASE.plusSeconds(10)),
                row(AgentXTurnEntity.STATUS_ERROR, 20L, 10L, BASE, BASE.plusSeconds(4)),
                row(AgentXTurnEntity.STATUS_CANCELLED, 0L, 0L, BASE, BASE.plusSeconds(2)),
                row(AgentXTurnEntity.STATUS_INTERRUPTED, 0L, 0L, BASE, null),
                row(AgentXTurnEntity.STATUS_SUSPENDED, 5L, 5L, BASE, null),
                row(AgentXTurnEntity.STATUS_RUNNING, 0L, 0L, BASE, null));
        when(turnRepository.findMetricsSince(any(), any())).thenReturn(rows);
        when(eventRepository.countToolResults(any())).thenReturn(10L);
        when(eventRepository.countToolResultsWithState(any(), anyString())).thenAnswer(invocation -> {
            String pattern = invocation.getArgument(1);
            return pattern.contains("ERROR") ? 1L : pattern.contains("DENIED") ? 2L : 0L;
        });

        AgentXMetricsVO.Summary summary = service.summary(7);

        assertEquals(6L, summary.getTotalTurns());
        assertEquals(4L, summary.getTerminalTurns());
        assertEquals(0.25, summary.getSuccessRate(), 0.0001);
        assertEquals(5333L, summary.getAvgDurationMs());
        assertEquals(125L, summary.getTokensIn());
        assertEquals(65L, summary.getTokensOut());
        assertEquals(10L, summary.getToolCalls());
        assertEquals(1L, summary.getToolErrors());
        assertEquals(2L, summary.getToolDenied());
        assertEquals(0.1, summary.getToolErrorRate(), 0.0001);
        Map<String, Long> byStatus = summary.getByStatus();
        assertEquals(1L, byStatus.get(AgentXTurnEntity.STATUS_DONE));
        assertEquals(1L, byStatus.get(AgentXTurnEntity.STATUS_SUSPENDED));
        assertEquals(6L, byStatus.values().stream().mapToLong(Long::longValue).sum());
        assertFalse(summary.isTruncated());
    }

    @Test
    void emptyWindowYieldsZeroRates() {
        when(turnRepository.findMetricsSince(any(), any())).thenReturn(List.of());
        when(eventRepository.countToolResults(any())).thenReturn(0L);

        AgentXMetricsVO.Summary summary = service.summary(7);

        assertEquals(0.0, summary.getSuccessRate(), 0.0001);
        assertEquals(0L, summary.getAvgDurationMs());
        assertEquals(0.0, summary.getToolErrorRate(), 0.0001);
        assertEquals(0L, summary.getToolErrors());
    }

    @Test
    void windowDefaultsAndClamps() {
        when(turnRepository.findMetricsSince(any(), any())).thenReturn(List.of());
        when(eventRepository.countToolResults(any())).thenReturn(0L);

        AgentXMetricsVO.Summary defaulted = service.summary(null);
        assertEquals(7, defaulted.getDays());
        assertSinceAroundDaysAgo(7);

        AgentXMetricsVO.Summary zeroed = service.summary(0);
        assertEquals(7, zeroed.getDays());

        AgentXMetricsVO.Summary clamped = service.summary(365);
        assertEquals(90, clamped.getDays());
        assertSinceAroundDaysAgo(90);
        assertNotNull(clamped.getSince());
    }

    private void assertSinceAroundDaysAgo(int days) {
        ArgumentCaptor<LocalDateTime> since = ArgumentCaptor.forClass(LocalDateTime.class);
        verify(turnRepository, org.mockito.Mockito.atLeastOnce()).findMetricsSince(since.capture(), any());
        LocalDateTime expected = LocalDateTime.now().minusDays(days);
        LocalDateTime actual = since.getValue();
        assertTrue(actual.isAfter(expected.minusMinutes(1)) && actual.isBefore(expected.plusMinutes(1)),
                "since 应为 " + days + " 天前，实际 " + actual);
    }

    private AgentXTurnRepository.MetricsRow row(String status, Long tokensIn, Long tokensOut,
                                               LocalDateTime createTime, LocalDateTime finishedAt) {
        AgentXTurnRepository.MetricsRow row = mock(AgentXTurnRepository.MetricsRow.class);
        when(row.getStatus()).thenReturn(status);
        when(row.getTokensIn()).thenReturn(tokensIn);
        when(row.getTokensOut()).thenReturn(tokensOut);
        when(row.getCreateTime()).thenReturn(createTime);
        when(row.getFinishedAt()).thenReturn(finishedAt);
        return row;
    }
}
