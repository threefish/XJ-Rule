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

import com.fasterxml.jackson.annotation.JsonIgnore;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.Lob;
import jakarta.persistence.Table;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.LocalDateTime;

/**
 * 智能助手 长期记忆。
 * <p>
 * 作用域只有两种：个人（owner_id=用户名）与全局（owner_id 为空）。全局记忆跨用户共享，
 * 写入与删除只允许管理员；查询不区隔用户。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
@Entity
@Table(name = "agentx_memory", indexes = {
        @Index(name = "idx_agentx_memory_scope_owner", columnList = "scope,owner_id,update_time"),
        @Index(name = "idx_agentx_memory_scope_category", columnList = "scope,category")
})
@Data
@NoArgsConstructor
public class AgentXMemoryEntity {

    public static final String SCOPE_GLOBAL = "GLOBAL";
    public static final String SCOPE_PERSONAL = "PERSONAL";

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "id")
    private Long id;

    @Column(name = "scope", nullable = false, length = 16)
    private String scope;

    /** 个人记忆的归属用户；全局记忆为空 */
    @Column(name = "owner_id", length = 64)
    private String ownerId;

    @Column(name = "category", nullable = false, length = 32)
    private String category = "general";

    @Column(name = "memory_key", nullable = false, length = 100)
    private String key;

    @Column(name = "content", nullable = false, length = 1000)
    private String content;

    /**
     * key + content 的向量（float[] 小端序列化）。
     * 模型未就绪时为空，检索与注入在该情况下退回关键词路径。
     * 必须 @JsonIgnore：管理接口直接返回实体时 byte[] 会被整块 Base64 序列化。
     */
    @JsonIgnore
    @Lob
    @Column(name = "embedding", columnDefinition = "MEDIUMBLOB")
    private byte[] embedding;

    @Column(name = "embedding_dim")
    private Integer embeddingDim;

    @Column(name = "importance", nullable = false, length = 10)
    private String importance = "medium";

    @Column(name = "access_count")
    private Integer accessCount = 0;

    @Column(name = "last_accessed_at")
    private LocalDateTime lastAccessedAt;

    @Column(name = "create_time", nullable = false)
    private LocalDateTime createTime;

    @Column(name = "update_time", nullable = false)
    private LocalDateTime updateTime;
}
