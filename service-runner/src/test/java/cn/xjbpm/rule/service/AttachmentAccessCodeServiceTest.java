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
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * 附件访问码：128-bit 熵、过期与吊销
 */
class AttachmentAccessCodeServiceTest {

    private RuleServiceProperties properties;
    private AttachmentAccessCodeService service;
    private ChatAttachmentEntity entity;

    @BeforeEach
    void setUp() {
        ChatAttachmentRepository repository = mock(ChatAttachmentRepository.class);
        when(repository.existsByAccessCode(anyString())).thenReturn(false);
        properties = new RuleServiceProperties();
        service = new AttachmentAccessCodeService(repository, properties);
        entity = new ChatAttachmentEntity();
    }

    @Test
    void assignedCodeHas128BitEntropyAndNoExpiryByDefault() {
        String code = service.assign(entity);
        assertThat(code).hasSize(26);
        assertThat(entity.getAccessCodeExpiresAt()).isNull();
        assertThat(service.usable(entity)).isTrue();
    }

    @Test
    void ttlConfigAddsExpiry() {
        properties.setAttachmentAccessCodeTtlHours(2);
        service.assign(entity);
        assertThat(entity.getAccessCodeExpiresAt()).isAfter(LocalDateTime.now().plusMinutes(59));
        assertThat(service.usable(entity)).isTrue();
    }

    @Test
    void expiredCodeIsNotUsable() {
        service.assign(entity);
        entity.setAccessCodeExpiresAt(LocalDateTime.now().minusSeconds(1));
        assertThat(service.usable(entity)).isFalse();
    }

    @Test
    void revokedCodeIsNotUsable() {
        service.assign(entity);
        service.revoke(entity);
        assertThat(entity.getAccessCode()).isNull();
        assertThat(service.usable(entity)).isFalse();
    }
}
