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

import cn.xjbpm.rule.channel.wechat.WeChatBotStatus;
import cn.xjbpm.rule.channel.wecom.WeComAiBotStatus;
import cn.xjbpm.rule.consumer.MQMessageConsumer;
import cn.xjbpm.rule.custom.CredentialsManager;
import cn.xjbpm.rule.custom.EngineServices;
import cn.xjbpm.rule.dispatcher.RouteSubscriber;
import cn.xjbpm.rule.dispatcher.RouteSubscriptionManager;
import cn.xjbpm.rule.engine.runtime.model.credentials.*;
import cn.xjbpm.rule.manager.ResourceCacheManager;
import cn.xjbpm.rule.node.enums.RouteTargetKind;
import cn.xjbpm.rule.node.enums.TriggerMode;
import cn.xjbpm.rule.node.enums.TriggerStatus;
import cn.xjbpm.rule.repository.ConnectionRepository;
import cn.xjbpm.rule.repository.MessageRouteRepository;
import cn.xjbpm.rule.repository.RouteFlowBindingRepository;
import cn.xjbpm.rule.repository.entity.ConnectionEntity;
import cn.xjbpm.rule.repository.entity.MessageRouteEntity;
import cn.xjbpm.rule.repository.entity.RouteFlowBindingEntity;
import lombok.AllArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.stereotype.Service;

import java.util.*;
import java.util.stream.Collectors;

