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

package cn.xjbpm.rule.service;

import cn.xjbpm.rule.error.NotFoundException;
import cn.xjbpm.rule.properties.RuleProperties;
import cn.xjbpm.rule.repository.ChatAttachmentRepository;
import cn.xjbpm.rule.repository.entity.ChatAttachmentEntity;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Optional;

/**
 * 附件归属校验与路径解析。
 * <p>
 * 附件 owner_id 是权威校验字段；会话 owner 用于二次一致性校验。
 * 工具执行线程由 UserContext 提供当前用户（SSE / 自动化 / 后台任务都会显式设置）。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
@Service
@RequiredArgsConstructor
public class AttachmentAccessService {

    private final ChatAttachmentRepository attachmentRepository;
    private final AgentSessionOwnerLookup agentSessionOwnerLookup;
    private final RuleProperties ruleProperties;

    /**
     * 会话归属：取 AgentX 会话 owner；找不到或已删除时返回空。
     */
    public Optional<String> sessionOwner(String sessionId) {
        return agentSessionOwnerLookup.ownerOf(sessionId);
    }

    /**
     * 解析附件的实际归属：owner_id 优先，缺失时回落到会话 owner；
     * 两者都存在且不一致时返回 null（视为异常数据，拒绝访问）。
     */
    public String effectiveOwner(ChatAttachmentEntity entity) {
        if (entity == null) {
            return null;
        }
        String owner = entity.getOwnerId();
        if (entity.getSessionId() != null && !entity.getSessionId().isBlank()) {
            String sessionOwner = sessionOwner(entity.getSessionId()).orElse(null);
            if (owner == null || owner.isBlank()) {
                owner = sessionOwner;
            } else if (sessionOwner != null && !owner.equals(sessionOwner)) {
                return null;
            }
        }
        return owner;
    }

    /**
     * 附件是否属于指定用户（自动化校验附件归属时使用，不依赖当前上下文）
     */
    public boolean isOwnedBy(ChatAttachmentEntity entity, String owner) {
        String effective = effectiveOwner(entity);
        return effective != null && effective.equals(owner);
    }

    /**
     * 当前用户是否可读取该附件
     */
    public boolean canRead(ChatAttachmentEntity entity) {
        return UserContext.canAccessOwner(effectiveOwner(entity));
    }

    /**
     * 按 ID 读取附件并校验归属；不存在或无权访问时抛出 404
     */
    public ChatAttachmentEntity requireReadable(Long fileId) {
        ChatAttachmentEntity entity = fileId == null ? null : attachmentRepository.findById(fileId).orElse(null);
        if (entity == null || !canRead(entity)) {
            throw NotFoundException.of("文件");
        }
        return entity;
    }

    /**
     * 生成文件时的归属：优先取会话 owner（AgentX），会话不存在时回落当前上下文用户
     */
    public String ownerForSession(String sessionId) {
        return sessionOwner(sessionId).orElseGet(UserContext::stamp);
    }

    /**
     * 写入会话附件前使用：会话必须存在且当前用户可访问（管理员放行），
     * 返回会话 owner 作为附件归属，避免把附件写到“当前用户 + 他人会话”的组合上。
     */
    public String requireOwnerForSession(String sessionId) {
        return sessionOwner(sessionId)
                .filter(UserContext::canAccessOwner)
                .orElseThrow(() -> NotFoundException.of("会话"));
    }

    /**
     * 归一化后必须仍位于附件根目录内，防止 storagePath 异常导致目录穿越
     */
    public Path resolvePath(String storagePath) {
        Path base = Paths.get(ruleProperties.getAttachmentPath()).toAbsolutePath().normalize();
        Path full = base.resolve(storagePath == null ? "" : storagePath).normalize();
        if (!full.startsWith(base)) {
            throw new IllegalArgumentException("非法的文件路径");
        }
        return full;
    }
}
