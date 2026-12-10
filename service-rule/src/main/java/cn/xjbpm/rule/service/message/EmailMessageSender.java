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
import cn.xjbpm.rule.common.utils.EmailUtils;
import cn.xjbpm.rule.common.utils.http.SsrfValidator;
import cn.xjbpm.rule.engine.runtime.model.credentials.EmailCredential;
import cn.xjbpm.rule.repository.entity.ChatAttachmentEntity;
import cn.xjbpm.rule.repository.entity.MessageChannelEntity;
import cn.xjbpm.rule.security.EgressPolicy;
import cn.xjbpm.rule.service.AttachmentAccessService;
import cn.xjbpm.rule.utils.FileMimeTypes;
import cn.xjbpm.rule.utils.FileNameUtil;
import jakarta.mail.AuthenticationFailedException;
import lombok.extern.slf4j.Slf4j;
import org.commonmark.Extension;
import org.commonmark.ext.gfm.tables.TablesExtension;
import org.commonmark.parser.Parser;
import org.commonmark.renderer.html.HtmlRenderer;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.regex.Pattern;

/**
 * 邮件通道发送策略：SMTP 配置来自通道 extraConfig，密码来自加密 secret 字段
 *
 * @author 黄川 huchuc@vip.qq.com
 */
@Slf4j
@Component
public class EmailMessageSender implements MessageSenderStrategy {

    static final int MAX_ATTACHMENTS = 10;
    static final long MAX_ATTACHMENT_TOTAL_BYTES = 15L * 1024 * 1024;
    private static final int MAX_SUBJECT_LENGTH = 200;
    private static final int MAX_FILE_NAME_LENGTH = 150;
    private static final String CONTENT_TYPE_HTML = "HTML";
    private static final String CONTENT_TYPE_TEXT = "TEXT";
    private static final Pattern MIME_PATTERN = Pattern.compile("^[\\w.+-]+/[\\w.+-]+$");

    private static final List<Extension> MD_EXTENSIONS = List.of(TablesExtension.create());
    private static final Parser MD_PARSER = Parser.builder().extensions(MD_EXTENSIONS).build();
    private static final HtmlRenderer MD_RENDERER = HtmlRenderer.builder()
            .extensions(MD_EXTENSIONS)
            .escapeHtml(true)
            .build();

    private final AttachmentAccessService attachmentAccessService;

    /**
     * 字段注入而非构造器：单测不启动 Spring 容器时为 null，退回 SsrfValidator 的静态配置
     */
    @Autowired(required = false)
    private EgressPolicy egressPolicy;

    public EmailMessageSender(AttachmentAccessService attachmentAccessService) {
        this.attachmentAccessService = attachmentAccessService;
    }

    @Override
    public MessageSendResult send(MessageChannelEntity channel, String content, String msgType, String title) {
        return send(channel, content, msgType, title, List.of());
    }

    @Override
    public MessageSendResult send(MessageChannelEntity channel, String content, String msgType,
                                  String title, List<Long> attachmentIds) {
        return send(channel, content, msgType, title, attachmentIds, null);
    }

    @Override
    public MessageSendResult send(MessageChannelEntity channel, String content, String msgType,
                                  String title, List<Long> attachmentIds, String recipients) {
        try {
            EmailChannelConfig config = EmailChannelConfig.parse(channel.getExtraConfig());
            config.validate();
            // 本次指定了收件人则覆盖通道默认收件人
            config = config.withRecipients(recipients);
            String password = channel.getSecret();
            if (password == null || password.isBlank()) {
                return new MessageSendResult(false, null, "SMTP 密码未配置");
            }
            checkEgress(config.host());

            String subject = resolveSubject(title, channel.getName());
            String normalizedType = normalizeMsgType(msgType);
            String body = resolveBody(content, normalizedType);
            List<EmailAttachment> attachments = resolveAttachments(attachmentIds);

            log.info("发送邮件: channel={}, target={}, to={}, subject={}, msgType={}, attachments={}",
                    channel.getName(), config.target(), config.to(), subject, normalizedType, attachments.size());
            String response = deliver(config.toCredential(password), config, subject, body,
                    contentTypeOf(normalizedType), attachments);
            return new MessageSendResult(true, response, null);
        } catch (IllegalArgumentException e) {
            log.warn("邮件发送参数校验失败: channel={}, error={}", channel.getName(), e.getMessage());
            return new MessageSendResult(false, null, e.getMessage());
        } catch (AuthenticationFailedException e) {
            log.error("邮件发送失败(SMTP 认证): channel={}", channel.getName(), e);
            return new MessageSendResult(false, null, "SMTP 认证失败，请检查账号与密码");
        } catch (Exception e) {
            log.error("邮件发送失败: channel={}", channel.getName(), e);
            return new MessageSendResult(false, null, e.getMessage());
        }
    }

