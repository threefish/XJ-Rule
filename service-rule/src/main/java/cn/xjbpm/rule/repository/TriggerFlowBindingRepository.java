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
 * 触发器与规则流绑定关系仓库接口
 */
package cn.xjbpm.rule.repository;

import cn.xjbpm.rule.repository.entity.TriggerFlowBindingEntity;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.stereotype.Repository;

import java.util.List;

/**
 * TriggerFlowBindingRepository数据访问层
 *
 * @author 黄川 huchuc@vip.qq.com
 */
@Repository
public interface TriggerFlowBindingRepository
        extends JpaRepository<TriggerFlowBindingEntity, Long>,
                JpaSpecificationExecutor<TriggerFlowBindingEntity> {

    /**
     * 查询指定触发器的所有绑定关系
     */
    List<TriggerFlowBindingEntity> findAllByTriggerId(Long triggerId);

    /**
     * 查询指定规则流的所有绑定关系
     */
    List<TriggerFlowBindingEntity> findAllByRuleFlowKey(String ruleFlowKey);

    /**
     * 删除指定触发器的所有绑定关系
     */
    void deleteAllByTriggerId(Long triggerId);

    /**
     * 删除指定规则流的所有绑定关系
     */
    void deleteAllByRuleFlowKey(String ruleFlowKey);

    /**
     * 检查指定触发器是否绑定了指定规则流
     */
    boolean existsByTriggerIdAndRuleFlowKey(Long triggerId, String ruleFlowKey);

}
