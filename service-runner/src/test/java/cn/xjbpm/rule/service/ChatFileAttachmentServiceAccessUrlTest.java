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

import cn.xjbpm.rule.properties.RuleProperties;
import cn.xjbpm.rule.repository.ChatAttachmentRepository;
import cn.xjbpm.rule.repository.entity.ChatAttachmentEntity;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 附件外链地址：有效码复用、过期码重发、跨会话拒绝。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
class ChatFileAttachmentServiceAccessUrlTest {

    private static final String SESSION_ID = "im:dingtalk:1:abc";

    private ChatAttachmentRepository repository;
    private AttachmentAccessCodeService accessCodeService;
    private FileAccessUrlHelper urlHelper;
    private ChatFileAttachmentService service;
    private ChatAttachmentEntity entity;

    @BeforeEach
    void setUp() {
        RuleProperties properties = mock(RuleProperties.class);
        repository = mock(ChatAttachmentRepository.class);
        accessCodeService = mock(AttachmentAccessCodeService.class);
        urlHelper = mock(FileAccessUrlHelper.class);
        when(urlHelper.buildAccessUrl(anyString())).thenAnswer(
                invocation -> "https://files/" + invocation.getArgument(0));

        service = new ChatFileAttachmentService(properties, repository, accessCodeService, urlHelper,
                mock(AttachmentAccessService.class));

        entity = new ChatAttachmentEntity();
        entity.setId(7L);
        entity.setSessionId(SESSION_ID);
        entity.setAccessCode("KEEP");
        when(repository.findById(7L)).thenReturn(Optional.of(entity));
    }

    @Test
    void aUsableCodeIsReusedWithoutWritingTheRow() {
        when(accessCodeService.usable(entity)).thenReturn(true);

        assertThat(service.accessUrlFor(7L, SESSION_ID)).isEqualTo("https://files/KEEP");
        verify(repository, never()).save(any());
    }

    @Test
    void anExpiredCodeIsReassignedAndSaved() {
        when(accessCodeService.usable(entity)).thenReturn(false);
        when(accessCodeService.assign(entity)).thenAnswer(invocation -> {
            entity.setAccessCode("NEW");
            return "NEW";
        });

        assertThat(service.accessUrlFor(7L, SESSION_ID)).isEqualTo("https://files/NEW");
        verify(repository).save(entity);
    }

    @Test
    void aFileFromAnotherSessionIsRejected() {
        assertThatThrownBy(() -> service.accessUrlFor(7L, "im:dingtalk:1:other"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("不属于当前会话");
    }
}
