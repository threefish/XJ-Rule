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
import cn.xjbpm.rule.constant.Messages;
import com.fasterxml.jackson.databind.JsonNode;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 企业微信机器人消息发送
 *
 * @author 黄川 huchuc@vip.qq.com
 */
@Slf4j
@Component
public class WecomMessageSender extends AbstractWebhookMessageSender {

    @Override
    protected Object buildPayload(MessageChannelEntity channel, String content, String msgType, String title) {
        Map<String, Object> payload = new LinkedHashMap<>();
        switch (msgType) {
            case "markdown" -> {
                payload.put("msgtype", "markdown");
                payload.put("markdown", Map.of("content", content));
            }
            case "news" -> {
                payload.put("msgtype", "news");
                Map<String, Object> article = new LinkedHashMap<>();
                article.put("title", title != null ? title : "");
                article.put("description", content);
                payload.put("news", Map.of("articles", List.of(article)));
            }
            default -> {
                payload.put("msgtype", "text");
                payload.put("text", textPayload(content));
            }
        }
        return payload;
    }

    @Override
    protected MessageSendResult parseResult(MessageChannelEntity channel, String responseBody) {
        try {
            JsonNode node = OBJECT_MAPPER.readTree(responseBody);
            int errcode = node.path("errcode").asInt(-1);
            if (errcode == 0) {
                return new MessageSendResult(true, responseBody, null);
            }
            String errmsg = node.path("errmsg").asText(Messages.UNKNOWN_ERROR);
            return new MessageSendResult(false, responseBody, "errcode=" + errcode + ", " + errmsg);
        } catch (Exception e) {
            return new MessageSendResult(true, responseBody, null);
        }
    }
}
