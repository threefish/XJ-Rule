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
import lombok.AllArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * 消息分发器
 * 消息到达时实时读取连接下已启用的路由，命中路由的目标规则流并集去重后分发
 *
 * @author 黄川 huchuc@vip.qq.com
 * date: 2026/03/18
 */
@Slf4j
@Component
@AllArgsConstructor
public class MessageDispatcher {

    private final RouteSubscriptionManager routeSubscriptionManager;
    private final MessageFilterFactory messageFilterFactory;
    private final MessageDispatchWorker dispatchWorker;

    /**
     * 分发消息到连接下所有命中路由的目标流程
     *
     * @param connectionId 连接ID
     * @param message      消息内容
     */
    public void dispatch(Long connectionId, String message) {
        if (connectionId == null || message == null) {
            log.debug("消息分发跳过: connectionId或message为空");
            return;
        }
        List<RouteSubscriber> matched = matchRoutes(connectionId, message);
        if (matched.isEmpty()) {
            log.debug("消息未命中任何路由: connectionId={}", connectionId);
            return;
        }
        Set<String> flowKeys = flowKeysOf(matched);
        if (flowKeys.isEmpty()) {
            // 只命中智能助手路由：MQ/HTTP 触发没有会话与回复出口，无法开对话轮
            log.info("非会话触发忽略智能助手目标: connectionId={}, 命中路由数={}", connectionId, matched.size());
            return;
        }
        executeFlows(connectionId, message, flowKeys);
    }

    /**
     * 命中该连接下已启用路由的过滤条件。
     * <p>
     * 匹配口径只有这一处：IM 通道要先按目标类型分流再执行，若自己再写一遍过滤就变成两套判断。
     */
    public List<RouteSubscriber> matchRoutes(Long connectionId, String message) {
        List<RouteSubscriber> routes = routeSubscriptionManager.getRoutes(connectionId);
        if (routes.isEmpty()) {
            log.debug("消息分发跳过: 连接下没有启用路由, connectionId={}", connectionId);
            return List.of();
        }
        log.info("开始分发消息: connectionId={}, 路由数量={}", connectionId, routes.size());
        List<RouteSubscriber> matched = new ArrayList<>();
        for (RouteSubscriber route : routes) {
            if (matches(route, message)) {
                log.info("消息命中路由: connectionId={}, routeId={}, 目标类型={}, 目标流程数={}",
                        connectionId, route.getRouteId(), route.getTargetKind(), route.getFlowKeys().size());
                matched.add(route);
            }
        }
        return matched;
    }

    /**
     * 命中路由里的规则流目标，跨路由去重
     */
    public Set<String> flowKeysOf(List<RouteSubscriber> matched) {
        Set<String> flowKeys = new LinkedHashSet<>();
        for (RouteSubscriber route : matched) {
            if (!route.isAgentTarget()) {
                flowKeys.addAll(route.getFlowKeys());
            }
        }
        return flowKeys;
    }

    public void executeFlows(Long connectionId, String message, Set<String> flowKeys) {
        for (String flowKey : flowKeys) {
            try {
                dispatchWorker.execute(flowKey, message, connectionId);
            } catch (Exception e) {
                log.error("分发消息到流程失败: connectionId={}, ruleFlowKey={}, error={}",
                        connectionId, flowKey, e.getMessage(), e);
            }
        }
    }

    private boolean matches(RouteSubscriber route, String message) {
        try {
            return messageFilterFactory.matches(message, route.getFilterRule(), route.getFilterType());
        } catch (Exception e) {
            log.error("过滤规则匹配异常: routeId={}, filterType={}, filterRule={}, error={}",
                    route.getRouteId(), route.getFilterType(), route.getFilterRule(), e.getMessage(), e);
            return false;
        }
    }
}
