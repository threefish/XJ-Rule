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
import org.springframework.http.HttpHeaders;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 自定义 Webhook 消息发送
 * <p>
 * 支持变量替换模板。extraConfig JSON 格式:
 * {
 *   "headers": {"X-Custom": "value"},
 *   "bodyTemplate": "{\"msg\": \"{{content}}\", \"title\": \"{{title}}\"}",
 *   "variables": {"key1": "value1"}
 * }
 * <p>
 * 如果未配置 bodyTemplate，则默认发送 {"content": "...", "title": "...", "msgType": "..."}
 *
 * @author 黄川 huchuc@vip.qq.com
 */
@Slf4j
@Component
public class GenericWebhookSender extends AbstractWebhookMessageSender {

    @Override
    protected Object buildPayload(MessageChannelEntity channel, String content, String msgType, String title) {
        Map<String, Object> config = parseExtraConfig(channel);

        String bodyTemplate = (String) config.get("bodyTemplate");
        if (bodyTemplate != null && !bodyTemplate.isEmpty()) {
            String resolved = bodyTemplate
                    .replace("{{content}}", escapeJson(content))
                    .replace("{{title}}", escapeJson(title != null ? title : ""))
                    .replace("{{msgType}}", escapeJson(msgType))
                    .replace("{{timestamp}}", String.valueOf(System.currentTimeMillis()));

            @SuppressWarnings("unchecked")
            Map<String, Object> variables = (Map<String, Object>) config.get("variables");
            if (variables != null) {
                for (Map.Entry<String, Object> entry : variables.entrySet()) {
                    resolved = resolved.replace("{{" + entry.getKey() + "}}", escapeJson(String.valueOf(entry.getValue())));
                }
            }
            return resolved;
        }

        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("content", content);
        if (title != null) {
            payload.put("title", title);
        }
        payload.put("msgType", msgType);
        payload.put("timestamp", System.currentTimeMillis());

        @SuppressWarnings("unchecked")
        Map<String, Object> variables = (Map<String, Object>) config.get("variables");
        if (variables != null) {
            payload.putAll(variables);
        }
        return payload;
    }

    @Override
    protected HttpHeaders buildHeaders(MessageChannelEntity channel) {
        HttpHeaders headers = super.buildHeaders(channel);
        Map<String, Object> config = parseExtraConfig(channel);

        @SuppressWarnings("unchecked")
        Map<String, Object> customHeaders = (Map<String, Object>) config.get("headers");
        if (customHeaders != null) {
            customHeaders.forEach((key, value) -> headers.set(key, String.valueOf(value)));
        }
        return headers;
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> parseExtraConfig(MessageChannelEntity channel) {
        if (channel.getExtraConfig() != null) {
            try {
                return OBJECT_MAPPER.readValue(channel.getExtraConfig(), Map.class);
            } catch (JsonProcessingException e) {
                log.warn("解析 Generic Webhook extraConfig 失败", e);
            }
        }
        return new LinkedHashMap<>();
    }

    private String escapeJson(String value) {
        if (value == null) return "";
        return value.replace("\\", "\\\\")
                .replace("\"", "\\\"")
                .replace("\n", "\\n")
                .replace("\r", "\\r")
                .replace("\t", "\\t");
    }
}
