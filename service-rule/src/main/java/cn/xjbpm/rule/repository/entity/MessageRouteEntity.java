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

import cn.xjbpm.rule.converter.ToolNameListConverter;
import cn.xjbpm.rule.node.enums.FilterType;
import cn.xjbpm.rule.node.enums.RouteTargetKind;
import cn.xjbpm.rule.node.enums.TriggerStatus;
import cn.xjbpm.rule.vo.ApprovalMode;
import cn.xjbpm.rule.constant.TimeFormats;
import com.fasterxml.jackson.annotation.JsonFormat;
import jakarta.persistence.*;
import lombok.Data;
import lombok.NoArgsConstructor;
import org.springframework.data.annotation.CreatedDate;
import org.springframework.data.annotation.LastModifiedDate;
import org.springframework.data.jpa.domain.support.AuditingEntityListener;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

/**
 * 消息路由实体。
 * <p>
 * 挂在某条长连接下：消息到达后按匹配条件筛选，命中则触发目标规则流。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
@Entity
@Table(
        name = "rule_message_route",
        uniqueConstraints = {
                @UniqueConstraint(name = "uk_route_source_binding", columnNames = {"source_binding_id"})
        },
        indexes = {
                @Index(name = "idx_route_connection", columnList = "connection_id"),
                @Index(name = "idx_route_status", columnList = "status")
        }
)
@Data
@NoArgsConstructor
@EntityListeners(AuditingEntityListener.class)
public class MessageRouteEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "id")
    private Long id;

    /**
     * 所属连接ID
     */
    @Column(name = "connection_id", nullable = false)
    private Long connectionId;

    /**
     * 路由名称
     */
    @Column(name = "name", nullable = false, length = 50)
    private String name;

    /**
     * 匹配方式
     */
    @Column(name = "filter_type", nullable = false, length = 20)
    @Enumerated(EnumType.STRING)
    private FilterType filterType = FilterType.NONE;

    /**
     * 匹配表达式
     */
    @Column(name = "filter_rule", length = 1000)
    private String filterRule;

    /**
     * 匹配说明：设置匹配表达式时必填，便于一眼看懂筛选意图
     */
    @Column(name = "description", length = 200)
    private String description;

    /**
     * 命中后的目标：规则流或智能助手。
     * <p>
     * 建表语句里带上 MySQL 列默认值：没有 Flyway，schema 靠 ddl-auto: update 追加列，
     * 而历史行必须自动回填成 FLOW（严格模式下的 ALTER 也要求 NOT NULL 列有默认值）。
     */
    @Column(name = "target_kind", nullable = false, columnDefinition = "VARCHAR(20) NOT NULL DEFAULT 'FLOW'")
    @Enumerated(EnumType.STRING)
    private RouteTargetKind targetKind = RouteTargetKind.FLOW;

    /**
     * AGENT 目标使用的模型标识；FLOW 目标不使用
     */
    @Column(name = "agent_model", length = 200)
    private String agentModel;

    /**
     * AGENT 目标的扩展配置（JSON），如责任人、系统提示补充
     */
    @Column(name = "agent_config", columnDefinition = "LONGTEXT")
    private String agentConfig;

    /**
     * AGENT 目标的对话权限：AUTO 完全权限 / MANUAL 询问审批 / SELECTIVE 选择性审批。
     * 列默认值与服务端默认一致（SELECTIVE），历史行由 ddl-auto 回填后行为不变。
     */
    @Column(name = "approval_mode", nullable = false, columnDefinition = "VARCHAR(20) NOT NULL DEFAULT 'SELECTIVE'")
    @Enumerated(EnumType.STRING)
    private ApprovalMode approvalMode = ApprovalMode.SELECTIVE;

    /**
     * 选择性审批时额外要求审批的工具名。只对 AGENT 目标有意义，
     * 运行时仅在 SELECTIVE 模式下生效。
     */
    @Convert(converter = ToolNameListConverter.class)
    @Column(name = "selective_tools", columnDefinition = "TEXT")
    private List<String> selectiveTools = new ArrayList<>();

    @Column(name = "status", nullable = false, length = 20)
    @Enumerated(EnumType.STRING)
    private TriggerStatus status = TriggerStatus.ENABLED;

    /**
     * 迁移来源（rule_trigger_flow_binding.id），用于幂等迁移
     */
    @Column(name = "source_binding_id")
    private Long sourceBindingId;

    @Column(name = "create_time", nullable = false)
    @CreatedDate
    @JsonFormat(pattern = TimeFormats.DATE_TIME_PATTERN, timezone = TimeFormats.ZONE_GMT8)
    private LocalDateTime createTime;

    @Column(name = "update_time", nullable = false)
    @LastModifiedDate
    @JsonFormat(pattern = TimeFormats.DATE_TIME_PATTERN, timezone = TimeFormats.ZONE_GMT8)
    private LocalDateTime updateTime;

}
