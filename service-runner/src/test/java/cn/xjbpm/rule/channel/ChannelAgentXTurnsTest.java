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

package cn.xjbpm.rule.channel;

import cn.xjbpm.rule.agentx.permission.AgentXPermissionMode;
import cn.xjbpm.rule.agentx.permission.AgentXPermissionPolicy;
import cn.xjbpm.rule.dispatcher.RouteSubscriber;
import cn.xjbpm.rule.vo.ApprovalMode;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 旧审批口径 → 轮次权限快照：IM 没有明确拒绝的语义，MANUAL / DENY 都映射成「每个工具先问过用户」。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
class ChannelAgentXTurnsTest {

    @Test
    void autoRouteKeepsOnlyDdlApproval() {
        AgentXPermissionPolicy policy = ChannelAgentXTurns.policyOf(route(ApprovalMode.AUTO));

        assertThat(policy.mode()).isEqualTo(AgentXPermissionMode.AUTO);
        assertThat(policy.approvalTools()).isNull();
        assertThat(policy.askAllTools()).isFalse();
    }

    @Test
    void manualAndDenyRoutesAskForEveryTool() {
        AgentXPermissionPolicy manual = ChannelAgentXTurns.policyOf(route(ApprovalMode.MANUAL));
        AgentXPermissionPolicy deny = ChannelAgentXTurns.policyOf(route(ApprovalMode.DENY));

        assertThat(manual.mode()).isEqualTo(AgentXPermissionMode.SELECTIVE);
        assertThat(manual.askAllTools()).isTrue();
        // DENY 的「未开启无人值守即拒绝」在 IM 里没有等价交互，改为逐条询问
        assertThat(deny.mode()).isEqualTo(AgentXPermissionMode.SELECTIVE);
        assertThat(deny.askAllTools()).isTrue();
        assertThat(manual.toJson()).contains("\"all\":true");
    }

    @Test
    void selectiveRouteCarriesConfiguredToolsAsExtraApprovals() {
        RouteSubscriber route = route(ApprovalMode.SELECTIVE);
        route.setSelectiveTools(List.of("execute_ruleflow", "send_message"));

        AgentXPermissionPolicy policy = ChannelAgentXTurns.policyOf(route);

        assertThat(policy.mode()).isEqualTo(AgentXPermissionMode.SELECTIVE);
        assertThat(policy.askAllTools()).isFalse();
        assertThat(policy.extraTools()).containsExactly("execute_ruleflow", "send_message");
        assertThat(policy.toJson()).contains("\"extra\":[\"execute_ruleflow\",\"send_message\"]");
    }

    @Test
    void missingApprovalModeFallsBackToSelective() {
        RouteSubscriber route = new RouteSubscriber();
        route.setApprovalMode(null);

        AgentXPermissionPolicy policy = ChannelAgentXTurns.policyOf(route);

        // 历史数据没有该列时不能退成「全部自动」，否则旧路由会在无人值守时放行写工具
        assertThat(policy.mode()).isEqualTo(AgentXPermissionMode.SELECTIVE);
        assertThat(policy.askAllTools()).isFalse();
    }

    private static RouteSubscriber route(ApprovalMode mode) {
        RouteSubscriber route = new RouteSubscriber();
        route.setApprovalMode(mode);
        return route;
    }
}
