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
package cn.xjbpm.rule.repository.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.Table;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.LocalDateTime;

/**
 * 子智能体调度事实：一次调度尝试一行，供主/子智能体调度分析聚合。
 * <p>
 * 父 {@code agent_spawn} 工具 SUCCESS 不等于子运行成功，因此父工具结果与子 AgentEnd 各记权威字段，
 * 冲突时置 UNKNOWN 并保留 {@code conflict_flag}。框架未提供父 toolCallId 到 runId 的精确字段，
 * 关联只做唯一候选推断，多候选标记 AMBIGUOUS，不猜。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
@Entity
@Table(name = "agentx_dispatch", indexes = {
        @Index(name = "uk_agentx_dispatch_spawn", columnList = "turn_id,parent_spawn_tool_call_id", unique = true),
        @Index(name = "uk_agentx_dispatch_run", columnList = "turn_id,framework_run_id", unique = true),
        @Index(name = "uk_agentx_dispatch_start_seq", columnList = "start_event_seq", unique = true),
        @Index(name = "idx_agentx_dispatch_cohort", columnList = "cohort_at"),
        @Index(name = "idx_agentx_dispatch_turn", columnList = "turn_id"),
        @Index(name = "idx_agentx_dispatch_agent", columnList = "agent_key,cohort_at"),
        @Index(name = "idx_agentx_dispatch_main", columnList = "resolved_main_agent_id,cohort_at"),
        @Index(name = "idx_agentx_dispatch_window", columnList = "started_at,ended_at"),
        @Index(name = "idx_agentx_dispatch_open", columnList = "run_status,update_time")
})
@Data
@NoArgsConstructor
public class AgentXDispatchEntity {

    public static final String DISPATCH_REQUESTED = "REQUESTED";

    public static final String DISPATCH_ACCEPTED = "ACCEPTED";

    public static final String DISPATCH_REJECTED = "REJECTED";

    public static final String DISPATCH_UNKNOWN = "UNKNOWN";

    public static final String RUN_NOT_STARTED = "NOT_STARTED";

    public static final String RUN_RUNNING = "RUNNING";

    public static final String RUN_BLOCKED = "BLOCKED";

    public static final String RUN_DONE = "DONE";

    public static final String RUN_EMPTY = "EMPTY";

    public static final String RUN_ERROR = "ERROR";

    public static final String RUN_TIMEOUT = "TIMEOUT";

    public static final String RUN_CANCELLED = "CANCELLED";

    public static final String RUN_INTERRUPTED = "INTERRUPTED";

    public static final String RUN_UNKNOWN = "UNKNOWN";

    public static final String OUTCOME_DONE = "DONE";

    public static final String OUTCOME_EMPTY = "EMPTY";

    public static final String OUTCOME_ERROR = "ERROR";

    public static final String OUTCOME_TIMEOUT = "TIMEOUT";

    public static final String OUTCOME_CANCELLED = "CANCELLED";

    public static final String OUTCOME_INTERRUPTED = "INTERRUPTED";

    public static final String OUTCOME_REJECTED = "REJECTED";

    public static final String OUTCOME_NO_START = "NO_START";

    public static final String OUTCOME_UNKNOWN = "UNKNOWN";

    public static final String AUTHORITY_PARENT_RESULT = "PARENT_RESULT";

    public static final String AUTHORITY_AGENT_END = "AGENT_END";

    public static final String AUTHORITY_TURN_FINISH = "TURN_FINISH";

    public static final String AUTHORITY_STARTUP_RECOVERY = "STARTUP_RECOVERY";

    public static final String LINK_INFERRED = "INFERRED";

    public static final String LINK_UNLINKED = "UNLINKED";

    public static final String LINK_AMBIGUOUS = "AMBIGUOUS";

    public static final String LINK_NONE = "NONE";

    @Id
    @Column(name = "dispatch_id", nullable = false, length = 36)
    private String dispatchId;

    @Column(name = "session_id", nullable = false, length = 36)
    private String sessionId;

    @Column(name = "turn_id", nullable = false, length = 36)
    private String turnId;

    @Column(name = "owner_id", length = 64)
    private String ownerId;

    /** 实际生效的主智能体；回退默认时为空 */
    @Column(name = "resolved_main_agent_id")
    private Long resolvedMainAgentId;

    @Column(name = "agent_key", length = 64)
    private String agentKey;

    /** 写入时快照，避免子代理改名后历史统计漂移 */
    @Column(name = "agent_name", length = 128)
    private String agentName;

    /** 框架侧子运行 ID（replyId）；未观测为空，不伪造 */
    @Column(name = "framework_run_id", length = 64)
    private String frameworkRunId;

    @Column(name = "child_session_id", length = 64)
    private String childSessionId;

    /** 事件 source 原值，仅诊断，不作为身份 */
    @Column(name = "source_raw", length = 128)
    private String sourceRaw;

    @Column(name = "depth", nullable = false)
    private Integer depth = 1;

    @Column(name = "parent_spawn_tool_call_id", length = 64)
    private String parentSpawnToolCallId;

    @Column(name = "link_status", nullable = false, length = 16)
    private String linkStatus = LINK_NONE;

    @Column(name = "parent_result_ambiguous", nullable = false)
    private Boolean parentResultAmbiguous = Boolean.FALSE;

    @Column(name = "dispatch_status", nullable = false, length = 16)
    private String dispatchStatus = DISPATCH_UNKNOWN;

    @Column(name = "run_status", nullable = false, length = 16)
    private String runStatus = RUN_NOT_STARTED;

    @Column(name = "terminal_outcome", length = 16)
    private String terminalOutcome;

    @Column(name = "terminal_authority", length = 24)
    private String terminalAuthority;

    @Column(name = "ever_blocked", nullable = false)
    private Boolean everBlocked = Boolean.FALSE;

    @Column(name = "conflict_flag", nullable = false)
    private Boolean conflictFlag = Boolean.FALSE;

    @Column(name = "parent_tool_state", length = 16)
    private String parentToolState;

    @Column(name = "parent_result_status", length = 32)
    private String parentResultStatus;

    @Column(name = "requested_at")
    private LocalDateTime requestedAt;

    @Column(name = "started_at")
    private LocalDateTime startedAt;

    @Column(name = "ended_at")
    private LocalDateTime endedAt;

    @Column(name = "terminal_at")
    private LocalDateTime terminalAt;

    @Column(name = "cohort_at", nullable = false)
    private LocalDateTime cohortAt;

    @Column(name = "duration_ms")
    private Long durationMs;

    @Column(name = "dispatch_duration_ms")
    private Long dispatchDurationMs;

    /** 子运行输入 Token；未观测为空，不填 0 */
    @Column(name = "tokens_in")
    private Long tokensIn;

    @Column(name = "tokens_out")
    private Long tokensOut;

    @Column(name = "tool_calls")
    private Integer toolCalls;

    @Column(name = "error_code", length = 64)
    private String errorCode;

    @Column(name = "error_message", length = 1000)
    private String errorMessage;

    @Column(name = "request_event_seq")
    private Long requestEventSeq;

    @Column(name = "start_event_seq")
    private Long startEventSeq;

    @Column(name = "end_event_seq")
    private Long endEventSeq;

    @Column(name = "parent_result_event_seq")
    private Long parentResultEventSeq;

    @Column(name = "last_usage_event_seq")
    private Long lastUsageEventSeq;

    @Column(name = "revision", nullable = false)
    private Integer revision = 0;

    @Column(name = "create_time", nullable = false)
    private LocalDateTime createTime;

    @Column(name = "update_time", nullable = false)
    private LocalDateTime updateTime;
}