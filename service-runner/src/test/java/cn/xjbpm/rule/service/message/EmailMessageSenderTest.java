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

import cn.xjbpm.rule.common.utils.EmailAttachment;
import cn.xjbpm.rule.engine.runtime.model.credentials.EmailCredential;
import cn.xjbpm.rule.error.NotFoundException;
import cn.xjbpm.rule.repository.entity.ChatAttachmentEntity;
import cn.xjbpm.rule.repository.entity.MessageChannelEntity;
import cn.xjbpm.rule.repository.enums.MessageChannelType;
import cn.xjbpm.rule.security.EgressPolicy;
import cn.xjbpm.rule.service.AttachmentAccessService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.test.util.ReflectionTestUtils;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 邮件通道发送策略：正文渲染、主题处理与附件读取（不连真实 SMTP）
 */
class EmailMessageSenderTest {

    private static final String VALID_CONFIG =
            "{\"host\":\"smtp.qq.com\",\"username\":\"bot@qq.com\",\"to\":\"ops@x.com\",\"useSSL\":true}";

    @TempDir
    Path tempDir;

    private AttachmentAccessService attachmentAccessService;
    private EgressPolicy egressPolicy;
    private CapturingSender sender;

    @BeforeEach
    void setUp() {
        attachmentAccessService = mock(AttachmentAccessService.class);
        egressPolicy = mock(EgressPolicy.class);
        sender = new CapturingSender(attachmentAccessService);
        ReflectionTestUtils.setField(sender, "egressPolicy", egressPolicy);
    }

    @Test
    void textMessageSentAsPlainText() {
        MessageSendResult result = sender.send(channel(VALID_CONFIG), "服务已恢复", "text", "告警恢复");

        assertThat(result.success()).isTrue();
        assertThat(sender.subject).isEqualTo("告警恢复");
        assertThat(sender.body).isEqualTo("服务已恢复");
        assertThat(sender.contentType).isEqualTo("TEXT");
        assertThat(sender.credential.getHost()).isEqualTo("smtp.qq.com");
        assertThat(sender.credential.getPort()).isEqualTo(465);
        assertThat(sender.credential.getPassword()).isEqualTo("smtp-password");
        assertThat(sender.config.to()).isEqualTo("ops@x.com");
        verify(egressPolicy).checkHost("smtp.qq.com");
    }

    @Test
    void markdownRenderedToHtmlWithTablesAndEscapedRawHtml() {
        String markdown = "| 指标 | 值 |\n|---|---|\n| CPU | 90% |\n\n<script>alert(1)</script>";

        MessageSendResult result = sender.send(channel(VALID_CONFIG), markdown, "markdown", "日报");

        assertThat(result.success()).isTrue();
        assertThat(sender.contentType).isEqualTo("HTML");
        assertThat(sender.body).startsWith("<!DOCTYPE html>");
        assertThat(sender.body).contains("<table>");
        assertThat(sender.body).contains("&lt;script&gt;");
        assertThat(sender.body).doesNotContain("<script>");
    }

    @Test
    void htmlMessagePassedThroughUnchanged() {
        String html = "<h1>告警</h1><p>CPU 90%</p>";

        MessageSendResult result = sender.send(channel(VALID_CONFIG), html, "HTML", "告警");

        assertThat(result.success()).isTrue();
        assertThat(sender.contentType).isEqualTo("HTML");
        assertThat(sender.body).isEqualTo(html);
    }

    @Test
    void subjectFallsBackToChannelNameAndStripsLineBreaks() {
        sender.send(channel(VALID_CONFIG), "x", "text", null);
        assertThat(sender.subject).isEqualTo("ops-mail");

        sender.send(channel(VALID_CONFIG), "x", "text", " 第一行\r\n第二行 ");
        assertThat(sender.subject).isEqualTo("第一行 第二行");

        sender.send(channel(VALID_CONFIG), "x", "text", "a".repeat(300));
        assertThat(sender.subject).hasSize(200);
    }

