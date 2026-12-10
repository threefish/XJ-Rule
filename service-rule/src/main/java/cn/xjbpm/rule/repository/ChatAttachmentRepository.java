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

import cn.xjbpm.rule.repository.entity.ChatAttachmentEntity;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;

/**
 * 聊天附件数据访问层
 *
 * @author 黄川 huchuc@vip.qq.com
 */
@Repository
public interface ChatAttachmentRepository extends JpaRepository<ChatAttachmentEntity, Long> {

    List<ChatAttachmentEntity> findBySessionIdOrderByCreateTimeDesc(String sessionId);

    /**
     * 按会话 + 归属查询，避免他人预上传的文件混入
     */
    List<ChatAttachmentEntity> findBySessionIdAndOwnerIdOrderByCreateTimeDesc(String sessionId, String ownerId);

    Optional<ChatAttachmentEntity> findByAccessCode(String accessCode);

    boolean existsBySessionIdAndOriginalName(String sessionId, String originalName);

    boolean existsByAccessCode(String accessCode);

    long countByIdIn(List<Long> ids);

    long countBySessionId(String sessionId);

    /**
     * 会话附件总大小；无附件时返回 0
     */
    @Query("select coalesce(sum(a.fileSize), 0) from ChatAttachmentEntity a where a.sessionId = :sessionId")
    long sumFileSizeBySessionId(@Param("sessionId") String sessionId);
}
