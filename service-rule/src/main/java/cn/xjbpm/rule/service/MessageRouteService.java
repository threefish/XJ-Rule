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
import cn.xjbpm.rule.node.enums.TriggerStatus;
import cn.xjbpm.rule.repository.ConnectionRepository;
import cn.xjbpm.rule.repository.MessageRouteRepository;
import cn.xjbpm.rule.repository.RouteFlowBindingRepository;
import cn.xjbpm.rule.repository.RuleFlowRepository;
import cn.xjbpm.rule.repository.entity.ConnectionEntity;
import cn.xjbpm.rule.repository.entity.MessageRouteEntity;
import cn.xjbpm.rule.repository.entity.RouteFlowBindingEntity;
import cn.xjbpm.rule.repository.entity.RuleFlowEntity;
import cn.xjbpm.rule.utils.SubscriptionKeyUtils;
import cn.xjbpm.rule.utils.TransactionOptDelayerHolder;
import cn.xjbpm.rule.vo.ApprovalMode;
import cn.xjbpm.rule.vo.MessageRouteVO;
import cn.xjbpm.rule.vo.RuleFlowVO;
import jakarta.persistence.criteria.Predicate;
import lombok.AllArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.Assert;
import org.springframework.util.StringUtils;

import java.util.*;
import java.util.stream.Collectors;

/**
 * 消息路由服务
 *
 * @author 黄川 huchuc@vip.qq.com
 */
@Service
@Slf4j
@AllArgsConstructor
public class MessageRouteService {

    private final MessageRouteRepository messageRouteRepository;
    private final RouteFlowBindingRepository routeFlowBindingRepository;
    private final ConnectionRepository connectionRepository;
    private final RuleFlowRepository ruleFlowRepository;
    private final ConnectionRuntimeService connectionRuntimeService;

    /**
     * 分页查询路由
     */
    public Page<MessageRouteVO> findPage(MessageRouteVO.PageQuery query, Pageable pageable) {
        Specification<MessageRouteEntity> spec = (root, cq, cb) -> {
            List<Predicate> predicates = new ArrayList<>();
            if (StringUtils.hasText(query.getName())) {
                predicates.add(cb.like(root.get("name"), "%" + query.getName() + "%"));
            }
            if (query.getConnectionId() != null) {
                predicates.add(cb.equal(root.get("connectionId"), query.getConnectionId()));
            }
            if (query.getFilterType() != null) {
                predicates.add(cb.equal(root.get("filterType"), query.getFilterType()));
            }
            if (query.getStatus() != null) {
                predicates.add(cb.equal(root.get("status"), query.getStatus()));
            }
            if (StringUtils.hasText(query.getRuleFlowKey())) {
                List<Long> routeIds = routeFlowBindingRepository.findAllByRuleFlowKey(query.getRuleFlowKey()).stream()
                        .map(RouteFlowBindingEntity::getRouteId)
                        .distinct()
                        .collect(Collectors.toList());
                if (routeIds.isEmpty()) {
                    return cb.disjunction();
                }
                predicates.add(root.get("id").in(routeIds));
            }
            return cb.and(predicates.toArray(new Predicate[0]));
        };
        Page<MessageRouteEntity> page = messageRouteRepository.findAll(spec, pageable);
        List<MessageRouteVO> content = toVOs(page.getContent());
        return new PageImpl<>(content, page.getPageable(), page.getTotalElements());
    }

    /**
     * 路由详情
     */
    public MessageRouteVO findById(Long id) {
        MessageRouteEntity entity = messageRouteRepository.findById(id).orElse(null);
        if (entity == null) {
            return null;
        }
        List<MessageRouteVO> vos = toVOs(List.of(entity));
        return vos.isEmpty() ? null : vos.get(0);
    }

