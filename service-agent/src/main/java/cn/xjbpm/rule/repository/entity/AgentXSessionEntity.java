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
 * 智能助手 会话。
 * <p>
 * 主键即对外会话 ID，归属、模型与计划模式都随会话持久化。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
@Entity
@Table(name = "agentx_session", indexes = {
        @Index(name = "idx_agentx_session_owner", columnList = "owner_id,deleted,update_time")
})
@Data
@NoArgsConstructor
public class AgentXSessionEntity {

    public static final String STATUS_IDLE = "IDLE";
    public static final String STATUS_RUNNING = "RUNNING";
    public static final String STATUS_SUSPENDED = "SUSPENDED";

    @Id
    @Column(name = "session_id", length = 36)
    private String sessionId;

    @Column(name = "owner_id", nullable = false, length = 64)
    private String ownerId;

    @Column(name = "title", length = 200)
    private String title;

    @Column(name = "model", length = 128)
    private String model;

    @Column(name = "provider_id")
    private Long providerId;

    /** 会话选择的主智能体；NULL 或该智能体被禁用、删除时使用默认主智能体 */
    @Column(name = "main_agent_id")
    private Long mainAgentId;

    @Column(name = "status", nullable = false, length = 16)
    private String status = STATUS_IDLE;

    @Column(name = "plan_mode", nullable = false)
    private Boolean planMode = false;

    /** FULL / AUTO / SELECTIVE；NULL 按 AUTO 处理（历史会话） */
    @Column(name = "permission_mode", length = 32)
    private String permissionMode;

    /** 选择性审批工具白名单；NULL=默认全部写工具，[]=仅 DDL */
    @Lob
    @Column(name = "permission_tools_json", columnDefinition = "LONGTEXT")
    private String permissionToolsJson;

    @Lob
    @Column(name = "todos_json", columnDefinition = "LONGTEXT")
    private String todosJson;

    /** 上下文估算校准系数：真实 prompt_tokens / 本地估算，滚动收敛在 1~3 */
    @Column(name = "context_calibration")
    private Double contextCalibration;

    /** 会话级有效窗口学习值：成功调用的真实用量可上调，真实超限后下调；优先于模型管理配置 */
    @Column(name = "learned_context_window")
    private Integer learnedContextWindow;

    @Column(name = "deleted", nullable = false)
    private Boolean deleted = false;

    @Column(name = "create_time", nullable = false)
    private LocalDateTime createTime;

    @Column(name = "update_time", nullable = false)
    private LocalDateTime updateTime;
}
