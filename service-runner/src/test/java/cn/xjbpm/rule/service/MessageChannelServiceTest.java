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

import cn.xjbpm.rule.repository.MessageChannelRepository;
import cn.xjbpm.rule.repository.MessageLogRepository;
import cn.xjbpm.rule.repository.SysUserRepository;
import cn.xjbpm.rule.repository.entity.MessageChannelEntity;
import cn.xjbpm.rule.repository.enums.MessageChannelType;
import cn.xjbpm.rule.service.message.EmailChannelConfig;
import cn.xjbpm.rule.service.message.MessageSenderFactory;
import cn.xjbpm.rule.vo.MessageChannelVO;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 消息通道名只在 owner 内唯一
 */
class MessageChannelServiceTest {

    private MessageChannelRepository channelRepository;
    private MessageChannelService service;

    @BeforeEach
    void setUp() {
        channelRepository = mock(MessageChannelRepository.class);
        service = new MessageChannelService(channelRepository, mock(MessageLogRepository.class),
                mock(SysUserRepository.class), mock(MessageSenderFactory.class));
        UserContext.setUsername("alice");
    }

    @AfterEach
    void tearDown() {
        UserContext.clear();
    }

    @Test
    void duplicateNameInSameOwnerIsRejectedWithGenericMessage() {
        when(channelRepository.existsByOwnerIdAndName("alice", "daily")).thenReturn(true);

        assertThatThrownBy(() -> service.save(request(null, "daily")))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("通道名称已存在");
    }

    @Test
    void sameNameUnderAnotherOwnerIsAllowed() {
        when(channelRepository.existsByOwnerIdAndName("alice", "daily")).thenReturn(false);
        when(channelRepository.save(any())).thenAnswer(invocation -> {
            MessageChannelEntity entity = invocation.getArgument(0);
            entity.setId(1L);
            return entity;
        });

        assertThat(service.save(request(null, "daily"))).isEqualTo(1L);
    }

    @Test
    void renameToExistingNameInSameOwnerIsRejected() {
        MessageChannelEntity existing = channelEntity(5L, "alice", "old");
        when(channelRepository.findById(5L)).thenReturn(Optional.of(existing));
        when(channelRepository.existsByOwnerIdAndNameAndIdNot("alice", "new", 5L)).thenReturn(true);

        assertThatThrownBy(() -> service.save(request(5L, "new")))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("通道名称已存在");
        verify(channelRepository).findById(5L);
    }

    @Test
    void emailChannelStoresEmptyWebhookUrlAndNormalizedConfig() {
        stubNewSave();
        MessageChannelVO.Save request = emailRequest(null, "mail");
        request.setSecret("smtp-password");
        request.setExtraConfig("{\"host\":\"smtp.qq.com\",\"username\":\"bot@qq.com\",\"to\":\"a@x.com; b@x.com\"}");

        service.save(request);

        MessageChannelEntity saved = savedEntity();
        assertThat(saved.getType()).isEqualTo(MessageChannelType.EMAIL);
        assertThat(saved.getWebhookUrl()).isEmpty();
        assertThat(saved.getSecret()).isEqualTo("smtp-password");
        EmailChannelConfig config = EmailChannelConfig.parse(saved.getExtraConfig());
        assertThat(config.port()).isEqualTo(465);
        assertThat(config.to()).isEqualTo("a@x.com,b@x.com");
    }

    @Test
    void newEmailChannelWithoutPasswordRejected() {
        assertThatThrownBy(() -> service.save(emailRequest(null, "mail")))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("新建邮件通道时 SMTP 密码不能为空");
    }

    @Test
    void newEmailChannelWithoutConfigRejected() {
        MessageChannelVO.Save request = emailRequest(null, "mail");
        request.setSecret("smtp-password");

        assertThatThrownBy(() -> service.save(request))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("邮件通道必须配置 SMTP 信息");
    }

    @Test
    void emailConfigValidationErrorSurfaces() {
        MessageChannelVO.Save request = emailRequest(null, "mail");
        request.setSecret("smtp-password");
        request.setExtraConfig("{\"username\":\"bot@qq.com\",\"to\":\"a@x.com\"}");

        assertThatThrownBy(() -> service.save(request))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("SMTP 服务器地址不能为空");
    }

