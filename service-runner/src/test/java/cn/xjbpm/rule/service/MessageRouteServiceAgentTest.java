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

package cn.xjbpm.rule.service;

import cn.xjbpm.rule.node.enums.FilterType;
import cn.xjbpm.rule.node.enums.RouteTargetKind;
import cn.xjbpm.rule.node.enums.TriggerMode;
import cn.xjbpm.rule.node.enums.TriggerStatus;
import cn.xjbpm.rule.repository.ConnectionRepository;
import cn.xjbpm.rule.repository.MessageRouteRepository;
import cn.xjbpm.rule.repository.RouteFlowBindingRepository;
import cn.xjbpm.rule.repository.RuleFlowRepository;
import cn.xjbpm.rule.repository.entity.ConnectionEntity;
import cn.xjbpm.rule.repository.entity.MessageRouteEntity;
import cn.xjbpm.rule.repository.entity.RouteFlowBindingEntity;
import cn.xjbpm.rule.vo.ApprovalMode;
import cn.xjbpm.rule.vo.MessageRouteVO;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.util.List;
import java.util.Optional;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 路由目标为智能助手时的服务层门控。
 * <p>
 * 这两条门控漏掉任何一条，AGENT 路由都会被静默吞掉：绑定清零自动禁用让路由再也不命中，
 * 而切到 AGENT 时不清绑定，切回 FLOW 会复活一批用户早已看不见的旧流程。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
@ExtendWith(MockitoExtension.class)
class MessageRouteServiceAgentTest {

    private static final Long CONNECTION_ID = 9L;
    private static final Long OTHER_CONNECTION_ID = 10L;
    private static final Long ROUTE_ID = 5L;

    @Mock
    private MessageRouteRepository messageRouteRepository;
    @Mock
    private RouteFlowBindingRepository routeFlowBindingRepository;
    @Mock
    private ConnectionRepository connectionRepository;
    @Mock
    private RuleFlowRepository ruleFlowRepository;
    @Mock
    private ConnectionRuntimeService connectionRuntimeService;

    private MessageRouteService service;

    @BeforeEach
    void setUp() {
        service = new MessageRouteService(messageRouteRepository, routeFlowBindingRepository,
                connectionRepository, ruleFlowRepository, connectionRuntimeService);
        lenient().when(connectionRepository.findById(CONNECTION_ID))
                .thenReturn(Optional.of(connection(CONNECTION_ID)));
        lenient().when(connectionRepository.findById(OTHER_CONNECTION_ID))
                .thenReturn(Optional.of(connection(OTHER_CONNECTION_ID)));
        lenient().when(messageRouteRepository.save(any(MessageRouteEntity.class)))
                .thenAnswer(invocation -> {
                    MessageRouteEntity entity = invocation.getArgument(0);
                    entity.setId(ROUTE_ID);
                    return entity;
                });
        TransactionSynchronizationManager.setActualTransactionActive(true);
    }

