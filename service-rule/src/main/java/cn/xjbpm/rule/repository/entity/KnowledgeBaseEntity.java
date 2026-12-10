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

import cn.xjbpm.rule.constant.TimeFormats;

import com.fasterxml.jackson.annotation.JsonFormat;
import jakarta.persistence.*;
import lombok.Data;
import lombok.NoArgsConstructor;
import org.springframework.data.annotation.CreatedDate;
import org.springframework.data.annotation.LastModifiedDate;
import org.springframework.data.jpa.domain.support.AuditingEntityListener;

import java.time.LocalDateTime;

/**
 * 知识库实体
 */
@Entity
@Table(name = "rule_flow_knowledge_base")
@Data
@NoArgsConstructor
@EntityListeners(AuditingEntityListener.class)
public class KnowledgeBaseEntity {

    /** 启用：可被 AI 检索 */
    public static final String STATUS_ACTIVE = "ACTIVE";

    /** 禁用：不暴露给 AI 检索与清单 */
    public static final String STATUS_DISABLED = "DISABLED";

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "id")
    private Long id;

    @Column(name = "name", nullable = false, length = 100)
    private String name;

    @Column(name = "description", length = 500)
    private String description;

    /**
     * 分块大小（字符数）
     */
    @Column(name = "chunk_size", nullable = false)
    private Integer chunkSize = 500;

    /**
     * 分块重叠大小（字符数）
     */
    @Column(name = "chunk_overlap", nullable = false)
    private Integer chunkOverlap = 50;

    /**
     * 文档数量
     */
    @Column(name = "document_count")
    private Integer documentCount = 0;

    /**
     * 总分块数
     */
    @Column(name = "chunk_count")
    private Integer chunkCount = 0;

    @Column(name = "status", length = 20)
    private String status = STATUS_ACTIVE;

    @Column(name = "create_time", nullable = false, updatable = false)
    @CreatedDate
    @JsonFormat(pattern = TimeFormats.DATE_TIME_PATTERN, timezone = TimeFormats.ZONE_GMT8)
    private LocalDateTime createTime;

    @Column(name = "update_time", nullable = false)
    @LastModifiedDate
    @JsonFormat(pattern = TimeFormats.DATE_TIME_PATTERN, timezone = TimeFormats.ZONE_GMT8)
    private LocalDateTime updateTime;
}
