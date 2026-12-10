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

import java.util.List;

/**
 * 消息发送策略接口
 *
 * @author 黄川 huchuc@vip.qq.com
 */
public interface MessageSenderStrategy {

    /**
     * 发送消息
     *
     * @param channel 通道配置
     * @param content 消息内容
     * @param msgType 消息类型 (text, markdown, link 等)
     * @param title   标题（markdown/link 类型时使用）
     * @return 发送结果
     */
    MessageSendResult send(MessageChannelEntity channel, String content, String msgType, String title);

    /**
     * 带附件的发送：目前仅邮件通道支持真实附件，其他类型收到附件时明确失败，避免静默丢附件
     *
     * @param attachmentIds 会话附件文件 ID
     */
    default MessageSendResult send(MessageChannelEntity channel, String content, String msgType,
                                   String title, List<Long> attachmentIds) {
        return send(channel, content, msgType, title, attachmentIds, null);
    }

    /**
     * 带收件人覆盖的发送：目前仅邮件通道支持在单次发送中指定收件人
     *
     * @param attachmentIds 会话附件文件 ID
     * @param recipients    本次指定的收件人，空表示沿用通道配置
     */
    default MessageSendResult send(MessageChannelEntity channel, String content, String msgType,
                                   String title, List<Long> attachmentIds, String recipients) {
        if (recipients != null && !recipients.isBlank()) {
            return new MessageSendResult(false, null, "当前通道类型不支持指定收件人，仅邮件通道支持");
        }
        if (attachmentIds != null && !attachmentIds.isEmpty()) {
            return new MessageSendResult(false, null, "当前通道类型不支持附件，仅邮件通道支持附件");
        }
        return send(channel, content, msgType, title);
    }
}
