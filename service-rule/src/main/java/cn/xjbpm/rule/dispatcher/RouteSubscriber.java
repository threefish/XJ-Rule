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

package cn.xjbpm.rule.dispatcher;

import cn.xjbpm.rule.node.enums.FilterType;
import cn.xjbpm.rule.node.enums.RouteTargetKind;
import cn.xjbpm.rule.vo.ApprovalMode;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * 运行时路由订阅者：匹配条件 + 目标（规则流集合或智能助手配置）。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
@Data
@AllArgsConstructor
@NoArgsConstructor
public class RouteSubscriber {

    private Long routeId;

    private FilterType filterType;

    private String filterRule;

    private Set<String> flowKeys = new LinkedHashSet<>();

    /**
     * 目标类型，历史数据为空时按规则流处理
     */
    private RouteTargetKind targetKind = RouteTargetKind.FLOW;

    /**
     * AGENT 目标使用的模型
     */
    private String agentModel;

    /**
     * AGENT 目标的扩展配置（JSON）
     */
    private String agentConfig;

    /**
     * AGENT 目标的对话权限，决定 IM 里是否逐条弹审批
     */
    private ApprovalMode approvalMode = ApprovalMode.SELECTIVE;

    /**
     * 选择性审批时额外要求审批的工具名
     */
    private List<String> selectiveTools = new ArrayList<>();

    public boolean isAgentTarget() {
        return targetKind == RouteTargetKind.AGENT;
    }
}
