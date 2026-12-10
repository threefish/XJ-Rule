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

import cn.xjbpm.rule.node.enums.TriggerMode;
import cn.xjbpm.rule.node.enums.TriggerStatus;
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
 * 长连接实体。
 * <p>
 * 一条记录对应一个真实消费的长连接：凭据 + 订阅参数（topic/queue/groupId 等）。
 * 消息过滤与目标规则流由 {@link MessageRouteEntity} 描述。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
@Entity
@Table(
        name = "rule_connection",
        uniqueConstraints = {
                @UniqueConstraint(name = "uk_connection_subscription", columnNames = {"subscription_key"})
        },
        indexes = {
                @Index(name = "idx_connection_type", columnList = "type"),
                @Index(name = "idx_connection_credential", columnList = "credential_id"),
                @Index(name = "idx_connection_status", columnList = "status")
        }
)
@Data
@NoArgsConstructor
@EntityListeners(AuditingEntityListener.class)
public class ConnectionEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "id")
    private Long id;

    /**
     * 连接名称
     */
    @Column(name = "name", nullable = false, length = 50)
    private String name;

    /**
     * 连接类型
     */
    @Column(name = "type", nullable = false, length = 20)
    @Enumerated(EnumType.STRING)
    private TriggerMode type;

    /**
     * 凭据ID（rule_flow_credentials）
     */
    @Column(name = "credential_id", nullable = false)
    private Long credentialId;

    /**
     * 订阅唯一标识：类型 + 凭据 + 订阅参数，用于阻止重复消费
     */
    @Column(name = "subscription_key", nullable = false, length = 255)
    private String subscriptionKey;

    /**
     * 订阅配置（JSON格式，仅订阅参数，不含过滤条件）
     */
    @Lob
    @Column(name = "content", nullable = false, columnDefinition = "LONGTEXT")
    private String content;

    /**
     * 连接状态
     */
    @Column(name = "status", nullable = false, length = 20)
    @Enumerated(EnumType.STRING)
    private TriggerStatus status = TriggerStatus.ENABLED;

    @Column(name = "create_time", nullable = false)
    @CreatedDate
    @JsonFormat(pattern = TimeFormats.DATE_TIME_PATTERN, timezone = TimeFormats.ZONE_GMT8)
    private LocalDateTime createTime;

    @Column(name = "update_time", nullable = false)
    @LastModifiedDate
    @JsonFormat(pattern = TimeFormats.DATE_TIME_PATTERN, timezone = TimeFormats.ZONE_GMT8)
    private LocalDateTime updateTime;

}
