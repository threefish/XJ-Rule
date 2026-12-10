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
import org.springframework.data.jpa.domain.support.AuditingEntityListener;

import java.time.LocalDateTime;

/**
 * 通道消息流水。
 * <p>
 * 入站记录的 {@code (connection_id, message_id)} 唯一键同时充当去重与审计：
 * 长连接断线恢复会重复投递同一条消息，不去重就会重复回答。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
@Entity
@Table(
        name = "rule_channel_message_log",
        uniqueConstraints = {
                @UniqueConstraint(name = "uk_channel_message", columnNames = {"connection_id", "message_id"})
        },
        indexes = {
                @Index(name = "idx_channel_message_conversation", columnList = "conversation_key"),
                @Index(name = "idx_channel_message_time", columnList = "create_time")
        }
)
@Data
@NoArgsConstructor
@EntityListeners(AuditingEntityListener.class)
public class ChannelMessageLogEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "id")
    private Long id;

    @Column(name = "connection_id", nullable = false)
    private Long connectionId;

    @Column(name = "channel_type", nullable = false, length = 32)
    private String channelType;

    /**
     * 通道消息ID。出站记录没有通道ID，用本地生成的 out: 前缀标识
     */
    @Column(name = "message_id", nullable = false, length = 128)
    private String messageId;

    @Column(name = "conversation_key", length = 128)
    private String conversationKey;

    /**
     * in 或 out
     */
    @Column(name = "direction", nullable = false, length = 8)
    private String direction;

    @Column(name = "content", columnDefinition = "LONGTEXT")
    private String content;

    @Column(name = "success")
    private Boolean success;

    @Column(name = "error_message", length = 1000)
    private String errorMessage;

    /**
     * 来源：路由、定时推送、Agent 工具等，便于事后追问「这条微信是谁发的」
     */
    @Column(name = "source", length = 32)
    private String source;

    @Column(name = "create_time", nullable = false)
    @CreatedDate
    @JsonFormat(pattern = TimeFormats.DATE_TIME_PATTERN, timezone = TimeFormats.ZONE_GMT8)
    private LocalDateTime createTime;
}
