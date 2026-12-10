/**
 * Copyright 2025 threefish.
 * <p>
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 * <p>
 * http://www.apache.org/licenses/LICENSE-2.0
 */
package cn.xjbpm.rule.service;

import cn.xjbpm.rule.properties.RuleServiceProperties;
import cn.xjbpm.rule.repository.ChatAttachmentRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

/**
 * 会话附件配额。
 * <p>
 * 同时约束用户上传与 AI 生成的文件，避免单个会话把磁盘写满。
 * 阈值为 0 表示不限制，可在线调整（系统配置表，保存后立即生效）。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
@Service
@RequiredArgsConstructor
public class ChatAttachmentQuotaService {

    private final ChatAttachmentRepository attachmentRepository;
    private final RuleServiceProperties ruleServiceProperties;

    /**
     * 在写入文件前校验会话配额；超限抛出 {@link IllegalArgumentException}（工具层会转成可读错误）
     *
     * @param sessionId     会话 ID，必须非空
     * @param incomingBytes 本次将写入的字节数
     */
    public void assertCanAdd(String sessionId, long incomingBytes) {
        Integer maxFilesConfig = ruleServiceProperties.getChatMaxFilesPerSession();
        int maxFiles = maxFilesConfig == null ? 0 : maxFilesConfig;
        if (maxFiles > 0) {
            long count = attachmentRepository.countBySessionId(sessionId);
            if (count >= maxFiles) {
                throw new IllegalArgumentException("当前会话附件数量已达上限（" + maxFiles
                        + " 个），请新建会话或联系管理员调整 service.chat-max-files-per-session");
            }
        }

        Integer maxSizeConfig = ruleServiceProperties.getChatMaxTotalSizeMb();
        long maxBytes = (maxSizeConfig == null ? 0 : maxSizeConfig) * 1024L * 1024L;
        if (maxBytes > 0) {
            long used = attachmentRepository.sumFileSizeBySessionId(sessionId);
            if (used + incomingBytes > maxBytes) {
                throw new IllegalArgumentException("当前会话附件总大小已达上限（" + maxSizeConfig
                        + " MB），请新建会话或联系管理员调整 service.chat-max-total-size-mb");
            }
        }
    }
}
