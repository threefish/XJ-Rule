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

/**
 * 触发器服务
 * 管理触发器的CRUD、绑定关系和运行时资源同步
 */
package cn.xjbpm.rule.service;

import cn.hutool.core.util.IdUtil;
import cn.xjbpm.rule.common.utils.JsonUtils;
import cn.xjbpm.rule.dto.ExcuteRuleFlow;
import cn.xjbpm.rule.engine.aviator.AviatorContext;
import cn.xjbpm.rule.engine.aviator.AviatorExecutor;
import cn.xjbpm.rule.engine.runtime.RuleFlowExcuteService;
import cn.xjbpm.rule.node.enums.TriggerMode;
import cn.xjbpm.rule.node.enums.TriggerStatus;
import cn.xjbpm.rule.repository.RuleFlowRepository;
import cn.xjbpm.rule.repository.TriggerFlowBindingRepository;
import cn.xjbpm.rule.repository.TriggerRepository;
import cn.xjbpm.rule.repository.entity.RuleFlowEntity;
import cn.xjbpm.rule.repository.entity.TriggerEntity;
import cn.xjbpm.rule.repository.entity.TriggerFlowBindingEntity;
import cn.xjbpm.rule.utils.TransactionOptDelayerHolder;
import cn.xjbpm.rule.vo.RuleFlowVO;
import cn.xjbpm.rule.vo.TriggerVO;
import jakarta.persistence.criteria.Predicate;
import lombok.AllArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.Assert;
import org.springframework.util.StringUtils;

import java.util.*;
import java.util.stream.Collectors;

/**
 * TriggerService服务
 *
 * @author 黄川 huchuc@vip.qq.com
 */
@Service
@Slf4j
@AllArgsConstructor
public class TriggerService {

    private final TriggerRepository triggerRepository;
    private final TriggerFlowBindingRepository bindingRepository;
    private final RuleFlowRepository ruleFlowRepository;
    private final SchedulerService schedulerService;
    private final RuleFlowExcuteService ruleFlowExcuteService;

    /**
     * 分页查询触发器（仅计划任务，已迁移的长连接触发器不再展示）
     */
    public Page<TriggerVO> findPage(String name, TriggerMode type, TriggerStatus status, Pageable pageable) {
        Specification<TriggerEntity> spec = (root, query, cb) -> {
            List<Predicate> predicates = new ArrayList<>();
            predicates.add(cb.equal(root.get("type"), TriggerMode.SCHEDULED));
            predicates.add(cb.isNull(root.get("migratedConnectionId")));
            if (StringUtils.hasText(name)) {
                predicates.add(cb.like(root.get("name"), "%" + name + "%"));
            }
            if (status != null) {
                predicates.add(cb.equal(root.get("status"), status));
            }
            return cb.and(predicates.toArray(new Predicate[0]));
        };
        Page<TriggerEntity> page = triggerRepository.findAll(spec, pageable);
        return page.map(this::toVOWithBindings);
    }

    /**
     * 根据ID获取触发器详情（含绑定信息）
     */
    public TriggerVO findById(Long id) {
        TriggerEntity entity = triggerRepository.findById(id).orElse(null);
        if (entity == null) {
            return null;
        }
        return toVOWithBindings(entity);
    }

