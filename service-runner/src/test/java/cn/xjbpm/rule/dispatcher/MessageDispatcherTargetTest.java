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

import cn.xjbpm.rule.filter.MessageFilterFactory;
import cn.xjbpm.rule.node.enums.FilterType;
import cn.xjbpm.rule.node.enums.RouteTargetKind;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * 分发器按目标类型分流：规则流照常执行，智能助手目标只在有会话时才有意义。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
@ExtendWith(MockitoExtension.class)
class MessageDispatcherTargetTest {

    private static final Long CONNECTION_ID = 9L;
    private static final String MESSAGE = "{\"orderId\":\"A1\"}";

    @Mock
    private RouteSubscriptionManager routeSubscriptionManager;
    @Mock
    private MessageFilterFactory messageFilterFactory;
    @Mock
    private MessageDispatchWorker dispatchWorker;

    private MessageDispatcher dispatcher;

    @BeforeEach
    void setUp() {
        dispatcher = new MessageDispatcher(routeSubscriptionManager, messageFilterFactory, dispatchWorker);
    }

    @Test
    void anAgentRouteWithoutFlowBindingsStillMatches() {
        RouteSubscriber agent = route(1L, RouteTargetKind.AGENT, Set.of());
        when(routeSubscriptionManager.getRoutes(CONNECTION_ID)).thenReturn(List.of(agent));
        when(messageFilterFactory.matches(anyString(), any(), any())).thenReturn(true);

        // 空绑定是智能助手路由的常态，若按规则流的口径把它当垃圾跳过，AGENT 目标会被无声吞掉
        assertThat(dispatcher.matchRoutes(CONNECTION_ID, MESSAGE)).containsExactly(agent);
    }

    @Test
    void dispatchOfOnlyAnAgentRouteStartsNoFlow() {
        when(routeSubscriptionManager.getRoutes(CONNECTION_ID))
                .thenReturn(List.of(route(1L, RouteTargetKind.AGENT, Set.of())));
        when(messageFilterFactory.matches(anyString(), any(), any())).thenReturn(true);

        dispatcher.dispatch(CONNECTION_ID, MESSAGE);

        // 没有会话与回复出口（MQ/HTTP 触发），开不了对话轮，只能不执行
        verifyNoInteractions(dispatchWorker);
    }

    @Test
    void dispatchOfAFlowRouteWithoutBindingsStartsNoFlow() {
        when(routeSubscriptionManager.getRoutes(CONNECTION_ID))
                .thenReturn(List.of(route(2L, RouteTargetKind.FLOW, Set.of())));
        when(messageFilterFactory.matches(anyString(), any(), any())).thenReturn(true);

        dispatcher.dispatch(CONNECTION_ID, MESSAGE);

        verifyNoInteractions(dispatchWorker);
    }

    @Test
    void dispatchRunsFlowTargetsAndIgnoresAgentTargets() {
        when(routeSubscriptionManager.getRoutes(CONNECTION_ID)).thenReturn(List.of(
                route(1L, RouteTargetKind.FLOW, Set.of("flow_a")),
                route(2L, RouteTargetKind.AGENT, Set.of("should_be_ignored"))));
        when(messageFilterFactory.matches(anyString(), any(), any())).thenReturn(true);

        dispatcher.dispatch(CONNECTION_ID, MESSAGE);

        verify(dispatchWorker).execute(eq("flow_a"), eq(MESSAGE), eq(CONNECTION_ID));
        verify(dispatchWorker, never()).execute(eq("should_be_ignored"), any(), any());
    }

    @Test
    void flowKeysAcrossRoutesAreDeduplicated() {
        List<RouteSubscriber> matched = List.of(
                route(1L, RouteTargetKind.FLOW, new LinkedHashSet<>(List.of("flow_a", "flow_b"))),
                route(2L, RouteTargetKind.FLOW, new LinkedHashSet<>(List.of("flow_b"))),
                route(3L, RouteTargetKind.AGENT, Set.of()));

        // 两条路由绑同一个流程时只跑一遍，重复触发是事故而不是优化
        assertThat(dispatcher.flowKeysOf(matched)).containsExactly("flow_a", "flow_b");
    }

    @Test
    void aHistoricalRouteWithoutATargetKindIsTreatedAsAFlow() {
        RouteSubscriber legacy = route(4L, null, Set.of("flow_legacy"));

        assertThat(dispatcher.flowKeysOf(List.of(legacy))).containsExactly("flow_legacy");
    }

    @Test
    void aFilterBlowingUpSkipsOnlyThatRoute() {
        RouteSubscriber broken = route(5L, RouteTargetKind.FLOW, Set.of("flow_broken"));
        RouteSubscriber healthy = route(6L, RouteTargetKind.FLOW, Set.of("flow_healthy"));
        when(routeSubscriptionManager.getRoutes(CONNECTION_ID)).thenReturn(List.of(broken, healthy));
        when(messageFilterFactory.matches(anyString(), any(), any()))
                .thenThrow(new IllegalStateException("表达式语法错误"))
                .thenReturn(true);

        dispatcher.dispatch(CONNECTION_ID, MESSAGE);

        verify(dispatchWorker).execute(eq("flow_healthy"), any(), any());
        verify(dispatchWorker, never()).execute(eq("flow_broken"), any(), any());
    }

    @Test
    void dispatchWithoutConnectionOrPayloadDoesNothing() {
        dispatcher.dispatch(null, MESSAGE);
        dispatcher.dispatch(CONNECTION_ID, null);

        verifyNoInteractions(routeSubscriptionManager);
        verifyNoInteractions(dispatchWorker);
    }

    private RouteSubscriber route(Long routeId, RouteTargetKind targetKind, Set<String> flowKeys) {
        RouteSubscriber route = new RouteSubscriber();
        route.setRouteId(routeId);
        route.setFilterType(FilterType.NONE);
        route.setTargetKind(targetKind);
        route.setFlowKeys(new LinkedHashSet<>(flowKeys));
        return route;
    }
}
