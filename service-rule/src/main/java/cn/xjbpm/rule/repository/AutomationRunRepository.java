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

import cn.xjbpm.rule.repository.entity.AutomationRunEntity;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

/**
 * 自动化执行记录数据访问层
 *
 * @author 黄川 huchuc@vip.qq.com
 */
@Repository
public interface AutomationRunRepository extends JpaRepository<AutomationRunEntity, Long> {

    List<AutomationRunEntity> findByAutomationIdOrderByStartedAtDesc(Long automationId);

    Page<AutomationRunEntity> findByAutomationId(Long automationId, Pageable pageable);

    Optional<AutomationRunEntity> findFirstByAutomationIdAndStatusOrderByStartedAtDesc(Long automationId, String status);

    long deleteByAutomationIdAndStatusAndStartedAtBefore(Long automationId, String status, LocalDateTime before);
}
