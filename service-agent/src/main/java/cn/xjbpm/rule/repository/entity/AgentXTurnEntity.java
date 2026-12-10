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
 * 一轮对话（用户发送一次 → 运行结束）。
 * <p>
 * 重启后处于 RUNNING 的轮次会被标记为 INTERRUPTED，前端据此展示「已中断，可继续」。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
@Entity
@Table(name = "agentx_turn", indexes = {
        @Index(name = "idx_agentx_turn_session", columnList = "session_id,create_time")
})
@Data
@NoArgsConstructor
public class AgentXTurnEntity {

    public static final String STATUS_RUNNING = "RUNNING";
    public static final String STATUS_DONE = "DONE";
    public static final String STATUS_ERROR = "ERROR";
    public static final String STATUS_CANCELLED = "CANCELLED";
    public static final String STATUS_INTERRUPTED = "INTERRUPTED";
    public static final String STATUS_SUSPENDED = "SUSPENDED";

    @Id
    @Column(name = "turn_id", length = 36)
    private String turnId;

    @Column(name = "session_id", nullable = false, length = 36)
    private String sessionId;

    /** 模型侧运行标识（AgentScope replyId / runId），用于日志关联 */
    @Column(name = "run_id", length = 64)
    private String runId;

    @Column(name = "status", nullable = false, length = 16)
    private String status = STATUS_RUNNING;

    @Column(name = "model", length = 128)
    private String model;

    @Column(name = "provider_id")
    private Long providerId;

    /** 本轮上下文选择（技能/插件/MCP/站点白名单），恢复同一轮次时复用 */
    @Column(name = "selection_json", length = 2000)
    private String selectionJson;

    /** 本轮权限策略快照，恢复/审批继续时复刻；为空时退回会话当前策略 */
    @Lob
    @Column(name = "permission_json", columnDefinition = "LONGTEXT")
    private String permissionJson;

    /** 本轮所有模型调用的输入 token 汇总（父代理 + 子代理） */
    @Column(name = "tokens_in", nullable = false)
    private Long tokensIn = 0L;

    @Column(name = "tokens_out", nullable = false)
    private Long tokensOut = 0L;

    /** 实际生效的主智能体；回退默认或历史回合为空 */
    @Column(name = "resolved_main_agent_id")
    private Long resolvedMainAgentId;

    @Column(name = "resolved_main_agent_name", length = 128)
    private String resolvedMainAgentName;

    /** 主智能体单独用量；为空表示该回合不可拆分 */
    @Column(name = "main_tokens_in")
    private Long mainTokensIn;

    @Column(name = "main_tokens_out")
    private Long mainTokensOut;

    /** 已累计的主用量事件 seq，防止恢复/重放重复累加 */
    @Column(name = "main_usage_last_seq")
    private Long mainUsageLastSeq;

    @Column(name = "token_split_complete", nullable = false)
    private Boolean tokenSplitComplete = Boolean.FALSE;

    @Column(name = "error_code", length = 64)
    private String errorCode;

    @Lob
    @Column(name = "error_message", columnDefinition = "LONGTEXT")
    private String errorMessage;

    @Column(name = "create_time", nullable = false)
    private LocalDateTime createTime;

    @Column(name = "update_time", nullable = false)
    private LocalDateTime updateTime;

    @Column(name = "finished_at")
    private LocalDateTime finishedAt;

    public boolean isTerminal() {
        return STATUS_DONE.equals(status) || STATUS_ERROR.equals(status)
                || STATUS_CANCELLED.equals(status) || STATUS_INTERRUPTED.equals(status);
    }
}
