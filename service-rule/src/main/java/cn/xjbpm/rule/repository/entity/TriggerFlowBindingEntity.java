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
 * 触发器与规则流绑定关系实体
 * 一个触发器可以绑定多个规则流，一个规则流也可以绑定多个触发器（多对多关系）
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
 * TriggerFlowBindingEntity实体
 *
 * @author 黄川 huchuc@vip.qq.com
 */
@Entity
@Table(
        name = "rule_trigger_flow_binding",
        uniqueConstraints = {
                @UniqueConstraint(name = "uk_trigger_flow", columnNames = {"trigger_id", "rule_flow_key"})
        },
        indexes = {
                @Index(name = "idx_binding_trigger", columnList = "triggerId"),
                @Index(name = "idx_binding_flow_key", columnList = "ruleFlowKey")
        }
)
@Data
@NoArgsConstructor
@EntityListeners(AuditingEntityListener.class)
public class TriggerFlowBindingEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "id")
    private Long id;

    /**
     * 触发器ID
     */
    @Column(name = "trigger_id", nullable = false)
    private Long triggerId;

    /**
     * 规则流标识
     */
    @Column(name = "rule_flow_key", nullable = false, length = 20)
    private String ruleFlowKey;

    /**
     * 创建时间
     */
    @Column(name = "create_time", nullable = false)
    @CreatedDate
    @JsonFormat(pattern = TimeFormats.DATE_TIME_PATTERN, timezone = TimeFormats.ZONE_GMT8)
    private LocalDateTime createTime;

}