    /**
     * 保存触发器（新增或更新）
     * 同步绑定关系和运行时资源
     */
    @Transactional(rollbackFor = Exception.class)
    public boolean save(TriggerVO vo) {
        Assert.isTrue(vo.getType() == TriggerMode.SCHEDULED, "计划任务以外的触发器请使用连接与消息路由配置");
        TriggerEntity entity;
        List<String> oldFlowKeys = new ArrayList<>();
        boolean isNew = vo.getId() == null;

        if (isNew) {
            entity = new TriggerEntity();
            entity.setName(vo.getName());
            entity.setType(vo.getType());
            entity.setContent(vo.getContent());
            entity.setFilterType(vo.getFilterType());
            entity.setFilterRule(vo.getFilterRule());
            entity.setStatus(vo.getStatus() != null ? vo.getStatus() : TriggerStatus.ENABLED);
        } else {
            entity = triggerRepository.findById(vo.getId()).orElse(null);
            Assert.notNull(entity, "触发器不存在");
            // 获取旧的绑定关系
            oldFlowKeys = bindingRepository.findAllByTriggerId(entity.getId())
                    .stream().map(TriggerFlowBindingEntity::getRuleFlowKey).collect(Collectors.toList());
            // 更新字段
            entity.setName(vo.getName());
            entity.setType(vo.getType());
            entity.setContent(vo.getContent());
            entity.setFilterType(vo.getFilterType());
            entity.setFilterRule(vo.getFilterRule());
            if (vo.getStatus() != null) {
                entity.setStatus(vo.getStatus());
            }
        }

        triggerRepository.save(entity);

        // 同步绑定关系
        List<String> newFlowKeys = vo.getBoundFlowKeys() != null ? vo.getBoundFlowKeys() : new ArrayList<>();
        syncBindings(entity.getId(), newFlowKeys);

        // 事务提交后同步运行时资源
        final Long triggerId = entity.getId();
        final TriggerStatus finalStatus = entity.getStatus();
        final List<String> finalOldFlowKeys = oldFlowKeys;
        final List<String> finalNewFlowKeys = newFlowKeys;

        TransactionOptDelayerHolder.executeAfterTransactionCommit(() -> {
            if (isNew) {
                // 新增：如果启用状态，启动所有绑定的资源
                if (finalStatus == TriggerStatus.ENABLED) {
                    startResources(entity, finalNewFlowKeys);
                }
            } else {
                // 更新：刷新资源
                refreshResources(entity, finalOldFlowKeys, finalNewFlowKeys);
            }
        });

        return true;
    }

    /**
     * 删除触发器
     */
    @Transactional(rollbackFor = Exception.class)
    public boolean deleteById(Long id) {
        TriggerEntity entity = triggerRepository.findById(id).orElse(null);
        if (entity == null) {
            return false;
        }
        // 获取绑定的流程
        List<String> flowKeys = bindingRepository.findAllByTriggerId(id)
                .stream().map(TriggerFlowBindingEntity::getRuleFlowKey).collect(Collectors.toList());
        // 删除绑定关系
        bindingRepository.deleteAllByTriggerId(id);
        // 删除触发器
        triggerRepository.deleteById(id);
        // 事务提交后清除运行时资源
        TransactionOptDelayerHolder.executeAfterTransactionCommit(() -> {
            clearResources(entity, flowKeys);
        });
        return true;
    }

    /**
     * 启用触发器
     */
    @Transactional(rollbackFor = Exception.class)
    public boolean enable(Long id) {
        TriggerEntity entity = triggerRepository.findById(id).orElse(null);
        if (entity == null) {
            return false;
        }
        entity.setStatus(TriggerStatus.ENABLED);
        triggerRepository.save(entity);
        List<String> flowKeys = bindingRepository.findAllByTriggerId(id)
                .stream().map(TriggerFlowBindingEntity::getRuleFlowKey).collect(Collectors.toList());
        TransactionOptDelayerHolder.executeAfterTransactionCommit(() -> {
            startResources(entity, flowKeys);
        });
        return true;
    }

    /**
     * 禁用触发器
     */
    @Transactional(rollbackFor = Exception.class)
    public boolean disable(Long id) {
        TriggerEntity entity = triggerRepository.findById(id).orElse(null);
        if (entity == null) {
            return false;
        }
        entity.setStatus(TriggerStatus.DISABLED);
        triggerRepository.save(entity);
        List<String> flowKeys = bindingRepository.findAllByTriggerId(id)
                .stream().map(TriggerFlowBindingEntity::getRuleFlowKey).collect(Collectors.toList());
        TransactionOptDelayerHolder.executeAfterTransactionCommit(() -> {
            clearResources(entity, flowKeys);
        });
        return true;
    }

