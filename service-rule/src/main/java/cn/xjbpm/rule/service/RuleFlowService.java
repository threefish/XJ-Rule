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
 * 规则流服务
 */
package cn.xjbpm.rule.service;

import cn.xjbpm.rule.custom.RuleFlowModelCacheManager;
import cn.xjbpm.rule.engine.definition.model.RuleFlowModel;
import cn.xjbpm.rule.engine.definition.model.nodes.StartNode;
import cn.xjbpm.rule.listener.event.RemoveRuleFlowCacheEvent;
import cn.xjbpm.rule.node.StartNodeProperties;
import cn.xjbpm.rule.node.enums.TriggerMode;
import cn.xjbpm.rule.repository.ExcuteLogRepository;
import cn.xjbpm.rule.repository.RuleFlowRepository;
import cn.xjbpm.rule.repository.TriggerFlowBindingRepository;
import cn.xjbpm.rule.repository.entity.RuleFlowEntity;
import cn.xjbpm.rule.repository.enums.RuleFlowStatus;
import cn.xjbpm.rule.utils.FieldUtil;
import cn.xjbpm.rule.utils.SpringContextUtil;
import cn.xjbpm.rule.utils.TransactionOptDelayerHolder;
import cn.xjbpm.rule.vo.RuleFlowVO;
import jakarta.persistence.criteria.Predicate;
import jakarta.validation.constraints.NotNull;
import lombok.AllArgsConstructor;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.Assert;
import org.springframework.util.StringUtils;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * RuleFlowService服务
 *
 * @author 黄川 huchuc@vip.qq.com
 */
@Service
@AllArgsConstructor
@SuppressWarnings("all")
public class RuleFlowService {

    private final RuleFlowRepository ruleFlowRepository;
    private final ApplicationEventPublisher applicationEventPublisher;
    private final TriggerFlowBindingRepository triggerFlowBindingRepository;
    private final SchedulerService schedulerService;
    private final MessageRouteService messageRouteService;
    private final ConnectionRuntimeService connectionRuntimeService;
    private final ExcuteLogRepository excuteLogRepository;


    public RuleFlowVO findByKey(String key) {
        RuleFlowEntity entity = ruleFlowRepository.findByKey(key).orElse(null);
        return RuleFlowVO.create(entity);
    }

    /**
     * 根据Key获取已部署状态的规则流
     */
    public RuleFlowVO findByKeyAndDeployed(String key) {
        RuleFlowEntity entity = ruleFlowRepository.findByKeyAndStatus(key, RuleFlowStatus.DEPLOYED).orElse(null);
        return RuleFlowVO.create(entity);
    }

    /**
     * 分页查询所有规则流实体
     */
    public Page<RuleFlowEntity> findPage(String key, String name, RuleFlowStatus status, Pageable pageable) {
        return ruleFlowRepository.findAll(buildSpecification(key, name, status), pageable);
    }

    /**
     * 按筛选条件取全量列表，供 MCP 授权过滤后再分页
     */
    public List<RuleFlowEntity> findAll(String key, String name, RuleFlowStatus status) {
        return ruleFlowRepository.findAll(buildSpecification(key, name, status));
    }

    private Specification<RuleFlowEntity> buildSpecification(String key, String name, RuleFlowStatus status) {
        return (root, query, criteriaBuilder) -> {
            List<Predicate> predicates = new ArrayList<>();
            if (StringUtils.hasText(key)) {
                predicates.add(criteriaBuilder.equal(FieldUtil.field(root, RuleFlowEntity::getKey), key));
            }
            if (StringUtils.hasText(name)) {
                predicates.add(criteriaBuilder.like(FieldUtil.field(root, RuleFlowEntity::getName), "%" + name + "%"));
            }
            if (status != null) {
                predicates.add(criteriaBuilder.equal(FieldUtil.field(root, RuleFlowEntity::getStatus), status));
            }
            return criteriaBuilder.and(predicates.toArray(new Predicate[0]));
        };
    }