    /**
     * 单测替换此方法以捕获参数，避免真实 SMTP 调用
     */
    protected String deliver(EmailCredential credential, EmailChannelConfig config, String subject,
                             String body, String contentType, List<EmailAttachment> attachments) throws Exception {
        return EmailUtils.send(credential, config.to(), config.cc(), config.bcc(), subject, body,
                contentType, attachments, config.useSSL(), null);
    }

    private void checkEgress(String host) {
        if (egressPolicy != null) {
            egressPolicy.checkHost(host);
        } else {
            SsrfValidator.validateHost(host);
        }
    }

    private String resolveSubject(String title, String channelName) {
        String subject = title == null ? "" : title.replaceAll("[\\r\\n]+", " ").trim();
        if (subject.isEmpty()) {
            subject = channelName == null ? "" : channelName;
        }
        return subject.length() > MAX_SUBJECT_LENGTH ? subject.substring(0, MAX_SUBJECT_LENGTH) : subject;
    }

    private String normalizeMsgType(String msgType) {
        return msgType == null || msgType.isBlank() ? "text" : msgType.trim().toLowerCase();
    }

    private String resolveBody(String content, String msgType) {
        String text = content == null ? "" : content;
        if ("markdown".equals(msgType)) {
            String html = MD_RENDERER.render(MD_PARSER.parse(text));
            return "<!DOCTYPE html><html><head><meta charset=\"UTF-8\"></head><body>" + html + "</body></html>";
        }
        return text;
    }

    private String contentTypeOf(String msgType) {
        return "markdown".equals(msgType) || "html".equals(msgType) ? CONTENT_TYPE_HTML : CONTENT_TYPE_TEXT;
    }

    private List<EmailAttachment> resolveAttachments(List<Long> attachmentIds) {
        if (attachmentIds == null || attachmentIds.isEmpty()) {
            return List.of();
        }
        List<Long> ids = attachmentIds.stream().filter(Objects::nonNull).distinct().toList();
        if (ids.size() > MAX_ATTACHMENTS) {
            throw new IllegalArgumentException("邮件附件最多 " + MAX_ATTACHMENTS + " 个");
        }

        List<EmailAttachment> attachments = new ArrayList<>(ids.size());
        long declaredTotal = 0;
        long actualTotal = 0;
        for (Long fileId : ids) {
            ChatAttachmentEntity entity;
            try {
                entity = attachmentAccessService.requireReadable(fileId);
            } catch (RuntimeException e) {
                throw new IllegalArgumentException("附件不存在或无权访问（fileId=" + fileId + "）");
            }
            String name = sanitizeFileName(entity.getOriginalName());
            declaredTotal += entity.getFileSize() == null ? 0 : entity.getFileSize();
            if (declaredTotal > MAX_ATTACHMENT_TOTAL_BYTES) {
                throw new IllegalArgumentException("邮件附件总大小不能超过 15MB");
            }

            Path path = attachmentAccessService.resolvePath(entity.getStoragePath());
            if (!Files.isRegularFile(path)) {
                throw new IllegalArgumentException("附件文件在服务器上不存在: " + name);
            }
            byte[] bytes;
            try {
                bytes = Files.readAllBytes(path);
            } catch (IOException e) {
                throw new IllegalArgumentException("读取附件失败: " + name);
            }
            actualTotal += bytes.length;
            if (actualTotal > MAX_ATTACHMENT_TOTAL_BYTES) {
                throw new IllegalArgumentException("邮件附件总大小不能超过 15MB");
            }
            attachments.add(new EmailAttachment(name, resolveMimeType(entity.getMimeType(), name), bytes));
            log.info("邮件附件: fileId={}, name={}, size={} bytes", fileId, name, bytes.length);
        }
        log.info("邮件附件汇总: count={}, totalBytes={}", attachments.size(), actualTotal);
        return attachments;
    }

    private String sanitizeFileName(String name) {
        if (name == null || name.isBlank()) {
            return "attachment";
        }
        String cleaned = name.replaceAll("[\\r\\n\\t\\u0000-\\u001f\\\\/:*?\"<>|]", "_").trim();
        if (cleaned.isBlank()) {
            return "attachment";
        }
        if (cleaned.length() <= MAX_FILE_NAME_LENGTH) {
            return cleaned;
        }
        int dot = cleaned.lastIndexOf('.');
        String extension = dot > 0 && cleaned.length() - dot <= 10 ? cleaned.substring(dot) : "";
        return cleaned.substring(0, MAX_FILE_NAME_LENGTH - extension.length()) + extension;
    }

    private String resolveMimeType(String mimeType, String fileName) {
        if (mimeType != null && MIME_PATTERN.matcher(mimeType).matches()) {
            return mimeType;
        }
        return FileMimeTypes.mimeOf(FileNameUtil.extension(fileName));
    }
}
