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

package cn.xjbpm.rule.repository;

import cn.xjbpm.rule.node.enums.TriggerMode;
import cn.xjbpm.rule.repository.entity.RuleFlowEntity;
import cn.xjbpm.rule.repository.enums.RuleFlowStatus;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.data.jpa.repository.Query;
import org.springframework.stereotype.Repository;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

/**
 * @author 黄川 huchuc@vip.qq.com
 * 规则流仓储接口
 */
@Repository
public interface RuleFlowRepository extends JpaRepository<RuleFlowEntity, Long>, JpaSpecificationExecutor<RuleFlowEntity> {

    /**
     * 根据规则流的唯一标识 key 获取实体
     *
     * @param key
     * @return
     */
    Optional<RuleFlowEntity> findByKey(String key);

    /**
     * 根据规则流的唯一标识 key 和状态 status 获取实体
     *
     * @param key
     * @param status
     * @return
     */
    Optional<RuleFlowEntity> findByKeyAndStatus(String key, RuleFlowStatus status);

    /**
     * 按状态分组统计规则数量
     */
    @Query("SELECT e.status, COUNT(e) FROM RuleFlowEntity e GROUP BY e.status")
    List<Object[]> countByStatus();

    @Query("SELECT MAX(e.updateTime) FROM RuleFlowEntity e")
    Optional<LocalDateTime> findLatestUpdateTime();

    @Query("SELECT e.triggerMode, COUNT(e) FROM RuleFlowEntity e GROUP BY e.triggerMode")
    List<Object[]> countByTriggerMode();

    /**
     * 根据规则流标识列表批量查询
     */
    List<RuleFlowEntity> findAllByKeyIn(List<String> keys);

}