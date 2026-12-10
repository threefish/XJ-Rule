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

/**
 * 触发器实体
 * 统一管理所有类型的触发器配置（定时、MQTT、Kafka、RabbitMQ、RocketMQ、钉钉、飞书）
 */
package cn.xjbpm.rule.repository.entity;

import cn.xjbpm.rule.node.enums.FilterType;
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
 * TriggerEntity实体
 *
 * @author 黄川 huchuc@vip.qq.com
 */
@Entity
@Table(name = "rule_trigger")
@Data
@NoArgsConstructor
@EntityListeners(AuditingEntityListener.class)
public class TriggerEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "id")
    private Long id;

    /**
     * 触发器名称
     */
    @Column(name = "name", nullable = false, length = 50)
    private String name;

    /**
     * 触发器类型
     */
    @Column(name = "type", nullable = false, length = 20)
    @Enumerated(EnumType.STRING)
    private TriggerMode type;

    /**
     * 触发器配置（JSON格式，不同类型有不同的配置结构）
     */
    @Lob
    @Column(name = "config", nullable = false, columnDefinition = "LONGTEXT")
    private String content;

    /**
     * 消息过滤类型（仅MQ类触发器有效）
     */
    @Column(name = "filter_type", length = 20)
    @Enumerated(EnumType.STRING)
    private FilterType filterType = FilterType.NONE;

    /**
     * 消息过滤规则表达式
     */
    @Column(name = "filter_rule", length = 500)
    private String filterRule;

    /**
     * 触发器状态
     */
    @Column(name = "status", nullable = false, length = 20)
    @Enumerated(EnumType.STRING)
    private TriggerStatus status = TriggerStatus.ENABLED;

    /**
     * 已迁移到的长连接ID（非空表示该长连接触发器已迁移为连接+路由）
     */
    @Column(name = "migrated_connection_id")
    private Long migratedConnectionId;

    /**
     * 创建时间
     */
    @Column(name = "create_time", nullable = false)
    @CreatedDate
    @JsonFormat(pattern = TimeFormats.DATE_TIME_PATTERN, timezone = TimeFormats.ZONE_GMT8)
    private LocalDateTime createTime;

    /**
     * 更新时间
     */
    @Column(name = "update_time", nullable = false)
    @LastModifiedDate
    @JsonFormat(pattern = TimeFormats.DATE_TIME_PATTERN, timezone = TimeFormats.ZONE_GMT8)
    private LocalDateTime updateTime;

}