    @Test
    void missingPasswordRejected() {
        MessageChannelEntity channel = channel(VALID_CONFIG);
        channel.setSecret(null);

        MessageSendResult result = sender.send(channel, "x", "text", "t");

        assertThat(result.success()).isFalse();
        assertThat(result.errorMessage()).isEqualTo("SMTP 密码未配置");
    }

    @Test
    void egressRejectionIsReported() {
        doThrow(new SecurityException("目标主机不在出站白名单内: smtp.qq.com"))
                .when(egressPolicy).checkHost("smtp.qq.com");

        MessageSendResult result = sender.send(channel(VALID_CONFIG), "x", "text", "t");

        assertThat(result.success()).isFalse();
        assertThat(result.errorMessage()).contains("白名单");
    }

    @Test
    void attachmentReadFromDiskWithChineseFileName() throws Exception {
        Path file = tempDir.resolve("stored.pdf");
        byte[] content = "pdf-bytes".getBytes(StandardCharsets.UTF_8);
        Files.write(file, content);
        ChatAttachmentEntity entity = attachmentEntity("季度 报告.pdf", "application/pdf", content.length, "message/20260101/stored.pdf");
        when(attachmentAccessService.requireReadable(7L)).thenReturn(entity);
        when(attachmentAccessService.resolvePath("message/20260101/stored.pdf")).thenReturn(file);

        MessageSendResult result = sender.send(channel(VALID_CONFIG), "见附件", "text", "月报", List.of(7L));

        assertThat(result.success()).isTrue();
        assertThat(sender.attachments).hasSize(1);
        EmailAttachment attachment = sender.attachments.get(0);
        assertThat(attachment.fileName()).isEqualTo("季度 报告.pdf");
        assertThat(attachment.mimeType()).isEqualTo("application/pdf");
        assertThat(attachment.content()).isEqualTo(content);
        assertThat(result.response()).isEqualTo("OK");
    }

    @Test
    void attachmentFileNameSanitizedAndMimeFallsBackToExtension() throws Exception {
        Path file = tempDir.resolve("stored.bin");
        Files.write(file, new byte[]{1, 2, 3});
        ChatAttachmentEntity entity = attachmentEntity("a/b\\c.csv", null, 3, "message/x.bin");
        when(attachmentAccessService.requireReadable(anyLong())).thenReturn(entity);
        when(attachmentAccessService.resolvePath("message/x.bin")).thenReturn(file);

        MessageSendResult result = sender.send(channel(VALID_CONFIG), "x", "text", "t", List.of(9L));

        assertThat(result.success()).isTrue();
        assertThat(sender.attachments.get(0).fileName()).isEqualTo("a_b_c.csv");
        assertThat(sender.attachments.get(0).mimeType()).isEqualTo("text/csv");
    }

    @Test
    void duplicateAttachmentIdsAreDeduplicated() throws Exception {
        Path file = tempDir.resolve("stored.pdf");
        Files.write(file, new byte[]{1});
        when(attachmentAccessService.requireReadable(7L))
                .thenReturn(attachmentEntity("one.pdf", "application/pdf", 1, "message/one.pdf"));
        when(attachmentAccessService.resolvePath("message/one.pdf")).thenReturn(file);

        MessageSendResult result = sender.send(channel(VALID_CONFIG), "x", "text", "t", List.of(7L, 7L));

        assertThat(result.success()).isTrue();
        assertThat(sender.attachments).hasSize(1);
    }

    @Test
    void moreThanTenAttachmentsRejected() {
        List<Long> ids = new ArrayList<>();
        for (long i = 1; i <= EmailMessageSender.MAX_ATTACHMENTS + 1; i++) {
            ids.add(i);
        }

        MessageSendResult result = sender.send(channel(VALID_CONFIG), "x", "text", "t", ids);

        assertThat(result.success()).isFalse();
        assertThat(result.errorMessage()).isEqualTo("邮件附件最多 10 个");
    }

    @Test
    void unreadableAttachmentRejected() {
        when(attachmentAccessService.requireReadable(7L)).thenThrow(NotFoundException.of("文件"));

        MessageSendResult result = sender.send(channel(VALID_CONFIG), "x", "text", "t", List.of(7L));

        assertThat(result.success()).isFalse();
        assertThat(result.errorMessage()).isEqualTo("附件不存在或无权访问（fileId=7）");
    }

