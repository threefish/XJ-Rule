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
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 钉钉机器人消息发送
 *
 * @author 黄川 huchuc@vip.qq.com
 */
@Slf4j
@Component
public class DingtalkMessageSender extends AbstractWebhookMessageSender {

    @Override
    protected Object buildPayload(MessageChannelEntity channel, String content, String msgType, String title) {
        Map<String, Object> payload = new LinkedHashMap<>();
        switch (msgType) {
            case "markdown" -> {
                payload.put("msgtype", "markdown");
                Map<String, Object> markdown = new LinkedHashMap<>();
                markdown.put("title", title != null ? title : "消息通知");
                markdown.put("text", content);
                payload.put("markdown", markdown);
            }
            case "link" -> {
                payload.put("msgtype", "link");
                Map<String, Object> link = new LinkedHashMap<>();
                link.put("title", title != null ? title : "");
                link.put("text", content);
                payload.put("link", link);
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

    @Override
    protected String buildUrl(MessageChannelEntity channel) {
        String url = channel.getWebhookUrl();
        String secret = channel.getSecret();
        if (secret != null && !secret.isEmpty()) {
            long timestamp = System.currentTimeMillis();
            String sign = sign(timestamp, secret);
            url += (url.contains("?") ? "&" : "?") + "timestamp=" + timestamp + "&sign=" + URLEncoder.encode(sign, StandardCharsets.UTF_8);
        }
        return url;
    }

    private String sign(long timestamp, String secret) {
        try {
            String stringToSign = timestamp + "\n" + secret;
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            byte[] signData = mac.doFinal(stringToSign.getBytes(StandardCharsets.UTF_8));
            return java.util.Base64.getEncoder().encodeToString(signData);
        } catch (Exception e) {
            log.error("钉钉签名失败", e);
            return "";
        }
    }
}
