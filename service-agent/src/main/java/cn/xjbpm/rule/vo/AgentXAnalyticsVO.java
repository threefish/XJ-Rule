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
import java.util.Map;

/**
 * 智能助手使用分析视图。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
@Data
public class AgentXAnalyticsVO {

    private Meta meta;

    private Overview overview;

    private List<TrendPoint> trend;

    private List<ToolRow> tools;

    /** 失败次数最多的工具（错误 + 拒绝） */
    private List<ToolRow> failedTools;

    /** 失败原因分布（按原因码聚合） */
    private List<FailureReasonRow> failureReasons;

    private List<AgentRow> agents;

    private List<SessionRow> sessions;

    private List<OwnerRow> owners;

    private DurationStats duration;

    private HeatStats heat;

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

        private long toolCalls;

        private long successCalls;

        private long errorCalls;

        private long deniedCalls;

        private double failureRate;

        private double successRate;

        private long avgExecMs;

        private long p95ApproxMs;

        private long maxExecMs;

        private long turns;

        private long doneTurns;

        private double turnSuccessRate;

        private long tokensIn;

        private long tokensOut;

        private long tokensTotal;

        private long activeUsers;

        private long activeSessions;
    }

    @Data
    @Builder
    public static class TrendPoint {

        private String day;

        private long calls;

        private long success;

        private long errors;

        private long denied;

        private long avgExecMs;

        private long turns;

        private long tokensTotal;

        private double heatIndex;
    }

    @Data
    @Builder
    public static class ToolRow {

        private String toolName;

        /** 后端生成的中文短名 */
        private String toolLabel;

        private long calls;

        private long success;

        private long errors;

        private long denied;

        private long avgExecMs;

        private long maxExecMs;

        private double share;
    }

    @Data
    @Builder
    public static class FailureReasonRow {

        private String code;

        /** 原因码对应的中文说明 */
        private String label;

        private long count;

        private double share;

        /** 代表性命中消息，便于定位具体报错 */
        private String sample;
    }

    @Data
    @Builder
    public static class AgentRow {

        private String source;

        private String agentName;

        private long calls;

        private long errors;

        private long denied;

        private long avgExecMs;
    }

    @Data
    @Builder
    public static class SessionRow {

        private String sessionId;

        private String sessionTitle;

        private String ownerId;

        private long calls;

        private long errors;

        private long denied;

        private long avgExecMs;

        @JsonFormat(pattern = TimeFormats.DATE_TIME_PATTERN, timezone = TimeFormats.ZONE_GMT8)
        private LocalDateTime lastAt;
    }

    @Data
    @Builder
    public static class OwnerRow {

        private String ownerId;

        private long calls;

        private long errors;

        private long denied;

        private long avgExecMs;
    }

    @Data
    @Builder
    public static class DurationStats {

        private long avgExecMs;

        private long p95ApproxMs;

        private boolean approx;

        private List<Bucket> buckets;
    }

    @Data
    @Builder
    public static class Bucket {

        private String label;

        private long fromMs;

        private long toMs;

        private long count;
    }

    @Data
    @Builder
    public static class HeatStats {

        /** 日均加权热度（原始分值，非归一化），等级阈值 10/30/60 */
        private double index;

        private String level;

        private double avgDaily;

        private String peakDay;

        private double peakValue;

        private Map<String, Object> weights;

        private String formula;

        private List<List<Long>> matrix;

        private List<HeatDay> daily;
    }

    @Data
    @Builder
    public static class HeatDay {

        private String day;

        private double value;
    }

    @Data
    @Builder
    public static class ToolCallPage {

        private List<ToolCallRow> items;

        private long total;

        private int page;

        private int pageSize;
    }

    @Data
    @Builder
    public static class ToolCallRow {

        private Long id;

        @JsonFormat(pattern = TimeFormats.DATE_TIME_PATTERN, timezone = TimeFormats.ZONE_GMT8)
        private LocalDateTime startedAt;

        private String toolName;

        /** 后端生成的中文短名 */
        private String toolLabel;

        private String source;

        private String agentName;

        private String sessionId;

        private String sessionTitle;

        private String state;

        /** 失败原因码，成功调用为空 */
        private String errorCode;

        /** 失败原因码的中文说明，成功调用为空 */
        private String errorLabel;

        /** 失败原因摘要，成功调用为空 */
        private String errorMessage;

        private Integer execMs;

        private Long totalMs;

        private Integer argsChars;

        private Integer resultChars;
    }

    @Data
    public static class WindowRequest {

        private Integer days;
    }

    @Data
    public static class ToolCallQuery extends WindowRequest {

        private String toolName;

        private String state;

        private String source;

        private String sessionId;

        /** true=只看失败（错误 + 拒绝） */
        private Boolean failedOnly;

        private Integer page;

        private Integer pageSize;
    }
}
