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
 * Discord Webhook 消息发送
 *
 * @author 黄川 huchuc@vip.qq.com
 */
@Slf4j
@Component
public class DiscordMessageSender extends AbstractWebhookMessageSender {

    @Override
    protected Object buildPayload(MessageChannelEntity channel, String content, String msgType, String title) {
        if ("embed".equals(msgType)) {
            Map<String, Object> embed = new LinkedHashMap<>();
            embed.put("title", title != null ? title : "");
            embed.put("description", content);
            embed.put("color", 3447003);
            return Map.of("embeds", List.of(embed));
        }
        return Map.of("content", content);
    }
}
