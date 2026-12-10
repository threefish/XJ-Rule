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

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 邮件通道 SMTP 配置解析与校验
 */
class EmailChannelConfigTest {

    @Test
    void defaultsToSslPort465AndUsesUsernameAsFrom() {
        EmailChannelConfig config = EmailChannelConfig.parse(
                "{\"host\":\"smtp.qq.com\",\"username\":\"bot@qq.com\",\"to\":\"ops@x.com\"}");

        assertThat(config.port()).isEqualTo(465);
        assertThat(config.useSSL()).isTrue();
        assertThat(config.from()).isEqualTo("bot@qq.com");
        assertThat(config.target()).isEqualTo("smtp.qq.com:465");
    }

    @Test
    void defaultsToStartTlsPort587WhenSslDisabled() {
        EmailChannelConfig config = EmailChannelConfig.parse(
                "{\"host\":\"smtp.qq.com\",\"username\":\"bot@qq.com\",\"to\":\"ops@x.com\",\"useSSL\":false}");

        assertThat(config.port()).isEqualTo(587);
        assertThat(config.useSSL()).isFalse();
    }

    @Test
    void acceptsPortAsString() {
        EmailChannelConfig config = EmailChannelConfig.parse(
                "{\"host\":\"smtp.qq.com\",\"port\":\"2525\",\"username\":\"bot@qq.com\",\"to\":\"ops@x.com\"}");

        assertThat(config.port()).isEqualTo(2525);
    }

    @Test
    void normalizesRecipientSeparators() {
        EmailChannelConfig config = EmailChannelConfig.parse(
                "{\"host\":\"smtp.qq.com\",\"username\":\"bot@qq.com\",\"to\":\" a@x.com; b@x.com，c@x.com  a@x.com\"," +
                        "\"cc\":\"cc1@x.com，cc2@x.com\"}");

        assertThat(config.to()).isEqualTo("a@x.com,b@x.com,c@x.com");
        assertThat(config.cc()).isEqualTo("cc1@x.com,cc2@x.com");
    }

    @Test
    void blankConfigRejected() {
        assertThatThrownBy(() -> EmailChannelConfig.parse("  "))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("邮件通道必须配置 SMTP 信息");
    }

    @Test
    void malformedJsonRejected() {
        assertThatThrownBy(() -> EmailChannelConfig.parse("not-json"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("SMTP 配置格式错误");
        assertThatThrownBy(() -> EmailChannelConfig.parse("[1,2]"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("SMTP 配置格式错误");
    }

    @Test
    void invalidPortRejected() {
        assertThatThrownBy(() -> EmailChannelConfig.parse(
                "{\"host\":\"smtp.qq.com\",\"port\":\"abc\",\"username\":\"bot@qq.com\",\"to\":\"ops@x.com\"}"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("SMTP 端口必须在 1-65535 之间");
        assertThatThrownBy(() -> EmailChannelConfig.parse(
                "{\"host\":\"smtp.qq.com\",\"port\":70000,\"username\":\"bot@qq.com\",\"to\":\"ops@x.com\"}"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("SMTP 端口必须在 1-65535 之间");
    }

    @Test
    void validateRequiresHostAccountAndRecipients() {
        EmailChannelConfig noHost = EmailChannelConfig.parse(
                "{\"username\":\"bot@qq.com\",\"to\":\"ops@x.com\"}");
        assertThatThrownBy(noHost::validate)
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("SMTP 服务器地址不能为空");

        EmailChannelConfig urlHost = EmailChannelConfig.parse(
                "{\"host\":\"smtp://smtp.qq.com\",\"username\":\"bot@qq.com\",\"to\":\"ops@x.com\"}");
        assertThatThrownBy(urlHost::validate)
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("SMTP 服务器地址格式不正确（只需主机名，如 smtp.qq.com）");

        EmailChannelConfig noAccount = EmailChannelConfig.parse(
                "{\"host\":\"smtp.qq.com\",\"to\":\"ops@x.com\"}");
        assertThatThrownBy(noAccount::validate)
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("SMTP 账号不能为空");

        EmailChannelConfig noRecipient = EmailChannelConfig.parse(
                "{\"host\":\"smtp.qq.com\",\"username\":\"bot@qq.com\"}");
        assertThatThrownBy(noRecipient::validate)
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("收件人地址不能为空");
    }

    @Test
    void invalidAddressRejectedWithOffendingValue() {
        EmailChannelConfig config = EmailChannelConfig.parse(
                "{\"host\":\"smtp.qq.com\",\"username\":\"bot@qq.com\",\"to\":\"not-an-email\"}");

        assertThatThrownBy(config::validate)
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("邮箱地址格式不正确: not-an-email");
    }

    @Test
    void withRecipientsOverridesDefaultRecipientOnly() {
        EmailChannelConfig original = EmailChannelConfig.parse(
                "{\"host\":\"smtp.qq.com\",\"username\":\"bot@qq.com\",\"to\":\"ops@x.com\",\"cc\":\"cc@x.com\"}");

        EmailChannelConfig overridden = original.withRecipients(" a@x.com; b@x.com ");

        assertThat(overridden.to()).isEqualTo("a@x.com,b@x.com");
        assertThat(overridden.cc()).isEqualTo("cc@x.com");
        assertThat(overridden.host()).isEqualTo(original.host());
        assertThat(original.to()).isEqualTo("ops@x.com");
    }

    @Test
    void withRecipientsBlankKeepsDefault() {
        EmailChannelConfig original = EmailChannelConfig.parse(
                "{\"host\":\"smtp.qq.com\",\"username\":\"bot@qq.com\",\"to\":\"ops@x.com\"}");

        assertThat(original.withRecipients("  ")).isSameAs(original);
        assertThat(original.withRecipients(null)).isSameAs(original);
    }

    @Test
    void withRecipientsRejectsInvalidAddress() {
        EmailChannelConfig config = EmailChannelConfig.parse(
                "{\"host\":\"smtp.qq.com\",\"username\":\"bot@qq.com\",\"to\":\"ops@x.com\"}");

        assertThatThrownBy(() -> config.withRecipients("not-an-email"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("邮箱地址格式不正确: not-an-email");
    }

    @Test
    void jsonRoundTripKeepsNormalizedValues() {
        EmailChannelConfig original = EmailChannelConfig.parse(
                "{\"host\":\"smtp.qq.com\",\"username\":\"bot@qq.com\",\"from\":\"noreply@qq.com\"," +
                        "\"fromName\":\"规则引擎\",\"useSSL\":false,\"to\":\"a@x.com; b@x.com\"}");

        EmailChannelConfig parsed = EmailChannelConfig.parse(original.toJson());

        assertThat(parsed).isEqualTo(original);
        assertThat(parsed.port()).isEqualTo(587);
    }

    @Test
    void parseOrNullSwallowsErrors() {
        assertThat(EmailChannelConfig.parseOrNull(null)).isNull();
        assertThat(EmailChannelConfig.parseOrNull("not-json")).isNull();
        assertThat(EmailChannelConfig.parseOrNull("{\"host\":\"smtp.qq.com\"}").host()).isEqualTo("smtp.qq.com");
    }
}
