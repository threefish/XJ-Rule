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

import cn.xjbpm.rule.repository.entity.KnowledgeDocumentEntity;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

/**
 * KnowledgeDocumentRepository数据访问层
 *
 * @author 黄川 huchuc@vip.qq.com
 */
@Repository
public interface KnowledgeDocumentRepository extends JpaRepository<KnowledgeDocumentEntity, Long> {

    List<KnowledgeDocumentEntity> findByKnowledgeBaseIdOrderByIdDesc(Long knowledgeBaseId);

    Page<KnowledgeDocumentEntity> findByKnowledgeBaseIdOrderByIdDesc(Long knowledgeBaseId, Pageable pageable);

    Optional<KnowledgeDocumentEntity> findFirstByKnowledgeBaseIdAndContentHashOrderByIdAsc(
            Long knowledgeBaseId, String contentHash);

    /**
     * 队列取下一条：按主键升序，保证上传顺序即处理顺序
     */
    Optional<KnowledgeDocumentEntity> findFirstByStatusOrderByIdAsc(String status);

    /**
     * 原子领取：只有仍为 PENDING 的文档能转为 PROCESSING。
     * 状态值取自 {@link KnowledgeDocumentEntity} 常量，JPQL 注解中无法引用，故写字面量。
     *
     * @return 更新行数；0 表示文档已删除或已被其他线程领取
     */
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("update KnowledgeDocumentEntity d set d.status = 'PROCESSING', d.updateTime = :now "
            + "where d.id = :id and d.status = 'PENDING'")
    int claimPending(@Param("id") Long id, @Param("now") LocalDateTime now);

    /**
     * 启动补偿：把上次进程遗留的 PROCESSING 全部退回 PENDING
     *
     * @return 退回的文档数
     */
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("update KnowledgeDocumentEntity d set d.status = 'PENDING', d.updateTime = :now "
            + "where d.status = 'PROCESSING'")
    int resetProcessingToPending(@Param("now") LocalDateTime now);

    long countByKnowledgeBaseId(Long knowledgeBaseId);

    void deleteByKnowledgeBaseId(Long knowledgeBaseId);
}
