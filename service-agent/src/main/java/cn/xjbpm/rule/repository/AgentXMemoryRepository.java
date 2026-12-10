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

import cn.xjbpm.rule.repository.entity.AgentXMemoryEntity;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.Optional;

/**
 * 智能助手 记忆数据访问层。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
public interface AgentXMemoryRepository extends JpaRepository<AgentXMemoryEntity, Long> {

    List<AgentXMemoryEntity> findByScopeAndOwnerIdOrderByUpdateTimeDesc(String scope, String ownerId);

    List<AgentXMemoryEntity> findByScopeOrderByUpdateTimeDesc(String scope);

    Optional<AgentXMemoryEntity> findByScopeAndOwnerIdAndKey(String scope, String ownerId, String key);

    Optional<AgentXMemoryEntity> findFirstByScopeAndKeyOrderByUpdateTimeDesc(String scope, String key);

    long countByScopeAndOwnerId(String scope, String ownerId);

    Optional<AgentXMemoryEntity> findFirstByScopeAndOwnerIdAndImportanceNotOrderByAccessCountAscUpdateTimeAsc(
            String scope, String ownerId, String importance);

    List<AgentXMemoryEntity> findByScopeAndOwnerId(String scope, String ownerId);

    List<AgentXMemoryEntity> findByScope(String scope);

    @Query("SELECT m FROM AgentXMemoryEntity m WHERE m.scope = :scope AND m.ownerId = :ownerId " +
            "AND (m.key LIKE %:keyword% OR m.content LIKE %:keyword%) " +
            "ORDER BY CASE WHEN m.key = :keyword THEN 0 WHEN m.key LIKE %:keyword% THEN 1 ELSE 2 END, " +
            "m.accessCount DESC, m.updateTime DESC")
    List<AgentXMemoryEntity> searchByOwner(@Param("scope") String scope, @Param("ownerId") String ownerId,
                                           @Param("keyword") String keyword);

    @Query("SELECT m FROM AgentXMemoryEntity m WHERE m.scope = :scope " +
            "AND (m.key LIKE %:keyword% OR m.content LIKE %:keyword%) " +
            "ORDER BY CASE WHEN m.key = :keyword THEN 0 WHEN m.key LIKE %:keyword% THEN 1 ELSE 2 END, " +
            "m.accessCount DESC, m.updateTime DESC")
    List<AgentXMemoryEntity> searchByScope(@Param("scope") String scope, @Param("keyword") String keyword);

    @Modifying
    @Query("UPDATE AgentXMemoryEntity m SET m.accessCount = m.accessCount + 1, " +
            "m.lastAccessedAt = CURRENT_TIMESTAMP WHERE m.id IN :ids")
    void batchIncrementAccessCount(@Param("ids") List<Long> ids);
}
