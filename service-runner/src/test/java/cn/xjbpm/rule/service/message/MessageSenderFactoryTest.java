/**
 * Copyright 2025 threefish.
 * <p>
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 * <p>
 * http://www.apache.org/licenses/LICENSE-2.0
 */
package cn.xjbpm.rule.service.message;

import cn.xjbpm.rule.repository.entity.MessageChannelEntity;
import cn.xjbpm.rule.repository.enums.MessageChannelType;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.nullable;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * 附件只在邮件通道派发，其他类型必须明确失败
 */
class MessageSenderFactoryTest {

    private DingtalkMessageSender dingtalk;
    private EmailMessageSender email;
    private MessageSenderFactory factory;

    @BeforeEach
    void setUp() {
        dingtalk = mock(DingtalkMessageSender.class);
        email = mock(EmailMessageSender.class);
        factory = new MessageSenderFactory(List.of(
                dingtalk,
                mock(FeishuMessageSender.class),
                mock(WecomMessageSender.class),
                mock(SlackMessageSender.class),
                mock(DiscordMessageSender.class),
                mock(TelegramMessageSender.class),
                mock(TeamsMessageSender.class),
                mock(GenericWebhookSender.class),
                email));
    }

    @Test
    void routesEmailChannelWithAttachmentsToEmailStrategy() {
        MessageChannelEntity channel = channel(MessageChannelType.EMAIL);
        MessageSendResult expected = new MessageSendResult(true, "OK", null);
        when(email.send(channel, "body", "text", "title", List.of(1L), null)).thenReturn(expected);

        assertThat(factory.send(channel, "body", "text", "title", List.of(1L))).isEqualTo(expected);
        verify(email).send(channel, "body", "text", "title", List.of(1L), null);
    }

    @Test
    void routesDingtalkChannelWithoutAttachments() {
        MessageChannelEntity channel = channel(MessageChannelType.DINGTALK);
        when(dingtalk.send(any(), anyString(), anyString(), anyString(), anyList(), nullable(String.class)))
                .thenReturn(new MessageSendResult(true, "ok", null));

        assertThat(factory.send(channel, "body", "text", "title").success()).isTrue();
        verify(dingtalk).send(channel, "body", "text", "title", List.of(), null);
    }

    @Test
    void attachmentsForNonEmailChannelRejectedWithoutDispatch() {
        MessageChannelEntity channel = channel(MessageChannelType.DINGTALK);

        MessageSendResult result = factory.send(channel, "body", "text", "title", List.of(1L));

        assertThat(result.success()).isFalse();
        assertThat(result.errorMessage()).isEqualTo("当前通道类型不支持附件，仅邮件通道支持附件");
        verifyNoInteractions(dingtalk);
    }

    @Test
    void explicitRecipientsForNonEmailChannelRejectedWithoutDispatch() {
        MessageChannelEntity channel = channel(MessageChannelType.DINGTALK);

        MessageSendResult result = factory.send(channel, "body", "text", "title", List.of(), "a@x.com");

        assertThat(result.success()).isFalse();
        assertThat(result.errorMessage()).isEqualTo("当前通道类型不支持指定收件人，仅邮件通道支持");
        verifyNoInteractions(dingtalk);
    }

    @Test
    void unknownChannelTypeRejected() {
        MessageChannelEntity channel = channel(null);

        MessageSendResult result = factory.send(channel, "body", "text", "title");

        assertThat(result.success()).isFalse();
        assertThat(result.errorMessage()).isEqualTo("不支持的通道类型: null");
    }

    private MessageChannelEntity channel(MessageChannelType type) {
        MessageChannelEntity channel = new MessageChannelEntity();
        channel.setId(1L);
        channel.setName("test-channel");
        channel.setType(type);
        channel.setWebhookUrl(type == MessageChannelType.EMAIL ? "" : "https://example.com/hook");
        channel.setEnabled(true);
        return channel;
    }
}
