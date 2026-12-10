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

import cn.xjbpm.rule.repository.entity.AgentXSessionEntity;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;

/**
 * @author 黄川 huchuc@vip.qq.com
 */
public interface AgentXSessionRepository extends JpaRepository<AgentXSessionEntity, String> {

    Page<AgentXSessionEntity> findByOwnerIdAndDeletedFalseOrderByUpdateTimeDesc(String ownerId, Pageable pageable);

    Page<AgentXSessionEntity> findByDeletedFalseOrderByUpdateTimeDesc(Pageable pageable);

    /** 进程重启后没有真正的运行中回合，遗留 RUNNING 一律复位。 */
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("update AgentXSessionEntity s set s.status = 'IDLE' where s.status = 'RUNNING' and s.deleted = false")
    int markRunningAsIdle();
}
