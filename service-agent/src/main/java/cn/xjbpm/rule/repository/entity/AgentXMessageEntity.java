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
import jakarta.persistence.Lob;
import jakarta.persistence.Table;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.LocalDateTime;

/**
 * UI 消息投影。
 * <p>
 * 只服务前端渲染与快照恢复，不是模型上下文的来源；模型上下文由 AgentScope 的
 * AgentState 自行维护，两边单向写入、不做双向同步。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
@Entity
@Table(name = "agentx_message", indexes = {
        @Index(name = "idx_agentx_message_session", columnList = "session_id,id")
})
@Data
@NoArgsConstructor
public class AgentXMessageEntity {

    public static final String ROLE_USER = "user";
    public static final String ROLE_ASSISTANT = "assistant";
    public static final String ROLE_SYSTEM = "system";

    /** 普通对话消息 */
    public static final String KIND_CHAT = "chat";
    /** 执行中插话，已随下一次模型调用注入 */
    public static final String KIND_INTERJECTION = "interjection";
    /** 执行中插话，但回合结束前未被模型调用消费 */
    public static final String KIND_INTERJECTION_DROPPED = "interjection_dropped";
    /** 上下文压缩摘要（role=system，不参与普通气泡渲染，只在分割线展示） */
    public static final String KIND_SUMMARY = "summary";
    /** 定时任务触发的内部提示词（role=user，仅作模型输入，UI 渲染成系统提示而非用户气泡） */
    public static final String KIND_SCHEDULE = "schedule";

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "id")
    private Long id;

    @Column(name = "session_id", nullable = false, length = 36)
    private String sessionId;

    @Column(name = "turn_id", length = 36)
    private String turnId;

    @Column(name = "role", nullable = false, length = 16)
    private String role;

    /** 消息种类：chat / interjection / interjection_dropped；旧数据为空按 chat 处理 */
    @Column(name = "kind", length = 32)
    private String kind;

    @Lob
    @Column(name = "content", columnDefinition = "LONGTEXT")
    private String content;

    @Lob
    @Column(name = "blocks_json", columnDefinition = "LONGTEXT")
    private String blocksJson;

    /** 是否已被随后的摘要压缩（前端置灰、分割线定位用） */
    @Column(name = "compressed")
    private Boolean compressed = false;

    @Column(name = "create_time", nullable = false)
    private LocalDateTime createTime;
}
