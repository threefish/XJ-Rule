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

package cn.xjbpm.rule.repository.entity;

import jakarta.persistence.*;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.LocalDateTime;

/**
 * 知识库文档分块实体（含向量）
 */
@Entity
@Table(name = "rule_flow_knowledge_chunk", indexes = {
        @Index(name = "idx_chunk_kb_id", columnList = "knowledge_base_id"),
        @Index(name = "idx_chunk_doc_id", columnList = "document_id")
})
@Data
@NoArgsConstructor
public class KnowledgeChunkEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "id")
    private Long id;

    @Column(name = "knowledge_base_id", nullable = false)
    private Long knowledgeBaseId;

    @Column(name = "document_id", nullable = false)
    private Long documentId;

    /**
     * 分块文本内容
     */
    @Column(name = "content", nullable = false, columnDefinition = "TEXT")
    private String content;

    /**
     * 向量数据（float[] 序列化为 byte[]）
     */
    @Lob
    @Column(name = "embedding", nullable = false, columnDefinition = "MEDIUMBLOB")
    private byte[] embedding;

    /**
     * 向量维度
     */
    @Column(name = "embedding_dim")
    private Integer embeddingDim;

    /**
     * 分块在文档中的索引
     */
    @Column(name = "chunk_index")
    private Integer chunkIndex;

    /**
     * 估算的 token 数
     */
    @Column(name = "token_count")
    private Integer tokenCount;

    @Column(name = "create_time", nullable = false, updatable = false)
    private LocalDateTime createTime = LocalDateTime.now();
}