    /**
     * 保存路由（新增或更新）
     */
    @Transactional(rollbackFor = Exception.class)
    public boolean save(MessageRouteVO vo) {
        Assert.notNull(vo.getConnectionId(), "请选择所属连接");
        ConnectionEntity connection = connectionRepository.findById(vo.getConnectionId()).orElse(null);
        Assert.notNull(connection, "所属连接不存在");
        Assert.isTrue(SubscriptionKeyUtils.isLongConnection(connection.getType()), "仅长连接支持消息路由");
        FilterType filterType = vo.getFilterType() != null ? vo.getFilterType() : FilterType.NONE;
        if (filterType != FilterType.NONE) {
            Assert.isTrue(StringUtils.hasText(vo.getFilterRule()), "匹配表达式不能为空");
            Assert.isTrue(StringUtils.hasText(vo.getDescription()), "匹配说明不能为空");
        }
        RouteTargetKind targetKind = vo.getTargetKind() != null ? vo.getTargetKind() : RouteTargetKind.FLOW;
        if (targetKind == RouteTargetKind.AGENT) {
            Assert.isTrue(StringUtils.hasText(vo.getAgentModel()), "交给智能助手的路由必须指定模型");
        }
        ApprovalMode approvalMode = vo.getApprovalMode() != null ? vo.getApprovalMode() : ApprovalMode.SELECTIVE;

        MessageRouteEntity entity;
        Long oldConnectionId = null;
        if (vo.getId() == null) {
            entity = new MessageRouteEntity();
        } else {
            entity = messageRouteRepository.findById(vo.getId()).orElse(null);
            Assert.notNull(entity, "路由不存在");
            oldConnectionId = entity.getConnectionId();
        }
        entity.setConnectionId(vo.getConnectionId());
        entity.setName(vo.getName());
        entity.setFilterType(filterType);
        entity.setFilterRule(vo.getFilterRule());
        entity.setDescription(filterType == FilterType.NONE ? null : vo.getDescription());
        entity.setTargetKind(targetKind);
        entity.setAgentModel(targetKind == RouteTargetKind.AGENT ? vo.getAgentModel() : null);
        entity.setAgentConfig(targetKind == RouteTargetKind.AGENT ? vo.getAgentConfig() : null);
        // 对话权限只对智能助手目标生效；FLOW 路由落默认值，避免切回 AGENT 时复活旧权限
        entity.setApprovalMode(targetKind == RouteTargetKind.AGENT ? approvalMode : ApprovalMode.SELECTIVE);
        entity.setSelectiveTools(targetKind == RouteTargetKind.AGENT
                ? normalizeSelectiveTools(vo.getSelectiveTools())
                : new ArrayList<>());
        if (vo.getStatus() != null) {
            entity.setStatus(vo.getStatus());
        } else if (entity.getStatus() == null) {
            entity.setStatus(TriggerStatus.ENABLED);
        }
        messageRouteRepository.save(entity);

        // 目标为智能助手时清空规则流绑定：否则切回 FLOW 会复活一批用户已经看不见的旧绑定
        List<String> flowKeys = targetKind == RouteTargetKind.AGENT
                ? List.of()
                : (vo.getBoundFlowKeys() != null ? vo.getBoundFlowKeys() : new ArrayList<>());
        syncBindings(entity.getId(), flowKeys);

        final Long routeId = entity.getId();
        final Long newConnectionId = entity.getConnectionId();
        final Long previousConnectionId = oldConnectionId;
        TransactionOptDelayerHolder.executeAfterTransactionCommit(() -> {
            if (previousConnectionId != null && !previousConnectionId.equals(newConnectionId)) {
                connectionRuntimeService.reconcileRoutes(previousConnectionId);
            }
            connectionRuntimeService.reconcileRoutes(newConnectionId);
            log.info("路由保存后刷新运行时: routeId={}, connectionId={}", routeId, newConnectionId);
        });
        return true;
    }

