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
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 智能助手 运行指标。
 * <p>
 * 成功率只按已结束轮次计算（DONE / 已终结总数），挂起与运行中不计入分母；
 * 时延取已结束轮次的创建到结束总耗时（经历挂起再恢复的轮次包含挂起时间）；token 为父代理 + 子代理汇总。
 * 工具错误率来自 {@code tool_result_end} 事件，ERROR 计错误、DENIED 单列。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class AgentXMetricsService {

    static final int DEFAULT_DAYS = 7;
    static final int MAX_DAYS = 90;
    static final int MAX_ROWS = 20000;

    private final AgentXTurnRepository turnRepository;
    private final AgentXEventRepository eventRepository;

    public AgentXMetricsVO.Summary summary(Integer days) {
        int window = days == null || days <= 0 ? DEFAULT_DAYS : Math.min(days, MAX_DAYS);
        LocalDateTime since = LocalDateTime.now().minusDays(window);
        List<AgentXTurnRepository.MetricsRow> rows =
                turnRepository.findMetricsSince(since, PageRequest.of(0, MAX_ROWS));

        Map<String, Long> byStatus = new LinkedHashMap<>();
        for (String status : List.of(AgentXTurnEntity.STATUS_RUNNING, AgentXTurnEntity.STATUS_DONE,
                AgentXTurnEntity.STATUS_ERROR, AgentXTurnEntity.STATUS_CANCELLED,
                AgentXTurnEntity.STATUS_INTERRUPTED, AgentXTurnEntity.STATUS_SUSPENDED)) {
            byStatus.put(status, 0L);
        }
        long tokensIn = 0;
        long tokensOut = 0;
        long latencySum = 0;
        long latencyCount = 0;
        for (AgentXTurnRepository.MetricsRow row : rows) {
            String status = row.getStatus() == null ? "" : row.getStatus();
            byStatus.merge(status, 1L, Long::sum);
            tokensIn += valueOrZero(row.getTokensIn());
            tokensOut += valueOrZero(row.getTokensOut());
            if (isTerminal(status) && row.getCreateTime() != null && row.getFinishedAt() != null) {
                long millis = Duration.between(row.getCreateTime(), row.getFinishedAt()).toMillis();
                if (millis >= 0) {
                    latencySum += millis;
                    latencyCount++;
                }
            }
        }
        long terminalTurns = byStatus.getOrDefault(AgentXTurnEntity.STATUS_DONE, 0L)
                + byStatus.getOrDefault(AgentXTurnEntity.STATUS_ERROR, 0L)
                + byStatus.getOrDefault(AgentXTurnEntity.STATUS_CANCELLED, 0L)
                + byStatus.getOrDefault(AgentXTurnEntity.STATUS_INTERRUPTED, 0L);
        long doneTurns = byStatus.getOrDefault(AgentXTurnEntity.STATUS_DONE, 0L);

        long toolCalls = eventRepository.countToolResults(since);
        long toolErrors = eventRepository.countToolResultsWithState(since, statePattern("ERROR"));
        long toolDenied = eventRepository.countToolResultsWithState(since, statePattern("DENIED"));

        AgentXMetricsVO.Summary summary = new AgentXMetricsVO.Summary();
        summary.setDays(window);
        summary.setSince(since);
        summary.setTotalTurns(rows.size());
        summary.setTruncated(rows.size() >= MAX_ROWS);
        summary.setByStatus(byStatus);
        summary.setTerminalTurns(terminalTurns);
        summary.setSuccessRate(rate(doneTurns, terminalTurns));
        summary.setAvgDurationMs(latencyCount == 0 ? 0L : latencySum / latencyCount);
        summary.setTokensIn(tokensIn);
        summary.setTokensOut(tokensOut);
        summary.setToolCalls(toolCalls);
        summary.setToolErrors(toolErrors);
        summary.setToolDenied(toolDenied);
        summary.setToolErrorRate(rate(toolErrors, toolCalls));
        return summary;
    }

    private static String statePattern(String state) {
        return "%\"state\":\"" + state + "\"%";
    }

    private static boolean isTerminal(String status) {
        return AgentXTurnEntity.STATUS_DONE.equals(status)
                || AgentXTurnEntity.STATUS_ERROR.equals(status)
                || AgentXTurnEntity.STATUS_CANCELLED.equals(status)
                || AgentXTurnEntity.STATUS_INTERRUPTED.equals(status);
    }

    private static long valueOrZero(Long value) {
        return value == null ? 0L : value;
    }

    private static double rate(long part, long total) {
        return total == 0 ? 0D : Math.round(part * 10000D / total) / 10000D;
    }
}