/**
 * 连接运行时服务。
 * <p>
 * 唯一收敛入口：根据连接记录与路由配置，按需建立/断开真实消费者并同步内存路由表。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
@Service
@Slf4j
@AllArgsConstructor
public class ConnectionRuntimeService implements DisposableBean {

    private final ConnectionRepository connectionRepository;
    private final MessageRouteRepository messageRouteRepository;
    private final RouteFlowBindingRepository routeFlowBindingRepository;
    private final RouteSubscriptionManager routeSubscriptionManager;
    private final ResourceCacheManager resourceCacheManager;
    private final MQMessageConsumer mqMessageConsumer;
    private final EngineServices engineServices;

    /**
     * 同步单个连接：启用则确保消费者与路由存在，禁用则断开消费者并清空路由。
     *
     * @param connectionId 连接ID
     */
    public void reconcile(Long connectionId) {
        if (connectionId == null) {
            return;
        }
        ConnectionEntity connection = connectionRepository.findById(connectionId).orElse(null);
        if (connection == null) {
            log.info("连接不存在，清理运行时资源: connectionId={}", connectionId);
            resourceCacheManager.disconnectConnection(connectionId);
            return;
        }
        if (connection.getStatus() != TriggerStatus.ENABLED) {
            log.info("连接已禁用，断开运行时资源: connectionId={}, name={}", connectionId, connection.getName());
            resourceCacheManager.disconnectConnection(connectionId);
            return;
        }
        List<RouteSubscriber> routes = buildRouteSubscribers(connectionId);
        routeSubscriptionManager.replaceRoutes(connectionId, routes);
        log.info("同步连接路由: connectionId={}, name={}, 启用路由数={}", connectionId, connection.getName(), routes.size());

        if (resourceCacheManager.hasConnection(connectionId)) {
            log.debug("连接消费者已存在，无需重建: connectionId={}", connectionId);
            return;
        }
        startConsumer(connection);
    }

    /**
     * 仅刷新路由，不影响已建立的消费者。
     *
     * @param connectionId 连接ID
     */
    public void reconcileRoutes(Long connectionId) {
        if (connectionId == null) {
            return;
        }
        ConnectionEntity connection = connectionRepository.findById(connectionId).orElse(null);
        if (connection == null || connection.getStatus() != TriggerStatus.ENABLED) {
            routeSubscriptionManager.remove(connectionId);
            return;
        }
        List<RouteSubscriber> routes = buildRouteSubscribers(connectionId);
        routeSubscriptionManager.replaceRoutes(connectionId, routes);
        log.info("刷新连接路由: connectionId={}, 启用路由数={}", connectionId, routes.size());
    }

    /**
     * 启动时恢复所有启用连接
     */
    public void recoverAll() {
        List<ConnectionEntity> connections = connectionRepository.findAllByStatus(TriggerStatus.ENABLED);
        log.info("开始恢复连接运行时资源, 启用连接数={}", connections.size());
        for (ConnectionEntity connection : connections) {
            try {
                reconcile(connection.getId());
            } catch (Exception e) {
                log.error("恢复连接失败: connectionId={}, name={}, error={}",
                        connection.getId(), connection.getName(), e.getMessage(), e);
            }
        }
        log.info("连接运行时资源恢复完成");
    }

    /**
     * 断开指定连接的运行时资源
     *
     * @param connectionId 连接ID
     */
    public void disconnect(Long connectionId) {
        resourceCacheManager.disconnectConnection(connectionId);
    }

    /**
     * 强制重建消费者：先断开再同步。
     * <p>
     * 凭据在外部被改写（如重新扫码换了 bot_token）时，仅 reconcile 会因为槽位仍在而直接返回，
     * 旧客户端带着旧令牌继续跑。断开会停掉线程并移除槽位，随后才会真正按新凭据建连。
     *
     * @param connectionId 连接ID
     */
    public void restart(Long connectionId) {
        if (connectionId == null) {
            return;
        }
        disconnect(connectionId);
        reconcile(connectionId);
    }

    /**
     * 判断连接是否已建立
     *
     * @param connectionId 连接ID
     * @return 是否已连接
     */
    public boolean isConnected(Long connectionId) {
        return resourceCacheManager.isLive(connectionId);
    }

    /**
     * 企微机器人运行状态，非企微连接或槽位不存在时返回 null。
     *
     * @param connectionId 连接ID
     * @return 运行状态
     */
    public WeComAiBotStatus wecomAiBotStatus(Long connectionId) {
        return resourceCacheManager.wecomAiBotStatus(connectionId);
    }

    /**
     * 微信运行状态，非微信连接或槽位不存在时返回 null。
     *
     * @param connectionId 连接ID
     * @return 运行状态
     */
    public WeChatBotStatus weChatBotStatus(Long connectionId) {
        return resourceCacheManager.weChatBotStatus(connectionId);
    }

    private List<RouteSubscriber> buildRouteSubscribers(Long connectionId) {
        List<MessageRouteEntity> routes = messageRouteRepository.findAllByConnectionId(connectionId).stream()
                .filter(route -> route.getStatus() == TriggerStatus.ENABLED)
                .sorted(Comparator.comparing(MessageRouteEntity::getId))
                .collect(Collectors.toList());
        if (routes.isEmpty()) {
            return List.of();
        }
        List<Long> routeIds = routes.stream().map(MessageRouteEntity::getId).collect(Collectors.toList());
        Map<Long, Set<String>> flowKeyMap = new HashMap<>();
        for (RouteFlowBindingEntity binding : routeFlowBindingRepository.findAllByRouteIdIn(routeIds)) {
            flowKeyMap.computeIfAbsent(binding.getRouteId(), k -> new LinkedHashSet<>()).add(binding.getRuleFlowKey());
        }
        List<RouteSubscriber> subscribers = new ArrayList<>(routes.size());
        for (MessageRouteEntity route : routes) {
            RouteTargetKind targetKind = route.getTargetKind() == null ? RouteTargetKind.FLOW : route.getTargetKind();
            Set<String> flowKeys = flowKeyMap.get(route.getId());
            // 只有目标是规则流的路由才因「没有绑定」而无效。AGENT 路由不查绑定表，
            // 沿用原来的无条件跳过会把智能助手路由静默吞掉
            if (targetKind == RouteTargetKind.FLOW && (flowKeys == null || flowKeys.isEmpty())) {
                continue;
            }
            subscribers.add(new RouteSubscriber(route.getId(), route.getFilterType(), route.getFilterRule(),
                    flowKeys == null ? new LinkedHashSet<>() : flowKeys, targetKind,
                    route.getAgentModel(), route.getAgentConfig(), ApprovalPolicy.effectiveMode(route.getApprovalMode()),
                    route.getSelectiveTools() == null ? new ArrayList<>() : route.getSelectiveTools()));
        }
        return subscribers;
    }

    private void startConsumer(ConnectionEntity connection) {
        Long connectionId = connection.getId();
        String credentialId = String.valueOf(connection.getCredentialId());
        CredentialsManager credentialsManager = engineServices.getCredentialsManager();
        TriggerMode type = connection.getType();
        log.info("启动连接消费者: connectionId={}, name={}, type={}, credentialId={}",
                connectionId, connection.getName(), type, credentialId);
        try {
            switch (type) {
                case RABBIT_MQ: {
                    RabbitMQCredential credential = credentialsManager.getRabbitMQCredential(credentialId);
                    if (credential == null) {
                        log.error("RabbitMQ凭据不存在: connectionId={}, credentialId={}", connectionId, credentialId);
                        return;
                    }
                    mqMessageConsumer.startRabbitMQConsumer(connection, credential);
                    break;
                }
                case KAFKA: {
                    KafkaCredential credential = credentialsManager.getKafkaCredential(credentialId);
                    if (credential == null) {
                        log.error("Kafka凭据不存在: connectionId={}, credentialId={}", connectionId, credentialId);
                        return;
                    }
                    mqMessageConsumer.startKafkaConsumer(connection, credential);
                    break;
                }
                case MQTT: {
                    MQTTCredential credential = credentialsManager.getMQTTCredential(credentialId);
                    if (credential == null) {
                        log.error("MQTT凭据不存在: connectionId={}, credentialId={}", connectionId, credentialId);
                        return;
                    }
                    mqMessageConsumer.startMQTTConsumer(connection, credential);
                    break;
                }
                case DINGTALK: {
                    DingtalkCredential credential = credentialsManager.getDingtalkCredential(credentialId);
                    if (credential == null) {
                        log.error("钉钉凭据不存在: connectionId={}, credentialId={}", connectionId, credentialId);
                        return;
                    }
                    mqMessageConsumer.startDingtalkConsumer(connection, credential);
                    break;
                }
                case FEISHU: {
                    FeishuCredential credential = credentialsManager.getFeishuCredential(credentialId);
                    if (credential == null) {
                        log.error("飞书凭据不存在: connectionId={}, credentialId={}", connectionId, credentialId);
                        return;
                    }
                    mqMessageConsumer.startFeishuConsumer(connection, credential);
                    break;
                }
                case ROCKETMQ: {
                    RocketMQCredential credential = credentialsManager.getRocketMQCredential(credentialId);
                    if (credential == null) {
                        log.error("RocketMQ凭据不存在: connectionId={}, credentialId={}", connectionId, credentialId);
                        return;
                    }
                    mqMessageConsumer.startRocketMQConsumer(connection, credential);
                    break;
                }
                case WECOM_AIBOT: {
                    WecomAiBotCredential credential = credentialsManager.getWecomAiBotCredential(credentialId);
                    if (credential == null) {
                        log.error("企微机器人凭据不存在: connectionId={}, credentialId={}", connectionId, credentialId);
                        return;
                    }
                    mqMessageConsumer.startWecomAiBotConsumer(connection, credential);
                    break;
                }
                case WECHAT: {
                    WeChatBotCredential credential = credentialsManager.getWeChatBotCredential(credentialId);
                    if (credential == null) {
                        log.error("微信凭据不存在: connectionId={}, credentialId={}", connectionId, credentialId);
                        return;
                    }
                    mqMessageConsumer.startWeChatConsumer(connection, credential);
                    break;
                }
                default:
                    log.warn("连接类型不支持长连接消费: connectionId={}, type={}", connectionId, type);
            }
        } catch (Exception e) {
            log.error("启动连接消费者失败: connectionId={}, type={}, error={}", connectionId, type, e.getMessage(), e);
        }
    }

    @Override
    public void destroy() {
        log.info("ConnectionRuntimeService销毁，开始断开所有连接...");
        resourceCacheManager.disconnectAll();
        log.info("所有连接已断开");
    }
}