    /**
     * 删除路由
     */
    @Transactional(rollbackFor = Exception.class)
    public boolean deleteById(Long id) {
        MessageRouteEntity entity = messageRouteRepository.findById(id).orElse(null);
        if (entity == null) {
            return false;
        }
        Long connectionId = entity.getConnectionId();
        routeFlowBindingRepository.deleteAllByRouteId(id);
        messageRouteRepository.deleteById(id);
        TransactionOptDelayerHolder.executeAfterTransactionCommit(() -> connectionRuntimeService.reconcileRoutes(connectionId));
        return true;
    }

    /**
     * 启用路由
     */
    @Transactional(rollbackFor = Exception.class)
    public boolean enable(Long id) {
        MessageRouteEntity entity = messageRouteRepository.findById(id).orElse(null);
        if (entity == null) {
            return false;
        }
        entity.setStatus(TriggerStatus.ENABLED);
        messageRouteRepository.save(entity);
        Long connectionId = entity.getConnectionId();
        TransactionOptDelayerHolder.executeAfterTransactionCommit(() -> connectionRuntimeService.reconcileRoutes(connectionId));
        return true;
    }

    /**
     * 禁用路由
     */
    @Transactional(rollbackFor = Exception.class)
    public boolean disable(Long id) {
        MessageRouteEntity entity = messageRouteRepository.findById(id).orElse(null);
        if (entity == null) {
            return false;
        }
        entity.setStatus(TriggerStatus.DISABLED);
        messageRouteRepository.save(entity);
        Long connectionId = entity.getConnectionId();
        TransactionOptDelayerHolder.executeAfterTransactionCommit(() -> connectionRuntimeService.reconcileRoutes(connectionId));
        return true;
    }

    /**
     * 路由绑定的规则流
     */
    public List<RuleFlowVO> findBoundFlows(Long routeId) {
        List<RouteFlowBindingEntity> bindings = routeFlowBindingRepository.findAllByRouteId(routeId);
        List<String> flowKeys = bindings.stream().map(RouteFlowBindingEntity::getRuleFlowKey).collect(Collectors.toList());
        if (flowKeys.isEmpty()) {
            return new ArrayList<>();
        }
        return ruleFlowRepository.findAllByKeyIn(flowKeys).stream()
                .map(RuleFlowVO::createPageView)
                .collect(Collectors.toList());
    }

    /**
     * 规则流绑定的路由列表
     */
    public List<MessageRouteVO> findByFlowKey(String ruleFlowKey) {
        List<Long> routeIds = routeFlowBindingRepository.findAllByRuleFlowKey(ruleFlowKey).stream()
                .map(RouteFlowBindingEntity::getRouteId)
                .distinct()
                .collect(Collectors.toList());
        if (routeIds.isEmpty()) {
            return new ArrayList<>();
        }
        return toVOs(messageRouteRepository.findAllById(routeIds));
    }

    /**
     * 移除规则流的所有路由绑定，目标为空的路由置为禁用
     *
     * @param ruleFlowKey 规则流标识
     * @return 受影响的连接ID
     */
    @Transactional(rollbackFor = Exception.class)
    public Set<Long> removeFlowBindings(String ruleFlowKey) {
        List<RouteFlowBindingEntity> bindings = routeFlowBindingRepository.findAllByRuleFlowKey(ruleFlowKey);
        if (bindings.isEmpty()) {
            return Set.of();
        }
        Set<Long> routeIds = bindings.stream().map(RouteFlowBindingEntity::getRouteId).collect(Collectors.toSet());
        routeFlowBindingRepository.deleteAllByRuleFlowKey(ruleFlowKey);

        Set<Long> connectionIds = new LinkedHashSet<>();
        for (Long routeId : routeIds) {
            MessageRouteEntity route = messageRouteRepository.findById(routeId).orElse(null);
            if (route == null) {
                continue;
            }
            connectionIds.add(route.getConnectionId());
            // 只有目标是规则流的路由才依赖绑定表；AGENT 路由没有绑定，不能被这里误禁
            if (route.getTargetKind() == RouteTargetKind.FLOW
                    && routeFlowBindingRepository.countByRouteId(routeId) == 0
                    && route.getStatus() == TriggerStatus.ENABLED) {
                route.setStatus(TriggerStatus.DISABLED);
                messageRouteRepository.save(route);
                log.info("路由目标已清空，自动禁用: routeId={}, name={}", routeId, route.getName());
            }
        }
        log.info("已移除规则流的路由绑定: ruleFlowKey={}, 影响路由数={}, 影响连接数={}",
                ruleFlowKey, routeIds.size(), connectionIds.size());
        return connectionIds;
    }

