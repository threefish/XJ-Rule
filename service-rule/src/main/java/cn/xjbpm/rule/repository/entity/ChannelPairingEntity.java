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
 * 配对码：把微信侧的发送者换成一个待绑定的平台账号。
 * <p>
 * 落库而不是放内存：重启后用户手里那条微信消息里的码必须还能用。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
@Entity
@Table(
        name = "rule_channel_pairing",
        indexes = {
                @Index(name = "idx_channel_pairing_code", columnList = "code"),
                @Index(name = "idx_channel_pairing_expire", columnList = "expire_time")
        }
)
@Data
@NoArgsConstructor
@EntityListeners(AuditingEntityListener.class)
public class ChannelPairingEntity {

    /**
     * 未使用
     */
    public static final String STATUS_PENDING = "PENDING";
    /**
     * 已绑定
     */
    public static final String STATUS_BOUND = "BOUND";
    /**
     * 已过期
     */
    public static final String STATUS_EXPIRED = "EXPIRED";

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "id")
    private Long id;

    @Column(name = "code", nullable = false, length = 64)
    private String code;

    @Column(name = "connection_id", nullable = false)
    private Long connectionId;

    @Column(name = "channel_type", nullable = false, length = 32)
    private String channelType;

    @Column(name = "channel_user_id", nullable = false, length = 128)
    private String channelUserId;

    @Column(name = "display_name", length = 128)
    private String displayName;

    @Column(name = "status", nullable = false, length = 16)
    private String status = STATUS_PENDING;

    @Column(name = "expire_time", nullable = false)
    @JsonFormat(pattern = TimeFormats.DATE_TIME_PATTERN, timezone = TimeFormats.ZONE_GMT8)
    private LocalDateTime expireTime;

    @Column(name = "bind_time")
    @JsonFormat(pattern = TimeFormats.DATE_TIME_PATTERN, timezone = TimeFormats.ZONE_GMT8)
    private LocalDateTime bindTime;

    @Column(name = "create_time", nullable = false)
    @CreatedDate
    @JsonFormat(pattern = TimeFormats.DATE_TIME_PATTERN, timezone = TimeFormats.ZONE_GMT8)
    private LocalDateTime createTime;

    @Column(name = "update_time", nullable = false)
    @LastModifiedDate
    @JsonFormat(pattern = TimeFormats.DATE_TIME_PATTERN, timezone = TimeFormats.ZONE_GMT8)
    private LocalDateTime updateTime;
}
