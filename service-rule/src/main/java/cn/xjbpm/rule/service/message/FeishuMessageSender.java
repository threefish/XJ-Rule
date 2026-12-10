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

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 飞书机器人消息发送
 *
 * @author 黄川 huchuc@vip.qq.com
 */
@Slf4j
@Component
public class FeishuMessageSender extends AbstractWebhookMessageSender {

    @Override
    protected Object buildPayload(MessageChannelEntity channel, String content, String msgType, String title) {
        Map<String, Object> payload = new LinkedHashMap<>();

        String secret = channel.getSecret();
        if (secret != null && !secret.isEmpty()) {
            String timestamp = String.valueOf(System.currentTimeMillis() / 1000);
            payload.put("timestamp", timestamp);
            payload.put("sign", sign(timestamp, secret));
        }

        switch (msgType) {
            case "post" -> {
                payload.put("msg_type", "post");
                Map<String, Object> post = new LinkedHashMap<>();
                Map<String, Object> zhCn = new LinkedHashMap<>();
                zhCn.put("title", title != null ? title : "");
                zhCn.put("content", new Object[][]{{Map.of("tag", "text", "text", content)}});
                post.put("zh_cn", zhCn);
                payload.put("content", post);
            }
            case "interactive" -> {
                payload.put("msg_type", "interactive");
                Map<String, Object> card = new LinkedHashMap<>();
                Map<String, Object> header = new LinkedHashMap<>();
                header.put("title", Map.of("tag", "plain_text", "content", title != null ? title : "消息通知"));
                card.put("header", header);
                card.put("elements", new Object[]{Map.of("tag", "markdown", "content", content)});
                payload.put("content", card);
            }
            default -> {
                payload.put("msg_type", "text");
                payload.put("content", Map.of("text", content));
            }
        }
        return payload;
    }

    @Override
    protected MessageSendResult parseResult(MessageChannelEntity channel, String responseBody) {
        try {
            JsonNode node = OBJECT_MAPPER.readTree(responseBody);
            int code = node.path("code").asInt(-1);
            if (code == 0) {
                return new MessageSendResult(true, responseBody, null);
            }
            String msg = node.path("msg").asText(node.path("StatusMessage").asText(Messages.UNKNOWN_ERROR));
            return new MessageSendResult(false, responseBody, "code=" + code + ", " + msg);
        } catch (Exception e) {
            return new MessageSendResult(true, responseBody, null);
        }
    }

    private String sign(String timestamp, String secret) {
        try {
            String stringToSign = timestamp + "." + secret;
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(stringToSign.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            return Base64.getEncoder().encodeToString(mac.doFinal(new byte[0]));
        } catch (Exception e) {
            log.error("飞书签名失败", e);
            return "";
        }
    }
}
