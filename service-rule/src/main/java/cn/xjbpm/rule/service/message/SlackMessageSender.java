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

import java.util.Map;

/**
 * Slack Incoming Webhook 消息发送
 *
 * @author 黄川 huchuc@vip.qq.com
 */
@Slf4j
@Component
public class SlackMessageSender extends AbstractWebhookMessageSender {

    @Override
    protected Object buildPayload(MessageChannelEntity channel, String content, String msgType, String title) {
        if ("blocks".equals(msgType)) {
            return Map.of(
                    "text", title != null ? title : content,
                    "blocks", new Object[]{
                            Map.of("type", "header", "text", Map.of("type", "plain_text", "text", title != null ? title : "Message")),
                            Map.of("type", "section", "text", Map.of("type", "mrkdwn", "text", content))
                    }
            );
        }
        return Map.of("text", content);
    }
}
