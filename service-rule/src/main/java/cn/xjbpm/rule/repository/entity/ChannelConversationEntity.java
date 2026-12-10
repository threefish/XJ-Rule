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

import cn.xjbpm.rule.constant.TimeFormats;

import com.fasterxml.jackson.annotation.JsonFormat;
import jakarta.persistence.*;
import lombok.Data;
import lombok.NoArgsConstructor;
import org.springframework.data.annotation.CreatedDate;
import org.springframework.data.annotation.LastModifiedDate;
import org.springframework.data.jpa.domain.support.AuditingEntityListener;

import java.time.LocalDateTime;

/**
 * IM 会话。
 * <p>
 * 群聊时一条记录代表整个群（subject 为群标识），转轮次归属于路由上指定的责任人，
 * 不是群里某个随机成员；单聊时 subject 为发送者。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
@Entity
@Table(
        name = "rule_channel_conversation",
        uniqueConstraints = {
                @UniqueConstraint(name = "uk_channel_conversation", columnNames = {"connection_id", "conversation_key"})
        },
        indexes = {
                @Index(name = "idx_channel_conversation_owner", columnList = "owner_id"),
                @Index(name = "idx_channel_conversation_session", columnList = "session_id")
        }
)
@Data
@NoArgsConstructor
@EntityListeners(AuditingEntityListener.class)
public class ChannelConversationEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "id")
    private Long id;

    @Column(name = "connection_id", nullable = false)
    private Long connectionId;

    @Column(name = "channel_type", nullable = false, length = 32)
    private String channelType;

    /**
     * 会话唯一键：通道类型:dm|group:主体标识
     */
    @Column(name = "conversation_key", nullable = false, length = 128)
    private String conversationKey;

    /**
     * dm 或 group
     */
    @Column(name = "chat_type", nullable = false, length = 16)
    private String chatType;

    /**
     * 会话主体标识（群ID或用户ID）
     */
    @Column(name = "channel_subject_id", nullable = false, length = 128)
    private String channelSubjectId;

    /**
     * 可长期使用的回复寻址标识。一次性回复凭据（req_id 之类）禁止落库
     */
    @Column(name = "durable_chat_id", length = 128)
    private String durableChatId;

    /**
     * durable_chat_id 最近一次被观察到的时间：只有更新的观察才能覆盖，
     * 避免旧消息把在用的会话地址刷空
     */
    @Column(name = "durable_chat_id_at")
    @JsonFormat(pattern = TimeFormats.DATE_TIME_PATTERN, timezone = TimeFormats.ZONE_GMT8)
    private LocalDateTime durableChatIdAt;

    /**
     * 转轮次归属的平台账号
     */
    @Column(name = "owner_id", length = 64)
    private String ownerId;

    /**
     * 关联的智能助手会话ID（im: 前缀，确定性派生）
     */
    @Column(name = "session_id", length = 64)
    private String sessionId;

    /**
     * 待答交互：interactionId|类型，用于重启后识别失效的提问
     */
    @Column(name = "pending_interaction", length = 64)
    private String pendingInteraction;

    @Column(name = "title", length = 200)
    private String title;

    @Column(name = "create_time", nullable = false)
    @CreatedDate
    @JsonFormat(pattern = TimeFormats.DATE_TIME_PATTERN, timezone = TimeFormats.ZONE_GMT8)
    private LocalDateTime createTime;

    @Column(name = "update_time", nullable = false)
    @LastModifiedDate
    @JsonFormat(pattern = TimeFormats.DATE_TIME_PATTERN, timezone = TimeFormats.ZONE_GMT8)
    private LocalDateTime updateTime;
}
