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

package cn.xjbpm.rule.init;

import cn.xjbpm.rule.common.utils.JsonUtils;
import cn.xjbpm.rule.node.enums.FilterType;
import cn.xjbpm.rule.node.enums.TriggerMode;
import cn.xjbpm.rule.node.enums.TriggerStatus;
import cn.xjbpm.rule.repository.*;
import cn.xjbpm.rule.repository.entity.*;
import cn.xjbpm.rule.utils.SubscriptionKeyUtils;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.*;

/**
 * 把历史长连接触发器迁移为「连接 + 消息路由」两层模型。
 * <p>
 * 幂等条件：触发器 {@code migrated_connection_id IS NULL}，路由 {@code source_binding_id} 唯一。
 * 旧表与旧行一律保留，便于回滚。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
@Slf4j
@Component
@RequiredArgsConstructor
@Order(2)
public class TriggerConnectionMigration implements ApplicationRunner {

    private static final Set<TriggerMode> LONG_CONNECTION_TYPES = EnumSet.of(
            TriggerMode.KAFKA,
            TriggerMode.RABBIT_MQ,
            TriggerMode.MQTT,
            TriggerMode.ROCKETMQ,
            TriggerMode.DINGTALK,
            TriggerMode.FEISHU
    );

    private final TriggerRepository triggerRepository;
    private final TriggerFlowBindingRepository triggerFlowBindingRepository;
    private final ConnectionRepository connectionRepository;
    private final MessageRouteRepository messageRouteRepository;
    private final RouteFlowBindingRepository routeFlowBindingRepository;
    private final TransactionTemplate transactionTemplate;

    @Override
    public void run(ApplicationArguments args) {
        List<TriggerEntity> triggers = triggerRepository.findAllByTypeInAndMigratedConnectionIdIsNull(LONG_CONNECTION_TYPES);
        if (triggers.isEmpty()) {
            log.info("触发器连接迁移: 无需迁移");
            return;
        }
        int[] counters = new int[2];
        for (TriggerEntity trigger : triggers) {
            try {
                transactionTemplate.executeWithoutResult(status -> migrateOne(trigger, counters));
            } catch (Exception e) {
                log.error("触发器连接迁移失败: triggerId={}, name={}, error={}",
                        trigger.getId(), trigger.getName(), e.getMessage(), e);
            }
        }
        log.info("触发器连接迁移完成: 触发器 {} -> 连接 {} -> 路由 {}", triggers.size(), counters[0], counters[1]);
    }

    private void migrateOne(TriggerEntity trigger, int[] counters) {
        Map<String, Object> config = parseConfig(trigger.getContent());
        Long credentialId = toLong(config.get("credentialId"));
        if (credentialId == null) {
            log.warn("触发器缺少凭据配置，跳过迁移: triggerId={}, name={}", trigger.getId(), trigger.getName());
            return;
        }
        String subscriptionKey = SubscriptionKeyUtils.build(trigger.getType(), credentialId, trigger.getContent());
        if (subscriptionKey == null) {
            log.warn("无法计算订阅标识，跳过迁移: triggerId={}, type={}", trigger.getId(), trigger.getType());
            return;
        }

        ConnectionEntity connection = connectionRepository.findBySubscriptionKey(subscriptionKey).orElse(null);
        if (connection == null) {
            connection = new ConnectionEntity();
            connection.setName(trigger.getName());
            connection.setType(trigger.getType());
            connection.setCredentialId(credentialId);
            connection.setSubscriptionKey(subscriptionKey);
            connection.setContent(buildSubscriptionContent(config));
            connection.setStatus(trigger.getStatus() != null ? trigger.getStatus() : TriggerStatus.ENABLED);
            connection = connectionRepository.save(connection);
            counters[0]++;
            log.info("迁移创建连接: connectionId={}, name={}, type={}", connection.getId(), connection.getName(), connection.getType());
        } else if (trigger.getStatus() == TriggerStatus.ENABLED && connection.getStatus() != TriggerStatus.ENABLED) {
            connection.setStatus(TriggerStatus.ENABLED);
            connectionRepository.save(connection);
            log.info("迁移合并连接，提升为启用: connectionId={}", connection.getId());
        }

        for (TriggerFlowBindingEntity binding : triggerFlowBindingRepository.findAllByTriggerId(trigger.getId())) {
            MessageRouteEntity route = messageRouteRepository.findBySourceBindingId(binding.getId());
            if (route == null) {
                route = new MessageRouteEntity();
                route.setConnectionId(connection.getId());
                route.setName(trigger.getName());
                route.setFilterType(trigger.getFilterType() != null ? trigger.getFilterType() : FilterType.NONE);
                route.setFilterRule(trigger.getFilterRule());
                route.setStatus(trigger.getStatus() != null ? trigger.getStatus() : TriggerStatus.ENABLED);
                route.setSourceBindingId(binding.getId());
                route = messageRouteRepository.save(route);
                counters[1]++;
                log.info("迁移创建路由: routeId={}, name={}, connectionId={}", route.getId(), route.getName(), connection.getId());
            }
            if (!routeFlowBindingRepository.existsByRouteIdAndRuleFlowKey(route.getId(), binding.getRuleFlowKey())) {
                RouteFlowBindingEntity routeBinding = new RouteFlowBindingEntity();
                routeBinding.setRouteId(route.getId());
                routeBinding.setRuleFlowKey(binding.getRuleFlowKey());
                routeFlowBindingRepository.save(routeBinding);
            }
        }

        trigger.setMigratedConnectionId(connection.getId());
        triggerRepository.save(trigger);
    }

    private Map<String, Object> parseConfig(String content) {
        if (content == null || content.isBlank()) {
            return Map.of();
        }
        Map<String, Object> config = JsonUtils.json2Obj(content, Map.class);
        return config == null ? Map.of() : config;
    }

    /**
     * 连接只保存订阅参数，过滤条件归路由所有
     */
    private String buildSubscriptionContent(Map<String, Object> config) {
        Map<String, Object> subscription = new LinkedHashMap<>(config);
        subscription.remove("filterType");
        subscription.remove("filterRule");
        return JsonUtils.obj2Json(subscription);
    }

    private Long toLong(Object value) {
        if (value == null) {
            return null;
        }
        String text = String.valueOf(value).trim();
        if (text.isEmpty()) {
            return null;
        }
        try {
            return Long.parseLong(text);
        } catch (NumberFormatException e) {
            log.warn("凭据ID格式不正确: {}", text);
            return null;
        }
    }
}