    /**
     * 更新绑定关系
     */
    @Transactional(rollbackFor = Exception.class)
    public boolean updateBindings(Long triggerId, List<String> newFlowKeys) {
        TriggerEntity entity = triggerRepository.findById(triggerId).orElse(null);
        if (entity == null) {
            return false;
        }
        List<String> oldFlowKeys = bindingRepository.findAllByTriggerId(triggerId)
                .stream().map(TriggerFlowBindingEntity::getRuleFlowKey).collect(Collectors.toList());
        syncBindings(triggerId, newFlowKeys);
        TransactionOptDelayerHolder.executeAfterTransactionCommit(() -> {
            refreshResources(entity, oldFlowKeys, newFlowKeys);
        });
        return true;
    }

    /**
     * 获取触发器绑定的规则流列表
     */
    public List<RuleFlowVO> findBoundFlows(Long triggerId) {
        List<TriggerFlowBindingEntity> bindings = bindingRepository.findAllByTriggerId(triggerId);
        List<String> flowKeys = bindings.stream().map(TriggerFlowBindingEntity::getRuleFlowKey).collect(Collectors.toList());
        if (flowKeys.isEmpty()) {
            return new ArrayList<>();
        }
        return ruleFlowRepository.findAllByKeyIn(flowKeys).stream()
                .map(RuleFlowVO::createPageView)
                .collect(Collectors.toList());
    }

    /**
     * 根据规则流标识查询绑定的触发器列表
     */
    public List<TriggerVO> findTriggersByFlowKey(String ruleFlowKey) {
        List<TriggerFlowBindingEntity> bindings = bindingRepository.findAllByRuleFlowKey(ruleFlowKey);
        if (bindings.isEmpty()) {
            return new ArrayList<>();
        }
        List<Long> triggerIds = bindings.stream().map(TriggerFlowBindingEntity::getTriggerId).collect(Collectors.toList());
        return triggerRepository.findAllById(triggerIds).stream()
                .filter(entity -> entity.getMigratedConnectionId() == null)
                .map(this::toVOWithBindings)
                .collect(Collectors.toList());
    }

    /**
     * 立即执行触发器（仅支持 SCHEDULED 类型）
     * 遍历所有绑定的规则流，使用触发器配置的 requestParams 作为输入参数异步执行
     */
    public int executeNow(Long triggerId) {
        TriggerEntity entity = triggerRepository.findById(triggerId).orElse(null);
        if (entity == null) {
            throw new IllegalArgumentException("触发器不存在");
        }
        if (entity.getType() != TriggerMode.SCHEDULED) {
            throw new IllegalArgumentException("仅计划任务类型的触发器支持立即执行");
        }
        if (entity.getStatus() != TriggerStatus.ENABLED) {
            throw new IllegalArgumentException("触发器已禁用，无法执行");
        }

        List<String> flowKeys = bindingRepository.findAllByTriggerId(triggerId)
                .stream().map(TriggerFlowBindingEntity::getRuleFlowKey).collect(Collectors.toList());
        if (flowKeys.isEmpty()) {
            throw new IllegalArgumentException("触发器未绑定任何规则流");
        }

        Map<String, Object> configMap = JsonUtils.json2Obj(entity.getContent(), Map.class);
        String requestParams = configMap != null ? (String) configMap.get("requestParams") : null;
        String realRequestParams = StringUtils.hasText(requestParams)
                ? AviatorExecutor.evaluateString(AviatorContext.create(requestParams, null))
                : "{}";
        Map<String, Object> variables = JsonUtils.json2Obj(realRequestParams, Map.class);

        int count = 0;
        for (String flowKey : flowKeys) {
            ExcuteRuleFlow excuteRuleFlow = new ExcuteRuleFlow();
            excuteRuleFlow.setKey(flowKey);
            excuteRuleFlow.setRequestId(IdUtil.getSnowflakeNextIdStr());
            excuteRuleFlow.setVariables(variables);
            excuteRuleFlow.setAsyncExcute(true);
            ruleFlowExcuteService.startFlow(excuteRuleFlow);
            count++;
        }
        log.info("立即执行触发器: triggerId={}, name={}, 执行规则流数={}", triggerId, entity.getName(), count);
        return count;
    }

