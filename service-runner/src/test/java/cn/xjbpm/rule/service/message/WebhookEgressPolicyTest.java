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
import cn.xjbpm.rule.security.EgressPolicy;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

/**
 * Webhook 发送必须走统一出站策略
 */
class WebhookEgressPolicyTest {

    private GenericWebhookSender sender;
    private MessageChannelEntity channel;

    @BeforeEach
    void setUp() {
        sender = new GenericWebhookSender();
        channel = new MessageChannelEntity();
        channel.setName("test-channel");
        channel.setType(MessageChannelType.GENERIC);
        channel.setWebhookUrl("https://93.184.216.34/hook");
    }

    @AfterEach
    void tearDown() {
        cn.xjbpm.rule.common.utils.http.SsrfValidator.configure(false, List.of());
    }

    @Test
    void blockedTargetReturnsFailureInsteadOfThrowing() {
        EgressPolicy policy = mock(EgressPolicy.class);
        doThrow(new SecurityException("目标主机不在出站白名单内: 93.184.216.34"))
                .when(policy).check(channel.getWebhookUrl());
        ReflectionTestUtils.setField(sender, "egressPolicy", policy);

        MessageSendResult result = sender.send(channel, "hello", "text", "title");

        assertThat(result.success()).isFalse();
        assertThat(result.errorMessage()).contains("白名单");
        verify(policy).check(channel.getWebhookUrl());
    }

    @Test
    void fallsBackToStaticValidatorWithoutSpringContext() {
        ReflectionTestUtils.setField(sender, "egressPolicy", null);
        channel.setWebhookUrl("http://127.0.0.1:9/hook");

        MessageSendResult result = sender.send(channel, "hello", "text", "title");

        assertThat(result.success()).isFalse();
        assertThat(result.errorMessage()).contains("内网");
    }
}
