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

import cn.xjbpm.rule.repository.entity.AgentXEventEntity;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

/**
 * @author 黄川 huchuc@vip.qq.com
 */
public interface AgentXEventRepository extends JpaRepository<AgentXEventEntity, Long> {

    List<AgentXEventEntity> findBySessionIdAndSeqGreaterThanOrderBySeqAsc(String sessionId, Long after, Pageable pageable);

    Optional<AgentXEventEntity> findFirstBySessionIdOrderBySeqDesc(String sessionId);

    Optional<AgentXEventEntity> findFirstBySessionIdAndTurnIdAndTypeOrderBySeqDesc(
            String sessionId, String turnId, String type);

    List<AgentXEventEntity> findBySessionIdOrderBySeqDesc(String sessionId, Pageable pageable);

    @Query("select coalesce(max(e.seq), 0) from AgentXEventEntity e where e.sessionId = :sessionId")
    Long findMaxSeq(@Param("sessionId") String sessionId);

    /** 工具结果事件总数，用于指标分母。 */
    @Query("select count(e) from AgentXEventEntity e where e.type = 'tool_result_end' and e.createTime >= :since")
    long countToolResults(@Param("since") LocalDateTime since);

    /** 按工具结果状态计数；pattern 形如 %"state":"ERROR"%。 */
    @Query("select count(e) from AgentXEventEntity e where e.type = 'tool_result_end' and e.createTime >= :since "
            + "and e.payload like :pattern")
    long countToolResultsWithState(@Param("since") LocalDateTime since, @Param("pattern") String pattern);

    void deleteBySessionId(String sessionId);
}