    @Transactional(rollbackFor = Exception.class)
    public boolean update(RuleFlowVO request) {
        RuleFlowEntity entity = ruleFlowRepository.findByKey(request.getKey()).orElse(null);
        entity.setName(request.getName());
        entity.setDescription(request.getDescription());
        entity.setDraftContent(request.getDraftContent());
        ruleFlowRepository.save(entity);
        return true;
    }

    @Transactional(rollbackFor = Exception.class)
    public boolean add(RuleFlowVO request) {
        RuleFlowEntity old = ruleFlowRepository.findByKey(request.getKey()).orElse(null);
        Assert.isNull(old, String.format("规则流编码[%s]已存在！", request.getKey()));
        RuleFlowEntity entity = new RuleFlowEntity();
        entity.setKey(request.getKey());
        entity.setName(request.getName());
        entity.setDescription(request.getDescription());
        entity.setDraftContent(request.getDraftContent());
        entity.setStatus(RuleFlowStatus.UNDEPLOYED);
        ruleFlowRepository.save(entity);
        return true;
    }

    @Transactional(rollbackFor = Exception.class)
    public boolean disableById(Long id) {
        RuleFlowEntity baseEntity = ruleFlowRepository.findById(id).orElse(null);
        if (Objects.nonNull(baseEntity)) {
            baseEntity.setStatus(RuleFlowStatus.DISABLED);
            ruleFlowRepository.save(baseEntity);
            // 删除该流程的所有触发器绑定关系
            triggerFlowBindingRepository.deleteAllByRuleFlowKey(baseEntity.getKey());
            // 删除消息路由绑定，目标清空的路由自动禁用
            Set<Long> affectedConnectionIds = messageRouteService.removeFlowBindings(baseEntity.getKey());
            TransactionOptDelayerHolder.executeAfterTransactionCommit(() -> {
                applicationEventPublisher.publishEvent(RemoveRuleFlowCacheEvent.create(baseEntity.getKey()));
                // 清除该流程的所有运行时资源
                schedulerService.clearScheduledTasksByFlow(baseEntity.getKey());
                affectedConnectionIds.forEach(connectionRuntimeService::reconcileRoutes);
            });
            return true;
        }
        return false;
    }

    @Transactional(rollbackFor = Exception.class)
    public Boolean deleteById(@NotNull Long id) {
        RuleFlowEntity baseEntity = ruleFlowRepository.findById(id).orElse(null);
        if (Objects.nonNull(baseEntity)) {
            if (disableById(id)) {
                ruleFlowRepository.deleteById(baseEntity.getId());
                excuteLogRepository.deleteByRuleFlowKey(baseEntity.getKey());
                return true;
            }
        }
        return false;
    }


    @Transactional(rollbackFor = Exception.class)
    public boolean deployById(Long id, boolean updateContent) {
        RuleFlowEntity baseEntity = ruleFlowRepository.findById(id).orElse(null);
        if (Objects.nonNull(baseEntity)) {
            String contentToDeploy = updateContent ? baseEntity.getDraftContent() : baseEntity.getContent();
            Assert.hasText(contentToDeploy, "规则流内容为空，请先编辑规则流后再部署");
            if (updateContent) {
                baseEntity.setContent(baseEntity.getDraftContent());
            }
            baseEntity.setStatus(RuleFlowStatus.DEPLOYED);
            // 触发器配置已从开始节点分离，部署时不再处理触发器逻辑
            // 触发器由独立的触发器管理页面配置，通过绑定表关联
            ruleFlowRepository.save(baseEntity);
            TransactionOptDelayerHolder.executeAfterTransactionCommit(() -> applicationEventPublisher.publishEvent(RemoveRuleFlowCacheEvent.create(baseEntity.getKey())));
        }
        return true;
    }

}