    /**
     * 启动时恢复计划任务（长连接由 ConnectionRuntimeService 恢复）
     */
    public void recoverAllResources() {
        log.info("开始恢复计划任务运行时资源...");
        List<TriggerEntity> enabledTriggers = triggerRepository.findAll().stream()
                .filter(t -> t.getType() == TriggerMode.SCHEDULED)
                .filter(t -> t.getMigratedConnectionId() == null)
                .filter(t -> t.getStatus() == TriggerStatus.ENABLED)
                .collect(Collectors.toList());
        for (TriggerEntity trigger : enabledTriggers) {
            List<String> flowKeys = bindingRepository.findAllByTriggerId(trigger.getId())
                    .stream().map(TriggerFlowBindingEntity::getRuleFlowKey).collect(Collectors.toList());
            if (!flowKeys.isEmpty()) {
                try {
                    startResources(trigger, flowKeys);
                    log.info("恢复计划任务资源成功: triggerId={}, name={}, 绑定流程数={}", trigger.getId(), trigger.getName(), flowKeys.size());
                } catch (Exception e) {
                    log.error("恢复计划任务资源失败: triggerId={}, error={}", trigger.getId(), e.getMessage(), e);
                }
            }
        }
        log.info("计划任务资源恢复完成，共处理 {} 个触发器", enabledTriggers.size());
    }

    // ==================== 私有方法 ====================

    private void syncBindings(Long triggerId, List<String> flowKeys) {
        // 删除旧的绑定
        bindingRepository.deleteAllByTriggerId(triggerId);
        // 创建新的绑定
        if (flowKeys != null) {
            for (String flowKey : flowKeys) {
                TriggerFlowBindingEntity binding = new TriggerFlowBindingEntity();
                binding.setTriggerId(triggerId);
                binding.setRuleFlowKey(flowKey);
                bindingRepository.save(binding);
            }
        }
    }

    private void startResources(TriggerEntity trigger, List<String> flowKeys) {
        if (flowKeys == null || flowKeys.isEmpty()) {
            return;
        }
        if (trigger.getType() == TriggerMode.SCHEDULED) {
            schedulerService.addScheduledTasks(trigger, flowKeys);
        }
    }

    private void clearResources(TriggerEntity trigger, List<String> flowKeys) {
        if (trigger.getType() == TriggerMode.SCHEDULED) {
            schedulerService.clearScheduledTasksByTrigger(trigger.getId());
        }
    }

    private void refreshResources(TriggerEntity trigger, List<String> oldFlowKeys, List<String> newFlowKeys) {
        if (trigger.getType() == TriggerMode.SCHEDULED) {
            schedulerService.refreshScheduledTasks(trigger, oldFlowKeys, newFlowKeys);
        }
    }

    private TriggerVO toVOWithBindings(TriggerEntity entity) {
        TriggerVO vo = TriggerVO.create(entity);
        List<TriggerFlowBindingEntity> bindings = bindingRepository.findAllByTriggerId(entity.getId());
        List<String> flowKeys = bindings.stream().map(TriggerFlowBindingEntity::getRuleFlowKey).collect(Collectors.toList());
        vo.setBoundFlowKeys(flowKeys);
        if (!flowKeys.isEmpty()) {
            List<String> flowNames = ruleFlowRepository.findAllByKeyIn(flowKeys).stream()
                    .map(RuleFlowEntity::getName)
                    .collect(Collectors.toList());
            vo.setBoundFlowNames(flowNames);
        } else {
            vo.setBoundFlowNames(new ArrayList<>());
        }
        return vo;
    }
}
