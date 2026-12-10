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

import cn.xjbpm.rule.properties.RuleServiceProperties;
import cn.xjbpm.rule.repository.ChatAttachmentRepository;
import cn.xjbpm.rule.repository.entity.ChatAttachmentEntity;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;

/**
 * 附件外链访问码：128-bit 随机码、可选过期时间与主动吊销
 * <p>
 * 过期时间由 {@code service.attachment-access-code-ttl-hours} 控制，0 表示不过期（兼容既有链接）。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
@Service
@RequiredArgsConstructor
public class AttachmentAccessCodeService {

    private final ChatAttachmentRepository attachmentRepository;
    private final RuleServiceProperties ruleServiceProperties;

    /**
     * 为附件分配新的访问码，返回明文码（仅用于本次下发给用户）
     */
    public String assign(ChatAttachmentEntity entity) {
        String code = uniqueCode();
        entity.setAccessCode(code);
        int ttlHours = ruleServiceProperties.getAttachmentAccessCodeTtlHours();
        entity.setAccessCodeExpiresAt(ttlHours > 0 ? LocalDateTime.now().plusHours(ttlHours) : null);
        return code;
    }

    /**
     * 访问码是否仍可用：未吊销且未过期
     */
    public boolean usable(ChatAttachmentEntity entity) {
        if (entity.getAccessCode() == null || entity.getAccessCode().isBlank()) {
            return false;
        }
        return entity.getAccessCodeExpiresAt() == null
                || entity.getAccessCodeExpiresAt().isAfter(LocalDateTime.now());
    }

    public void revoke(ChatAttachmentEntity entity) {
        entity.setAccessCode(null);
        entity.setAccessCodeExpiresAt(null);
    }

    private String uniqueCode() {
        for (int i = 0; i < 10; i++) {
            String code = ChatAttachmentEntity.generateAccessCode();
            if (!attachmentRepository.existsByAccessCode(code)) {
                return code;
            }
        }
        throw new IllegalStateException("访问码生成失败，请重试");
    }
}
