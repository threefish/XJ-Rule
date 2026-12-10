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

import cn.xjbpm.rule.repository.entity.KnowledgeChunkEntity;
import jakarta.persistence.QueryHint;
import org.hibernate.jpa.HibernateHints;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.jpa.repository.QueryHints;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.util.Collection;
import java.util.List;
import java.util.stream.Stream;

/**
 * KnowledgeChunkRepository数据访问层
 *
 * @author 黄川 huchuc@vip.qq.com
 */
@Repository
public interface KnowledgeChunkRepository extends JpaRepository<KnowledgeChunkEntity, Long> {

    List<KnowledgeChunkEntity> findByKnowledgeBaseId(Long knowledgeBaseId);

    List<KnowledgeChunkEntity> findByDocumentId(Long documentId);

    long countByKnowledgeBaseId(Long knowledgeBaseId);

    long countByDocumentId(Long documentId);

    void deleteByDocumentId(Long documentId);

    void deleteByKnowledgeBaseId(Long knowledgeBaseId);

    /**
     * 流式读取检索所需的向量列，避免一次性把全部分块实体（含正文）装进堆
     */
    @QueryHints(@QueryHint(name = HibernateHints.HINT_FETCH_SIZE, value = "500"))
    @Query("select c.id as id, c.knowledgeBaseId as knowledgeBaseId, c.documentId as documentId, "
            + "c.embedding as embedding from KnowledgeChunkEntity c where c.knowledgeBaseId = :knowledgeBaseId")
    Stream<ChunkVectorProjection> streamVectorsByKnowledgeBaseId(@Param("knowledgeBaseId") Long knowledgeBaseId);

    /**
     * 仅回填命中的分块正文
     */
    @Query("select c.id as id, c.content as content from KnowledgeChunkEntity c where c.id in :ids")
    List<ChunkContentProjection> findContentsByIdIn(@Param("ids") Collection<Long> ids);

    interface ChunkVectorProjection {
        Long getId();

        Long getKnowledgeBaseId();

        Long getDocumentId();

        byte[] getEmbedding();
    }

    interface ChunkContentProjection {
        Long getId();

        String getContent();
    }
}