    private List<String> normalizeSelectiveTools(List<String> toolNames) {
        if (toolNames == null || toolNames.isEmpty()) {
            return new ArrayList<>();
        }
        return toolNames.stream()
                .filter(StringUtils::hasText)
                .map(String::trim)
                .distinct()
                .collect(Collectors.toCollection(ArrayList::new));
    }

    private void syncBindings(Long routeId, List<String> flowKeys) {
        routeFlowBindingRepository.deleteAllByRouteId(routeId);
        // Hibernate 先执行 INSERT 再执行 DELETE，必须先把删除刷出，否则重存相同绑定会命中唯一键
        routeFlowBindingRepository.flush();
        if (flowKeys == null) {
            return;
        }
        for (String flowKey : new LinkedHashSet<>(flowKeys)) {
            RouteFlowBindingEntity binding = new RouteFlowBindingEntity();
            binding.setRouteId(routeId);
            binding.setRuleFlowKey(flowKey);
            routeFlowBindingRepository.save(binding);
        }
    }

    private List<MessageRouteVO> toVOs(List<MessageRouteEntity> entities) {        if (entities.isEmpty()) {
            return new ArrayList<>();
        }
        List<Long> routeIds = entities.stream().map(MessageRouteEntity::getId).collect(Collectors.toList());
        List<Long> connectionIds = entities.stream().map(MessageRouteEntity::getConnectionId).distinct().collect(Collectors.toList());

        Map<Long, ConnectionEntity> connectionMap = connectionRepository.findAllById(connectionIds).stream()
                .collect(Collectors.toMap(ConnectionEntity::getId, c -> c));

        Map<Long, List<String>> routeFlowKeys = new LinkedHashMap<>();
        for (RouteFlowBindingEntity binding : routeFlowBindingRepository.findAllByRouteIdIn(routeIds)) {
            routeFlowKeys.computeIfAbsent(binding.getRouteId(), k -> new ArrayList<>()).add(binding.getRuleFlowKey());
        }

        Set<String> allFlowKeys = routeFlowKeys.values().stream()
                .flatMap(List::stream)
                .collect(Collectors.toSet());
        Map<String, String> flowNameMap = allFlowKeys.isEmpty()
                ? Map.of()
                : ruleFlowRepository.findAllByKeyIn(new ArrayList<>(allFlowKeys)).stream()
                .collect(Collectors.toMap(RuleFlowEntity::getKey, RuleFlowEntity::getName));

        List<MessageRouteVO> result = new ArrayList<>(entities.size());
        for (MessageRouteEntity entity : entities) {
            MessageRouteVO vo = MessageRouteVO.create(entity);
            ConnectionEntity connection = connectionMap.get(entity.getConnectionId());
            if (connection != null) {
                vo.setConnectionName(connection.getName());
                vo.setConnectionType(connection.getType());
            }
            List<String> flowKeys = routeFlowKeys.getOrDefault(entity.getId(), new ArrayList<>());
            vo.setBoundFlowKeys(flowKeys);
            vo.setBoundFlowNames(flowKeys.stream()
                    .map(key -> flowNameMap.getOrDefault(key, key))
                    .collect(Collectors.toList()));
            result.add(vo);
        }
        return result;
    }
}
