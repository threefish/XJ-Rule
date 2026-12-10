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

import cn.xjbpm.rule.repository.entity.AutomationEntity;
import jakarta.persistence.LockModeType;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;

/**
 * 自动化任务数据访问层
 *
 * @author 黄川 huchuc@vip.qq.com
 */
@Repository
public interface AutomationRepository extends JpaRepository<AutomationEntity, Long> {

    List<AutomationEntity> findByEnabledTrue();

    Page<AutomationEntity> findByOwnerId(String ownerId, Pageable pageable);

    /**
     * 抢占执行权：行锁把同一自动化的并发触发串行化，跨实例同样有效
     */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select a from AutomationEntity a where a.id = :id")
    Optional<AutomationEntity> findByIdForUpdate(@Param("id") Long id);
}
