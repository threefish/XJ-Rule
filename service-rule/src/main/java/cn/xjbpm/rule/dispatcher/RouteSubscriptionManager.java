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

import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 运行时路由表：连接ID -> 该连接下已启用的路由。
 * <p>
 * 整体替换而非逐条增删，避免并发读到中间状态。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
@Slf4j
@Component
public class RouteSubscriptionManager {

    private final Map<Long, List<RouteSubscriber>> routeMap = new ConcurrentHashMap<>();

    public void replaceRoutes(Long connectionId, List<RouteSubscriber> routes) {
        if (connectionId == null) {
            return;
        }
        if (routes == null || routes.isEmpty()) {
            routeMap.remove(connectionId);
            log.info("连接路由已清空: connectionId={}", connectionId);
            return;
        }
        routeMap.put(connectionId, List.copyOf(routes));
        log.info("连接路由已刷新: connectionId={}, 路由数={}, 目标流程数={}",
                connectionId, routes.size(), routes.stream().mapToInt(r -> r.getFlowKeys().size()).sum());
    }

    public List<RouteSubscriber> getRoutes(Long connectionId) {
        if (connectionId == null) {
            return List.of();
        }
        return routeMap.getOrDefault(connectionId, List.of());
    }

    public void remove(Long connectionId) {
        if (connectionId == null) {
            return;
        }
        if (routeMap.remove(connectionId) != null) {
            log.info("移除连接路由: connectionId={}", connectionId);
        }
    }

    public void clear() {
        routeMap.clear();
        log.info("已清空所有连接路由");
    }
}