    @Test
    void switchingIntoEmailRequiresNewPassword() {
        MessageChannelEntity existing = channelEntity(5L, "alice", "old");
        existing.setType(MessageChannelType.DINGTALK);
        existing.setWebhookUrl("https://example.com/hook");
        existing.setSecret("dingtalk-sign");
        when(channelRepository.findById(5L)).thenReturn(Optional.of(existing));
        when(channelRepository.existsByOwnerIdAndNameAndIdNot("alice", "mail", 5L)).thenReturn(false);

        MessageChannelVO.Save request = emailRequest(5L, "mail");
        request.setExtraConfig("{\"host\":\"smtp.qq.com\",\"username\":\"bot@qq.com\",\"to\":\"a@x.com\"}");

        assertThatThrownBy(() -> service.save(request))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("切换到邮件通道时请填写 SMTP 密码");
    }

    @Test
    void switchingOutOfEmailClearsSecret() {
        MessageChannelEntity existing = channelEntity(5L, "alice", "mail");
        existing.setType(MessageChannelType.EMAIL);
        existing.setWebhookUrl("");
        existing.setExtraConfig("{\"host\":\"smtp.qq.com\",\"username\":\"bot@qq.com\",\"to\":\"a@x.com\"}");
        existing.setSecret("smtp-password");
        when(channelRepository.findById(5L)).thenReturn(Optional.of(existing));
        when(channelRepository.existsByOwnerIdAndNameAndIdNot("alice", "hook", 5L)).thenReturn(false);
        when(channelRepository.save(any())).thenAnswer(invocation -> invocation.getArgument(0));

        MessageChannelVO.Save request = request(5L, "hook");
        service.save(request);

        assertThat(savedEntity().getSecret()).isNull();
        assertThat(savedEntity().getType()).isEqualTo(MessageChannelType.DINGTALK);
        assertThat(savedEntity().getWebhookUrl()).isEqualTo("https://example.com/hook");
    }

    @Test
    void editingWebhookChannelToEmailLeftoverEmptyUrlRejected() {
        MessageChannelEntity existing = channelEntity(5L, "alice", "mail");
        existing.setType(MessageChannelType.EMAIL);
        existing.setWebhookUrl("");
        when(channelRepository.findById(5L)).thenReturn(Optional.of(existing));
        when(channelRepository.existsByOwnerIdAndNameAndIdNot("alice", "hook", 5L)).thenReturn(false);

        MessageChannelVO.Save request = request(5L, "hook");
        request.setWebhookUrl(null);

        assertThatThrownBy(() -> service.save(request))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("Webhook URL 不能为空");
    }

    @Test
    void unsupportedChannelTypeRejected() {
        MessageChannelVO.Save request = request(null, "odd");
        request.setType("SMS");

        assertThatThrownBy(() -> service.save(request))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("不支持的通道类型: SMS");
    }

    private void stubNewSave() {
        when(channelRepository.save(any())).thenAnswer(invocation -> invocation.getArgument(0));
    }

    private MessageChannelEntity savedEntity() {
        ArgumentCaptor<MessageChannelEntity> captor = ArgumentCaptor.forClass(MessageChannelEntity.class);
        verify(channelRepository).save(captor.capture());
        return captor.getValue();
    }

    private MessageChannelVO.Save emailRequest(Long id, String name) {
        MessageChannelVO.Save request = new MessageChannelVO.Save();
        request.setId(id);
        request.setName(name);
        request.setType("EMAIL");
        return request;
    }

    private MessageChannelVO.Save request(Long id, String name) {
        MessageChannelVO.Save request = new MessageChannelVO.Save();
        request.setId(id);
        request.setName(name);
        request.setType("DINGTALK");
        request.setWebhookUrl("https://example.com/hook");
        return request;
    }

    private MessageChannelEntity channelEntity(Long id, String owner, String name) {
        MessageChannelEntity entity = new MessageChannelEntity();
        entity.setId(id);
        entity.setOwnerId(owner);
        entity.setName(name);
        return entity;
    }
}
