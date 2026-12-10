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
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EntityListeners;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Lob;
import jakarta.persistence.Table;
import lombok.Data;
import lombok.NoArgsConstructor;
import org.springframework.data.annotation.CreatedDate;
import org.springframework.data.annotation.LastModifiedDate;
import org.springframework.data.jpa.domain.support.AuditingEntityListener;

import java.time.LocalDateTime;

/**
 * 主智能体配置。
 * <p>
 * 主智能体是每次请求现场构建的编排者，不参与子智能体委派，因此没有工具范围、
 * 写权限与轮次字段；这里只保存管理端可维护的提示词区段，工具与权限仍由代码与
 * 会话权限策略决定。允许配置多个主智能体，由对话页按会话选择；系统内置行由
 * {@code MainAgentSeedRunner} 启动补种，可编辑可重置但不可删除。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
@Entity
@Table(name = "rule_flow_main_agent_definition")
@Data
@NoArgsConstructor
@EntityListeners(AuditingEntityListener.class)
public class MainAgentDefinitionEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "id")
    private Long id;

    @Column(name = "name", nullable = false, length = 128)
    private String name;

    /** 系统内置默认主智能体：可编辑、可重置，不可删除；历史单例行启动时补标 */
    @Column(name = "builtin")
    private Boolean builtin = false;

    /** 是否可在对话页被选择；禁用后已选会话回退到默认主智能体 */
    @Column(name = "enabled")
    private Boolean enabled = true;

    /** 身份/角色描述，拼在系统提示词最前 */
    @Lob
    @Column(name = "identity_text", nullable = false, columnDefinition = "LONGTEXT")
    private String identity;

    /** 业务规则，拼在固定安全底线之后 */
    @Lob
    @Column(name = "business_rules", nullable = false, columnDefinition = "LONGTEXT")
    private String businessRules;

    /** 子智能体委派策略，仅在存在可调度子智能体时追加 */
    @Lob
    @Column(name = "delegation_strategy", nullable = false, columnDefinition = "LONGTEXT")
    private String delegationStrategy;

    @CreatedDate
    @Column(name = "create_time", nullable = false, updatable = false)
    @JsonFormat(pattern = TimeFormats.DATE_TIME_PATTERN, timezone = TimeFormats.ZONE_GMT8)
    private LocalDateTime createTime;

    @LastModifiedDate
    @Column(name = "update_time", nullable = false)
    @JsonFormat(pattern = TimeFormats.DATE_TIME_PATTERN, timezone = TimeFormats.ZONE_GMT8)
    private LocalDateTime updateTime;
}
