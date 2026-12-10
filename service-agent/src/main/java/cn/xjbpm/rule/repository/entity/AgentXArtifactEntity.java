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

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.Table;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.LocalDateTime;

/**
 * 智能助手 文件产出。
 * <p>
 * 行记录与磁盘文件一一对应；{@code storagePath} 相对产出根目录保存，附件目录整体迁移后仍然有效。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
@Entity
@Table(name = "agentx_artifact", indexes = {
        @Index(name = "idx_agentx_artifact_session", columnList = "session_id,id")
})
@Data
@NoArgsConstructor
public class AgentXArtifactEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "id")
    private Long id;

    @Column(name = "session_id", nullable = false, length = 36)
    private String sessionId;

    @Column(name = "turn_id", length = 36)
    private String turnId;

    @Column(name = "owner_id", nullable = false, length = 64)
    private String ownerId;

    @Column(name = "name", nullable = false, length = 255)
    private String name;

    @Column(name = "mime", length = 128)
    private String mime;

    @Column(name = "size", nullable = false)
    private Long size = 0L;

    /** 相对产出根目录的路径，读取时统一重新解析并校验未越界 */
    @Column(name = "storage_path", nullable = false, length = 500)
    private String storagePath;

    @Column(name = "create_time", nullable = false)
    private LocalDateTime createTime;
}
