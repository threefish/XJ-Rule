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
import cn.xjbpm.rule.repository.entity.SysRoleEntity;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * AttachmentAccessServiceTest服务
 *
 * @author 黄川 huchuc@vip.qq.com
 */
class AttachmentAccessServiceTest {

    private final ChatAttachmentRepository attachmentRepository = mock(ChatAttachmentRepository.class);
    private final AgentSessionOwnerLookup agentSessionOwnerLookup = mock(AgentSessionOwnerLookup.class);
    private final AttachmentAccessService service = new AttachmentAccessService(
            attachmentRepository, agentSessionOwnerLookup, new RuleProperties());

    @AfterEach
    void tearDown() {
        UserContext.clear();
    }

    @Test
    void ownerForSessionUsesSessionOwner() {
        when(agentSessionOwnerLookup.ownerOf("s1")).thenReturn(Optional.of("alice"));

        UserContext.setCurrent(new UserContext.CurrentUser("admin", SysRoleEntity.CODE_ADMIN, true));

        assertThat(service.ownerForSession("s1")).isEqualTo("alice");
    }

    @Test
    void ownerForSessionFallsBackToCurrentUser() {
        UserContext.setUsername("alice");

        assertThat(service.ownerForSession("missing")).isEqualTo("alice");
    }

    @Test
    void requireOwnerForSessionAllowsOwnSession() {
        when(agentSessionOwnerLookup.ownerOf("s1")).thenReturn(Optional.of("alice"));
        UserContext.setUsername("alice");

        assertThat(service.requireOwnerForSession("s1")).isEqualTo("alice");
    }

    @Test
    void requireOwnerForSessionAllowsAdminOnOthersSession() {
        when(agentSessionOwnerLookup.ownerOf("s1")).thenReturn(Optional.of("alice"));
        UserContext.setCurrent(new UserContext.CurrentUser("root", SysRoleEntity.CODE_ADMIN, true));

        assertThat(service.requireOwnerForSession("s1")).isEqualTo("alice");
    }

    @Test
    void requireOwnerForSessionRejectsOtherUsersSession() {
        when(agentSessionOwnerLookup.ownerOf("s1")).thenReturn(Optional.of("alice"));
        UserContext.setUsername("bob");

        assertThatThrownBy(() -> service.requireOwnerForSession("s1"))
                .isInstanceOf(NotFoundException.class);
    }

    @Test
    void requireOwnerForSessionRejectsMissingSession() {
        UserContext.setUsername("alice");

        assertThatThrownBy(() -> service.requireOwnerForSession("missing"))
                .isInstanceOf(NotFoundException.class);
    }

    @Test
    void effectiveOwnerRejectsMismatchedAttachment() {
        ChatAttachmentEntity attachment = new ChatAttachmentEntity();
        attachment.setSessionId("s1");
        attachment.setOwnerId("bob");
        when(agentSessionOwnerLookup.ownerOf("s1")).thenReturn(Optional.of("alice"));

        assertThat(service.effectiveOwner(attachment)).isNull();
    }

    @Test
    void sessionOwnerIsEmptyWhenLookupHasNoOwner() {
        assertThat(service.sessionOwner("ax1")).isEmpty();
    }
}
