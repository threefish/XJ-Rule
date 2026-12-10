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
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.EnumMap;
import java.util.List;
import java.util.Map;

/**
 * 消息发送工厂 - 根据通道类型路由到对应的发送策略
 *
 * @author 黄川 huchuc@vip.qq.com
 */
@Slf4j
@Component
public class MessageSenderFactory {

    private final Map<MessageChannelType, MessageSenderStrategy> strategyMap;

    public MessageSenderFactory(List<MessageSenderStrategy> strategies) {
        strategyMap = new EnumMap<>(MessageChannelType.class);
        strategyMap.put(MessageChannelType.DINGTALK, findStrategy(strategies, DingtalkMessageSender.class));
        strategyMap.put(MessageChannelType.FEISHU, findStrategy(strategies, FeishuMessageSender.class));
        strategyMap.put(MessageChannelType.WECOM, findStrategy(strategies, WecomMessageSender.class));
        strategyMap.put(MessageChannelType.SLACK, findStrategy(strategies, SlackMessageSender.class));
        strategyMap.put(MessageChannelType.DISCORD, findStrategy(strategies, DiscordMessageSender.class));
        strategyMap.put(MessageChannelType.TELEGRAM, findStrategy(strategies, TelegramMessageSender.class));
        strategyMap.put(MessageChannelType.TEAMS, findStrategy(strategies, TeamsMessageSender.class));
        strategyMap.put(MessageChannelType.GENERIC, findStrategy(strategies, GenericWebhookSender.class));
        strategyMap.put(MessageChannelType.EMAIL, findStrategy(strategies, EmailMessageSender.class));
    }

    private MessageSenderStrategy findStrategy(List<MessageSenderStrategy> strategies, Class<? extends MessageSenderStrategy> clazz) {
        return strategies.stream()
                .filter(s -> clazz.isInstance(s))
                .findFirst()
                .orElseThrow(() -> new IllegalStateException("未找到消息发送策略: " + clazz.getSimpleName()));
    }

    public MessageSendResult send(MessageChannelEntity channel, String content, String msgType, String title) {
        return send(channel, content, msgType, title, List.of(), null);
    }

    public MessageSendResult send(MessageChannelEntity channel, String content, String msgType,
                                  String title, List<Long> attachmentIds) {
        return send(channel, content, msgType, title, attachmentIds, null);
    }

    public MessageSendResult send(MessageChannelEntity channel, String content, String msgType,
                                  String title, List<Long> attachmentIds, String recipients) {
        MessageSenderStrategy strategy = strategyMap.get(channel.getType());
        if (strategy == null) {
            return new MessageSendResult(false, null, "不支持的通道类型: " + channel.getType());
        }
        if (attachmentIds != null && !attachmentIds.isEmpty()
                && channel.getType() != MessageChannelType.EMAIL) {
            return new MessageSendResult(false, null, "当前通道类型不支持附件，仅邮件通道支持附件");
        }
        if (recipients != null && !recipients.isBlank()
                && channel.getType() != MessageChannelType.EMAIL) {
            return new MessageSendResult(false, null, "当前通道类型不支持指定收件人，仅邮件通道支持");
        }
        try {
            return strategy.send(channel, content, msgType, title, attachmentIds, recipients);
        } catch (Exception e) {
            log.error("消息发送异常: channel={}, type={}", channel.getName(), channel.getType(), e);
            return new MessageSendResult(false, null, "发送异常: " + e.getMessage());
        }
    }
}
