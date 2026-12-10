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
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.Table;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.LocalDateTime;

/**
 * 工具调用事实表：一次工具执行一行，供使用分析聚合。
 * <p>
 * 只追加不更新；{@code (turn_id, tool_call_id)} 唯一键作为幂等键，审批恢复或事件重放导致的重复写入直接冲突丢弃。
 * 耗时拆两段：{@code exec_ms} 只含工具执行，{@code total_ms} 含 HITL 审批等待。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
@Entity
@Table(name = "agentx_tool_call", indexes = {
        @Index(name = "uk_agentx_tool_call_turn", columnList = "turn_id,tool_call_id", unique = true),
        @Index(name = "idx_agentx_tool_call_time", columnList = "started_at"),
        @Index(name = "idx_agentx_tool_call_tool", columnList = "tool_name,started_at"),
        @Index(name = "idx_agentx_tool_call_session", columnList = "session_id,started_at")
})
@Data
@NoArgsConstructor
public class AgentXToolCallEntity {

    public static final String STATE_SUCCESS = "SUCCESS";

    public static final String STATE_ERROR = "ERROR";

    public static final String STATE_DENIED = "DENIED";

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "session_id", nullable = false, length = 36)
    private String sessionId;

    @Column(name = "turn_id", nullable = false, length = 36)
    private String turnId;

    @Column(name = "tool_call_id", nullable = false, length = 64)
    private String toolCallId;

    /** 写时反范式自 agentx_session.owner_id，按人统计免 join */
    @Column(name = "owner_id", length = 64)
    private String ownerId;

    @Column(name = "main_agent_id")
    private Long mainAgentId;

    /** null=主智能体；非空=子代理 source */
    @Column(name = "source", length = 64)
    private String source;

    @Column(name = "tool_name", length = 128)
    private String toolName;

    @Column(name = "state", length = 16)
    private String state;

    /** TOOL_RESULT_START → TOOL_RESULT_END，纯执行耗时 */
    @Column(name = "exec_ms")
    private Integer execMs;

    /** 首次 TOOL_CALL_START → TOOL_RESULT_END，含审批等待，可能很长 */
    @Column(name = "total_ms")
    private Long totalMs;

    @Column(name = "args_chars")
    private Integer argsChars;

    @Column(name = "result_chars")
    private Integer resultChars;

    /** 失败原因码：TOOL_ERROR / TOOL_BAD_ARGUMENT / TOOL_CONTEXT_MISSING / USER_DENIED / UNKNOWN */
    @Column(name = "error_code", length = 64)
    private String errorCode;

    /** 失败原因摘要（工具原始返回截断），成功调用为空 */
    @Column(name = "error_message", length = 1000)
    private String errorMessage;

    @Column(name = "started_at", nullable = false)
    private LocalDateTime startedAt;

    @Column(name = "finished_at")
    private LocalDateTime finishedAt;
}