    @AfterEach
    void tearDown() {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.clearSynchronization();
        }
        TransactionSynchronizationManager.setActualTransactionActive(false);
    }

    @Test
    void anAgentRouteMustNameAModel() {
        MessageRouteVO vo = routeVO(RouteTargetKind.AGENT);
        vo.setAgentModel("  ");

        assertThatThrownBy(() -> service.save(vo))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("必须指定模型");
        verify(messageRouteRepository, never()).save(any());
    }

    @Test
    void switchingToAgentClearsTheFlowBindings() {
        when(messageRouteRepository.findById(ROUTE_ID))
                .thenReturn(Optional.of(route(ROUTE_ID, RouteTargetKind.FLOW, TriggerStatus.ENABLED)));
        MessageRouteVO vo = routeVO(RouteTargetKind.AGENT);
        vo.setId(ROUTE_ID);
        vo.setAgentModel("deepseek-chat");
        vo.setAgentConfig("{\"ownerId\":\"u_bob\"}");
        vo.setBoundFlowKeys(List.of("flow_old"));

        assertThat(service.save(vo)).isTrue();

        MessageRouteEntity saved = captureSaved();
        assertThat(saved.getTargetKind()).isEqualTo(RouteTargetKind.AGENT);
        assertThat(saved.getAgentModel()).isEqualTo("deepseek-chat");
        assertThat(saved.getAgentConfig()).isEqualTo("{\"ownerId\":\"u_bob\"}");
        verify(routeFlowBindingRepository).deleteAllByRouteId(ROUTE_ID);
        verify(routeFlowBindingRepository, never()).save(any());

        commit();
        verify(connectionRuntimeService).reconcileRoutes(CONNECTION_ID);
    }

    @Test
    void aFlowRouteLeavesTheAgentColumnsEmpty() {
        MessageRouteVO vo = routeVO(RouteTargetKind.FLOW);
        // 前端切换目标类型后残留的模型值不能被写进 FLOW 路由
        vo.setAgentModel("leftover-model");
        vo.setAgentConfig("{\"ownerId\":\"u_bob\"}");
        vo.setBoundFlowKeys(List.of("flow_a", "flow_a"));

        service.save(vo);

        MessageRouteEntity saved = captureSaved();
        assertThat(saved.getTargetKind()).isEqualTo(RouteTargetKind.FLOW);
        assertThat(saved.getAgentModel()).isNull();
        assertThat(saved.getAgentConfig()).isNull();
        // 同一流程重复提交只落一条绑定
        verify(routeFlowBindingRepository, times(1)).save(any(RouteFlowBindingEntity.class));
    }

    @Test
    void movingARouteBetweenConnectionsReconcilesBoth() {
        when(messageRouteRepository.findById(ROUTE_ID))
                .thenReturn(Optional.of(route(ROUTE_ID, RouteTargetKind.AGENT, TriggerStatus.ENABLED)));
        MessageRouteVO vo = routeVO(RouteTargetKind.AGENT);
        vo.setId(ROUTE_ID);
        vo.setAgentModel("deepseek-chat");
        vo.setConnectionId(OTHER_CONNECTION_ID);

        service.save(vo);
        commit();

        verify(connectionRuntimeService).reconcileRoutes(CONNECTION_ID);
        verify(connectionRuntimeService).reconcileRoutes(OTHER_CONNECTION_ID);
    }

    @Test
    void emptiedFlowRoutesAreDisabledButAgentRoutesSurvive() {
        MessageRouteEntity flowRoute = route(1L, RouteTargetKind.FLOW, TriggerStatus.ENABLED);
        MessageRouteEntity agentRoute = route(2L, RouteTargetKind.AGENT, TriggerStatus.ENABLED);
        agentRoute.setConnectionId(OTHER_CONNECTION_ID);
        when(routeFlowBindingRepository.findAllByRuleFlowKey("flow_gone"))
                .thenReturn(List.of(binding(1L, "flow_gone"), binding(2L, "flow_gone")));
        when(messageRouteRepository.findById(1L)).thenReturn(Optional.of(flowRoute));
        when(messageRouteRepository.findById(2L)).thenReturn(Optional.of(agentRoute));
        // 规则流删除后 FLOW 路由一条绑定都不剩，AGENT 路由本来就没有绑定
        when(routeFlowBindingRepository.countByRouteId(1L)).thenReturn(0L);

        Set<Long> connectionIds = service.removeFlowBindings("flow_gone");

        assertThat(connectionIds).containsExactlyInAnyOrder(CONNECTION_ID, OTHER_CONNECTION_ID);
        assertThat(flowRoute.getStatus()).isEqualTo(TriggerStatus.DISABLED);
        assertThat(agentRoute.getStatus()).isEqualTo(TriggerStatus.ENABLED);
        verify(messageRouteRepository).save(flowRoute);
        verify(messageRouteRepository, never()).save(agentRoute);
        verify(routeFlowBindingRepository, never()).countByRouteId(2L);
    }

    @Test
    void aFlowRouteThatStillHasBindingsStaysEnabled() {
        MessageRouteEntity flowRoute = route(1L, RouteTargetKind.FLOW, TriggerStatus.ENABLED);
        when(routeFlowBindingRepository.findAllByRuleFlowKey("flow_gone"))
                .thenReturn(List.of(binding(1L, "flow_gone")));
        when(messageRouteRepository.findById(1L)).thenReturn(Optional.of(flowRoute));
        when(routeFlowBindingRepository.countByRouteId(1L)).thenReturn(2L);

        service.removeFlowBindings("flow_gone");

        assertThat(flowRoute.getStatus()).isEqualTo(TriggerStatus.ENABLED);
        verify(messageRouteRepository, never()).save(any());
    }

    @Test
    void onlyLongConnectionsAcceptRoutes() {
        when(connectionRepository.findById(CONNECTION_ID))
                .thenReturn(Optional.of(connectionWithTriggerMode(TriggerMode.SCHEDULED)));

        assertThatThrownBy(() -> service.save(routeVO(RouteTargetKind.FLOW)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("仅长连接支持消息路由");
    }

    @Test
    void agentRouteDefaultsToSelectiveApproval() {
        MessageRouteVO vo = routeVO(RouteTargetKind.AGENT);
        vo.setAgentModel("deepseek-chat");
        vo.setApprovalMode(null);

        service.save(vo);

        // 不选对话权限时保持服务端默认：只读自动、写操作仍需审批
        assertThat(captureSaved().getApprovalMode()).isEqualTo(ApprovalMode.SELECTIVE);
    }

    @Test
    void anExplicitApprovalModeIsPersisted() {
        MessageRouteVO vo = routeVO(RouteTargetKind.AGENT);
        vo.setAgentModel("deepseek-chat");
        vo.setApprovalMode(ApprovalMode.AUTO);

        service.save(vo);

        assertThat(captureSaved().getApprovalMode()).isEqualTo(ApprovalMode.AUTO);
    }

    @Test
    void agentRouteKeepsTheExtraApprovalTools() {
        MessageRouteVO vo = routeVO(RouteTargetKind.AGENT);
        vo.setAgentModel("deepseek-chat");
        vo.setApprovalMode(ApprovalMode.SELECTIVE);
        vo.setSelectiveTools(List.of(" query_db ", "fetch_url", "query_db", "  ", ""));

        service.save(vo);

        // 去空白、去重且保持选择顺序
        assertThat(captureSaved().getSelectiveTools()).containsExactly("query_db", "fetch_url");
    }

    @Test
    void aFlowRouteDoesNotKeepStaleApprovalTools() {
        MessageRouteVO vo = routeVO(RouteTargetKind.FLOW);
        vo.setSelectiveTools(List.of("query_db"));
        vo.setBoundFlowKeys(List.of("flow_a"));

        service.save(vo);

        assertThat(captureSaved().getSelectiveTools()).isEmpty();
    }

    @Test
    void aFlowRouteDoesNotKeepAStaleApprovalMode() {
        MessageRouteVO vo = routeVO(RouteTargetKind.FLOW);
        // 从 AGENT 切回 FLOW 后残留的完全权限不能被存进规则流路由
        vo.setApprovalMode(ApprovalMode.AUTO);
        vo.setBoundFlowKeys(List.of("flow_a"));

        service.save(vo);

        assertThat(captureSaved().getApprovalMode()).isEqualTo(ApprovalMode.SELECTIVE);
    }

    @Test
    void aFilterExpressionIsMandatoryOnceAFilterTypeIsChosen() {
        MessageRouteVO vo = routeVO(RouteTargetKind.AGENT);
        vo.setAgentModel("deepseek-chat");
        vo.setFilterType(FilterType.SPEL);

        assertThatThrownBy(() -> service.save(vo))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("匹配表达式不能为空");
    }

    @Test
    void aFilterDescriptionIsMandatoryOnceAFilterExpressionIsSet() {
        MessageRouteVO vo = routeVO(RouteTargetKind.AGENT);
        vo.setAgentModel("deepseek-chat");
        vo.setFilterType(FilterType.SPEL);
        vo.setFilterRule("text.content == 'hi'");

        assertThatThrownBy(() -> service.save(vo))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("匹配说明不能为空");
    }

    @Test
    void aFilterDescriptionIsPersistedWithTheRoute() {
        MessageRouteVO vo = routeVO(RouteTargetKind.FLOW);
        vo.setBoundFlowKeys(List.of("flow_a"));
        vo.setFilterType(FilterType.SPEL);
        vo.setFilterRule("type == 'payment'");
        vo.setDescription("只接收支付消息");

        service.save(vo);

        assertThat(captureSaved().getDescription()).isEqualTo("只接收支付消息");
    }

    private MessageRouteVO routeVO(RouteTargetKind targetKind) {
        MessageRouteVO vo = new MessageRouteVO();
        vo.setConnectionId(CONNECTION_ID);
        vo.setName("消息路由");
        vo.setTargetKind(targetKind);
        return vo;
    }

    private MessageRouteEntity route(Long id, RouteTargetKind targetKind, TriggerStatus status) {
        MessageRouteEntity entity = new MessageRouteEntity();
        entity.setId(id);
        entity.setConnectionId(CONNECTION_ID);
        entity.setName("消息路由");
        entity.setFilterType(FilterType.NONE);
        entity.setTargetKind(targetKind);
        entity.setStatus(status);
        return entity;
    }

    private RouteFlowBindingEntity binding(Long routeId, String flowKey) {
        RouteFlowBindingEntity binding = new RouteFlowBindingEntity();
        binding.setRouteId(routeId);
        binding.setRuleFlowKey(flowKey);
        return binding;
    }

    private ConnectionEntity connection(Long id) {
        return connectionWithTriggerMode(TriggerMode.WECOM_AIBOT, id);
    }

    private ConnectionEntity connectionWithTriggerMode(TriggerMode type) {
        return connectionWithTriggerMode(type, CONNECTION_ID);
    }

    private ConnectionEntity connectionWithTriggerMode(TriggerMode type, Long id) {
        ConnectionEntity entity = new ConnectionEntity();
        entity.setId(id);
        entity.setName("连接");
        entity.setType(type);
        entity.setStatus(TriggerStatus.ENABLED);
        return entity;
    }

    private MessageRouteEntity captureSaved() {
        ArgumentCaptor<MessageRouteEntity> captor = ArgumentCaptor.forClass(MessageRouteEntity.class);
        verify(messageRouteRepository).save(captor.capture());
        return captor.getValue();
    }

    /**
     * 触发已注册的事务后置操作，等价于事务提交成功。
     */
    private void commit() {
        for (TransactionSynchronization synchronization : TransactionSynchronizationManager.getSynchronizations()) {
            synchronization.afterCommit();
        }
    }
}