    @Test
    void missingFileOnDiskRejected() {
        when(attachmentAccessService.requireReadable(7L))
                .thenReturn(attachmentEntity("gone.pdf", "application/pdf", 10, "message/gone.pdf"));
        when(attachmentAccessService.resolvePath("message/gone.pdf")).thenReturn(tempDir.resolve("gone.pdf"));

        MessageSendResult result = sender.send(channel(VALID_CONFIG), "x", "text", "t", List.of(7L));

        assertThat(result.success()).isFalse();
        assertThat(result.errorMessage()).isEqualTo("附件文件在服务器上不存在: gone.pdf");
    }

    @Test
    void oversizedDeclaredTotalRejectedWithoutReadingDisk() {
        when(attachmentAccessService.requireReadable(7L))
                .thenReturn(attachmentEntity("big.zip", "application/zip",
                        (int) EmailMessageSender.MAX_ATTACHMENT_TOTAL_BYTES + 1, "message/big.zip"));

        MessageSendResult result = sender.send(channel(VALID_CONFIG), "x", "text", "t", List.of(7L));

        assertThat(result.success()).isFalse();
        assertThat(result.errorMessage()).isEqualTo("邮件附件总大小不能超过 15MB");
    }

    @Test
    void explicitRecipientsOverrideChannelDefault() {
        MessageSendResult result = sender.send(channel(VALID_CONFIG), "x", "text", "t",
                List.of(), " other@x.com; third@x.com ");

        assertThat(result.success()).isTrue();
        assertThat(sender.config.to()).isEqualTo("other@x.com,third@x.com");
        assertThat(sender.config.host()).isEqualTo("smtp.qq.com");
    }

    @Test
    void blankExplicitRecipientsUseChannelDefault() {
        MessageSendResult result = sender.send(channel(VALID_CONFIG), "x", "text", "t", List.of(), "");

        assertThat(result.success()).isTrue();
        assertThat(sender.config.to()).isEqualTo("ops@x.com");
    }

    @Test
    void invalidExplicitRecipientsRejected() {
        MessageSendResult result = sender.send(channel(VALID_CONFIG), "x", "text", "t",
                List.of(), "not-an-email");

        assertThat(result.success()).isFalse();
        assertThat(result.errorMessage()).isEqualTo("邮箱地址格式不正确: not-an-email");
    }

    @Test
    void invalidConfigSurfacesValidationMessage() {
        MessageSendResult result = sender.send(channel("{}"), "x", "text", "t");

        assertThat(result.success()).isFalse();
        assertThat(result.errorMessage()).isEqualTo("SMTP 服务器地址不能为空");
    }

    private MessageChannelEntity channel(String extraConfig) {
        MessageChannelEntity channel = new MessageChannelEntity();
        channel.setId(1L);
        channel.setName("ops-mail");
        channel.setType(MessageChannelType.EMAIL);
        channel.setWebhookUrl("");
        channel.setExtraConfig(extraConfig);
        channel.setSecret("smtp-password");
        channel.setEnabled(true);
        return channel;
    }

    private ChatAttachmentEntity attachmentEntity(String name, String mimeType, long size, String storagePath) {
        ChatAttachmentEntity entity = new ChatAttachmentEntity();
        entity.setId(7L);
        entity.setOriginalName(name);
        entity.setMimeType(mimeType);
        entity.setFileSize(size);
        entity.setStoragePath(storagePath);
        return entity;
    }

    static class CapturingSender extends EmailMessageSender {

        EmailCredential credential;
        EmailChannelConfig config;
        String subject;
        String body;
        String contentType;
        List<EmailAttachment> attachments;

        CapturingSender(AttachmentAccessService attachmentAccessService) {
            super(attachmentAccessService);
        }

        @Override
        protected String deliver(EmailCredential credential, EmailChannelConfig config, String subject,
                                 String body, String contentType, List<EmailAttachment> attachments) {
            this.credential = credential;
            this.config = config;
            this.subject = subject;
            this.body = body;
            this.contentType = contentType;
            this.attachments = attachments;
            return "OK";
        }
    }
}
