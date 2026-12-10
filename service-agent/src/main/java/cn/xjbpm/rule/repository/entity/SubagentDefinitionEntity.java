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
import jakarta.persistence.Index;
import jakarta.persistence.Lob;
import jakarta.persistence.Table;
import lombok.Data;
import lombok.NoArgsConstructor;
import org.springframework.data.annotation.CreatedDate;
import org.springframework.data.annotation.LastModifiedDate;
import org.springframework.data.jpa.domain.support.AuditingEntityListener;

import java.time.LocalDateTime;

/**
 * 子智能体定义。
 * <p>
 * 使用独立表 {@code rule_flow_subagent_definition}：历史表 {@code rule_flow_agent_definition}
 * 带有不兼容的 NOT NULL 列，直接复用会让插入失败，因此新建此表，历史表保持原样不迁移。
 * <p>
 * {@code toolScope} 是子代理可用工具（含插件工具）的唯一授权来源，创建时必须显式选择，
 * 空集合的定义不会生成为可调度的子智能体。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
@Entity
@Table(name = "rule_flow_subagent_definition", indexes = {
        @Index(name = "idx_subagent_definition_enabled", columnList = "enabled,sort_order")
})
@Data
@NoArgsConstructor
@EntityListeners(AuditingEntityListener.class)
public class SubagentDefinitionEntity {

    public static final String KEY_GENERAL_PURPOSE = "general-purpose";

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "id")
    private Long id;

    /** 声明名（agent_spawn 的 agent_id），创建后不可修改 */
    @Column(name = "agent_key", nullable = false, unique = true, length = 64)
    private String agentKey;

    @Column(name = "name", nullable = false, length = 128)
    private String name;

    /** 父提示词里用于发现该子代理的一句话能力说明 */
    @Column(name = "description", nullable = false, length = 1000)
    private String description;

    /** 子代理系统提示词（框架在其后追加子代理上下文说明） */
    @Lob
    @Column(name = "body", nullable = false, columnDefinition = "LONGTEXT")
    private String body;

    /** 逗号分隔的工具名清单，必填至少 1 个；插件能力以其注册的工具名进入同一份清单 */
    @Column(name = "tool_scope", nullable = false, columnDefinition = "TEXT")
    private String toolScope;

    /** 是否允许非只读工具；仅在父权限为完全访问时生效 */
    @Column(name = "allow_write", nullable = false)
    private Boolean allowWrite = false;

    /** 映射 SubagentDeclaration.maxIters，限制 1-20 */
    @Column(name = "max_turns", nullable = false)
    private Integer maxTurns = 8;

    @Column(name = "enabled", nullable = false)
    private Boolean enabled = true;

    /** 系统内置：不可删除，标识/名称/写权限/轮次由代码基线维护 */
    @Column(name = "builtin", nullable = false)
    private Boolean builtin = false;

    @Column(name = "sort_order", nullable = false)
    private Integer sortOrder = 0;

    @CreatedDate
    @Column(name = "create_time", nullable = false, updatable = false)
    @JsonFormat(pattern = TimeFormats.DATE_TIME_PATTERN, timezone = TimeFormats.ZONE_GMT8)
    private LocalDateTime createTime;

    @LastModifiedDate
    @Column(name = "update_time", nullable = false)
    @JsonFormat(pattern = TimeFormats.DATE_TIME_PATTERN, timezone = TimeFormats.ZONE_GMT8)
    private LocalDateTime updateTime;
}
