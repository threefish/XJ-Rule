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
import com.fasterxml.jackson.core.JsonProcessingException;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Telegram Bot API 消息发送
 * <p>
 * webhookUrl 格式: https://api.telegram.org/bot{token}/sendMessage
 * extraConfig JSON: {"chat_id": "xxx", "parse_mode": "Markdown"}
 *
 * @author 黄川 huchuc@vip.qq.com
 */
@Slf4j
@Component
public class TelegramMessageSender extends AbstractWebhookMessageSender {

    @Override
    protected Object buildPayload(MessageChannelEntity channel, String content, String msgType, String title) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("chat_id", getChatId(channel));

        String text = content;
        if (title != null && !title.isEmpty()) {
            text = "*" + title + "*\n\n" + content;
        }
        payload.put("text", text);

        String parseMode = getParseMode(channel, msgType);
        if (parseMode != null) {
            payload.put("parse_mode", parseMode);
        }
        return payload;
    }

    private String getChatId(MessageChannelEntity channel) {
        if (channel.getExtraConfig() != null) {
            try {
                @SuppressWarnings("unchecked")
                Map<String, Object> config = OBJECT_MAPPER.readValue(channel.getExtraConfig(), Map.class);
                Object chatId = config.get("chat_id");
                if (chatId != null) return chatId.toString();
            } catch (JsonProcessingException e) {
                log.warn("解析 Telegram extraConfig 失败", e);
            }
        }
        return "";
    }

    private String getParseMode(MessageChannelEntity channel, String msgType) {
        if ("markdown".equals(msgType)) return "Markdown";
        if ("html".equals(msgType)) return "HTML";
        if (channel.getExtraConfig() != null) {
            try {
                @SuppressWarnings("unchecked")
                Map<String, Object> config = OBJECT_MAPPER.readValue(channel.getExtraConfig(), Map.class);
                Object parseMode = config.get("parse_mode");
                if (parseMode != null) return parseMode.toString();
            } catch (JsonProcessingException e) {
                log.warn("解析 Telegram extraConfig 失败", e);
            }
        }
        return null;
    }
}
