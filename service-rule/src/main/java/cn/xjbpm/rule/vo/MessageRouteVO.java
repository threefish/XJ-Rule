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

package cn.xjbpm.rule.vo;

import cn.xjbpm.rule.node.enums.FilterType;
import cn.xjbpm.rule.node.enums.RouteTargetKind;
import cn.xjbpm.rule.node.enums.TriggerMode;
import cn.xjbpm.rule.node.enums.TriggerStatus;
import cn.xjbpm.rule.repository.entity.MessageRouteEntity;
import cn.xjbpm.rule.constant.TimeFormats;
import com.fasterxml.jackson.annotation.JsonFormat;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import lombok.Data;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

/**
 * 消息路由视图对象
 *
 * @author 黄川 huchuc@vip.qq.com
 */
@Data
public class MessageRouteVO {

    @JsonFormat(shape = JsonFormat.Shape.STRING)
    private Long id;

    @NotNull
    private Long connectionId;

    /**
     * 所属连接名称（展示用）
     */
    private String connectionName;

    /**
     * 所属连接类型（展示用）
     */
    private TriggerMode connectionType;

    @NotBlank
    private String name;

    private FilterType filterType = FilterType.NONE;

    private String filterRule;

    /**
     * 匹配说明：设置匹配表达式时必填
     */
    private String description;

    private TriggerStatus status = TriggerStatus.ENABLED;

    /**
     * 目标类型：FLOW 触发规则流，AGENT 交给智能助手
     */
    private RouteTargetKind targetKind = RouteTargetKind.FLOW;

    /**
     * AGENT 目标使用的模型标识
     */
    private String agentModel;

    /**
     * AGENT 目标的扩展配置（JSON）
     */
    private String agentConfig;

    /**
     * AGENT 目标的对话权限，未指定时按 SELECTIVE 处理
     */
    private ApprovalMode approvalMode = ApprovalMode.SELECTIVE;

    /**
     * 选择性审批时额外要求审批的工具名
     */
    private List<String> selectiveTools = new ArrayList<>();

    /**
     * 目标规则流标识列表（保存时同步绑定关系）
     */
    private List<String> boundFlowKeys = new ArrayList<>();

    /**
     * 目标规则流名称列表（展示用）
     */
    private List<String> boundFlowNames = new ArrayList<>();

    @JsonFormat(pattern = TimeFormats.DATE_TIME_PATTERN, timezone = TimeFormats.ZONE_GMT8)
    private LocalDateTime createTime;

    @JsonFormat(pattern = TimeFormats.DATE_TIME_PATTERN, timezone = TimeFormats.ZONE_GMT8)
    private LocalDateTime updateTime;

    public static MessageRouteVO create(MessageRouteEntity entity) {
        if (entity == null) {
            return null;
        }
        MessageRouteVO vo = new MessageRouteVO();
        vo.setId(entity.getId());
        vo.setConnectionId(entity.getConnectionId());
        vo.setName(entity.getName());
        vo.setFilterType(entity.getFilterType());
        vo.setFilterRule(entity.getFilterRule());
        vo.setDescription(entity.getDescription());
        vo.setStatus(entity.getStatus());
        vo.setTargetKind(entity.getTargetKind() == null ? RouteTargetKind.FLOW : entity.getTargetKind());
        vo.setAgentModel(entity.getAgentModel());
        vo.setAgentConfig(entity.getAgentConfig());
        vo.setApprovalMode(entity.getApprovalMode() == null ? ApprovalMode.SELECTIVE : entity.getApprovalMode());
        vo.setSelectiveTools(entity.getSelectiveTools() == null
                ? new ArrayList<>()
                : new ArrayList<>(entity.getSelectiveTools()));
        vo.setCreateTime(entity.getCreateTime());
        vo.setUpdateTime(entity.getUpdateTime());
        return vo;
    }

    @Data
    public static class PageQuery {
        private String name;
        private Long connectionId;
        private FilterType filterType;
        private TriggerStatus status;
        private String ruleFlowKey;
    }
}
