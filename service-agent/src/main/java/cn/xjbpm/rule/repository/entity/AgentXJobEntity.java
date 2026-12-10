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
import jakarta.persistence.Lob;
import jakarta.persistence.Table;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.LocalDateTime;

/**
 * 等待/定时作业。
 * <p>
 * WAIT 由 {@code wait_for} 外部工具在挂起前登记，扫描器按间隔执行探针，条件满足后恢复
 * 创建它的同一轮次；SCHEDULE 由 {@code schedule_task} 登记，到点后在同一会话里新起一轮。
 * 归属、模型与轮次都随作业保存，进程重启后不依赖任何内存状态即可继续。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
@Entity
@Table(name = "agentx_job", indexes = {
        @Index(name = "idx_agentx_job_scan", columnList = "kind,status,next_check_at"),
        @Index(name = "idx_agentx_job_session", columnList = "session_id,create_time")
})
@Data
@NoArgsConstructor
public class AgentXJobEntity {

    public static final String KIND_WAIT = "WAIT";
    public static final String KIND_SCHEDULE = "SCHEDULE";

    /** 等待探针中 */
    public static final String STATUS_WAITING = "WAITING";
    /** 等待到点触发 */
    public static final String STATUS_SCHEDULED = "SCHEDULED";
    /** 已被扫描器抢占，正在探测或恢复 */
    public static final String STATUS_RESUMING = "RESUMING";
    public static final String STATUS_DONE = "DONE";
    public static final String STATUS_FAILED = "FAILED";
    public static final String STATUS_CANCELLED = "CANCELLED";

    public static final String TAG_SATISFIED = "satisfied";
    public static final String TAG_FAIL_IF = "failIf";
    public static final String TAG_DEADLINE = "deadline";
    public static final String TAG_MAX_PROBES = "maxProbes";
    public static final String TAG_PROBE_ERROR = "probeError";
    public static final String TAG_CONDITION_INVALID = "conditionInvalid";
    public static final String TAG_CANCELLED = "cancelled";

    @Id
    @Column(name = "job_id", length = 36)
    private String jobId;

    @Column(name = "session_id", nullable = false, length = 36)
    private String sessionId;

    @Column(name = "owner_id", nullable = false, length = 64)
    private String ownerId;

    @Column(name = "model", length = 128)
    private String model;

    @Column(name = "provider_id")
    private Long providerId;

    /** WAIT 为挂起中的轮次；SCHEDULE 为创建它的轮次 */
    @Column(name = "turn_id", nullable = false, length = 36)
    private String turnId;

    @Column(name = "kind", nullable = false, length = 16)
    private String kind;

    @Column(name = "status", nullable = false, length = 16)
    private String status;

    /** 外部工具调用标识，恢复时按它回填 ToolResultBlock */
    @Column(name = "tool_call_id", length = 64)
    private String toolCallId;

    @Column(name = "tool_name", length = 64)
    private String toolName;

    @Column(name = "probe_tool", length = 128)
    private String probeTool;

    @Lob
    @Column(name = "probe_args", columnDefinition = "LONGTEXT")
    private String probeArgs;

    @Column(name = "until_condition", length = 1000)
    private String untilCondition;

    @Column(name = "fail_condition", length = 1000)
    private String failCondition;

    @Column(name = "interval_seconds")
    private Integer intervalSeconds = 0;

    /** 下次探测（WAIT）或触发（SCHEDULE）时间 */
    @Column(name = "next_check_at", nullable = false)
    private LocalDateTime nextCheckAt;

    @Column(name = "deadline_at")
    private LocalDateTime deadlineAt;

    @Column(name = "attempts")
    private Integer attempts = 0;

    @Column(name = "probe_error_count")
    private Integer probeErrorCount = 0;

    @Lob
    @Column(name = "last_probe_result", columnDefinition = "LONGTEXT")
    private String lastProbeResult;

    @Column(name = "last_error", length = 2000)
    private String lastError;

    @Column(name = "reason", length = 500)
    private String reason;

    /** SCHEDULE 到点要执行的安排 */
    @Lob
    @Column(name = "task_prompt", columnDefinition = "LONGTEXT")
    private String taskPrompt;

    /** SCHEDULE 在会话与面板里展示的一行摘要；为空时由 taskPrompt 首个分句推断 */
    @Column(name = "summary", length = 200)
    private String summary;

    @Column(name = "schedule_at")
    private LocalDateTime scheduleAt;

    /** 创建作业时的上下文选择，探针与恢复按它重建工具授权 */
    @Column(name = "selection_json", length = 2000)
    private String selectionJson;

    @Column(name = "lease_owner", length = 64)
    private String leaseOwner;

    @Column(name = "lease_until")
    private LocalDateTime leaseUntil;

    @Column(name = "create_time", nullable = false)
    private LocalDateTime createTime;

    @Column(name = "update_time", nullable = false)
    private LocalDateTime updateTime;

    @Column(name = "finished_at")
    private LocalDateTime finishedAt;

    public boolean isTerminal() {
        return STATUS_DONE.equals(status) || STATUS_FAILED.equals(status)
                || STATUS_CANCELLED.equals(status);
    }

    public boolean isWait() {
        return KIND_WAIT.equals(kind);
    }
}
