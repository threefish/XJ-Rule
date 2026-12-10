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

import cn.xjbpm.rule.constant.TimeFormats;
import com.fasterxml.jackson.annotation.JsonFormat;
import lombok.Builder;
import lombok.Data;

import java.time.LocalDateTime;
import java.util.List;

/**
 * 主/子智能体调度分析视图。
 * <p>
 * 只统计采集上线后的结构化事实；Token 未观测保持空值，不返回价格或金额字段。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
@Data
public class AgentXDispatchAnalyticsVO {

    @Data
    @Builder
    public static class Summary {

        private Meta meta;

        private Overview overview;

        /** 调度终态分布；未终态单列 RUNNING，不进成功率分母 */
        private List<OutcomePoint> outcomes;

        private List<TrendPoint> trend;

        /** 主智能体 → 子智能体路由 TOP N */
        private List<RouteRow> routes;

        private FanOutStats fanOut;

        private List<FailureReason> failureReasons;

        private Coverage coverage;
    }

    @Data
    @Builder
    public static class Meta {

        private int days;

        @JsonFormat(pattern = TimeFormats.DATE_TIME_PATTERN, timezone = TimeFormats.ZONE_GMT8)
        private LocalDateTime since;

        @JsonFormat(pattern = TimeFormats.DATE_TIME_PATTERN, timezone = TimeFormats.ZONE_GMT8)
        private LocalDateTime until;

        private String timezone;

        @JsonFormat(pattern = TimeFormats.DATE_TIME_PATTERN, timezone = TimeFormats.ZONE_GMT8)
        private LocalDateTime generatedAt;
    }

    @Data
    @Builder
    public static class Overview {

        private long mainRuns;

        private long mainTerminalRuns;

        private long mainDoneRuns;

        private double mainSuccessRate;

        private long mainAvgMs;

        private long mainP50Ms;

        private long mainP95Ms;

        private long mainP99Ms;

        private long mainLatencySamples;

        private long subAvgMs;

        private long subP50Ms;

        private long subP95Ms;

        private long subP99Ms;

        private long subLatencySamples;

        /** 有父 spawn 请求的调度尝试数 */
        private long dispatchAttempts;

        /** started_at 非空的调度数 */
        private long actualRuns;

        private long dispatchKnown;

        private long dispatchDone;

        private double dispatchSuccessRate;

        private long runKnown;

        private long runDone;

        private double runSuccessRate;

        private long openDispatches;

        private long mainTokensIn;

        private long mainTokensOut;

        private long subTokensIn;

        private long subTokensOut;

        private long tokensIn;

        private long tokensOut;

        private long peakConcurrency;
    }

    @Data
    @Builder
    public static class OutcomePoint {

        private String outcome;

        private String label;

        private long count;

        private double share;
    }

    @Data
    @Builder
    public static class TrendPoint {

        private String day;

        private long mainRuns;

        private long dispatchAttempts;

        private long actualRuns;

        private long done;

        private long failed;
    }

    @Data
    @Builder
    public static class RouteRow {

        private Long mainAgentId;

        private String mainAgentName;

        private String agentKey;

        private String agentName;

        private long dispatchAttempts;

        private long actualRuns;

        private long done;

        private long failed;

        private double successRate;

        private long p95Ms;

        private long tokensIn;

        private long tokensOut;
    }

    @Data
    @Builder
    public static class FanOutStats {

        private double average;

        private long max;

        private long turnsWithDispatch;

        private long turnsWithoutDispatch;

        private List<FanOutBucket> distribution;
    }

    @Data
    @Builder
    public static class FanOutBucket {

        private String label;

        private long count;
    }

    @Data
    @Builder
    public static class FailureReason {

        private String code;

        private String label;

        private long count;

        private double share;

        private String sample;
    }

    @Data
    @Builder
    public static class Coverage {

        @JsonFormat(pattern = TimeFormats.DATE_TIME_PATTERN, timezone = TimeFormats.ZONE_GMT8)
        private LocalDateTime dataSince;

        private boolean historyBackfilled;

        private double mainIdentityRate;

        private double mainTokenSplitRate;

        private double linkRate;

        private double subTokenCoverage;

        private long tokenReconcileDiff;

        private long ambiguousCount;

        private long unlinkedRuns;

        private long unknownOutcomes;

        private long conflictCount;
    }

    @Data
    @Builder
    public static class RunPage {

        private List<RunRow> items;

        private long total;

        private int page;

        private int pageSize;
    }

    @Data
    @Builder
    public static class RunRow {

        private String dispatchId;

        private String turnId;

        private String sessionId;

        private String sessionTitle;

        private Long mainAgentId;

        private String mainAgentName;

        private String agentKey;

        private String agentName;

        private String runId;

        private String linkStatus;

        private String outcome;

        private String terminalAuthority;

        private boolean everBlocked;

        private boolean conflictFlag;

        @JsonFormat(pattern = TimeFormats.DATE_TIME_PATTERN, timezone = TimeFormats.ZONE_GMT8)
        private LocalDateTime requestedAt;

        @JsonFormat(pattern = TimeFormats.DATE_TIME_PATTERN, timezone = TimeFormats.ZONE_GMT8)
        private LocalDateTime startedAt;

        @JsonFormat(pattern = TimeFormats.DATE_TIME_PATTERN, timezone = TimeFormats.ZONE_GMT8)
        private LocalDateTime endedAt;

        @JsonFormat(pattern = TimeFormats.DATE_TIME_PATTERN, timezone = TimeFormats.ZONE_GMT8)
        private LocalDateTime terminalAt;

        private Long durationMs;

        private Long dispatchDurationMs;

        private Long tokensIn;

        private Long tokensOut;

        private Integer toolCalls;

        private String errorCode;

        private String errorMessage;
    }

    @Data
    public static class DispatchQuery {

        private Integer days;

        private Long mainAgentId;

        private String agentKey;

        private String outcome;

        private String sessionId;

        private String linkStatus;

        private Integer page;

        private Integer pageSize;
    }
}