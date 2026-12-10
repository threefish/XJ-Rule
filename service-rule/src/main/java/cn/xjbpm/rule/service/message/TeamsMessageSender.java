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
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Microsoft Teams Incoming Webhook 消息发送
 *
 * @author 黄川 huchuc@vip.qq.com
 */
@Slf4j
@Component
public class TeamsMessageSender extends AbstractWebhookMessageSender {

    @Override
    protected Object buildPayload(MessageChannelEntity channel, String content, String msgType, String title) {
        if ("card".equals(msgType)) {
            Map<String, Object> card = new LinkedHashMap<>();
            card.put("type", "AdaptiveCard");
            card.put("version", "1.4");
            Map<String, Object> titleBlock = new LinkedHashMap<>();
            titleBlock.put("type", "TextBlock");
            titleBlock.put("text", title != null ? title : "");
            titleBlock.put("size", "Large");
            titleBlock.put("weight", "Bolder");
            Map<String, Object> bodyBlock = new LinkedHashMap<>();
            bodyBlock.put("type", "TextBlock");
            bodyBlock.put("text", content);
            bodyBlock.put("wrap", true);
            card.put("body", List.of(titleBlock, bodyBlock));
            return Map.of("type", "message", "attachments", List.of(Map.of("contentType", "application/vnd.microsoft.card.adaptive", "content", card)));
        }
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("@type", "MessageCard");
        payload.put("@context", "http://schema.org/extensions");
        if (title != null) {
            payload.put("summary", title);
            payload.put("themeColor", "0076D7");
            payload.put("title", title);
        }
        payload.put("sections", List.of(Map.of("activityTitle", title != null ? title : "消息通知", "text", content)));
        return payload;
    }
}
