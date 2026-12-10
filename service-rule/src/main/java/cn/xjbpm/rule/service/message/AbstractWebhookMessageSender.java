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

import cn.xjbpm.rule.common.utils.LogMaskUtils;
import cn.xjbpm.rule.common.utils.http.RestTemplateFactory;
import cn.xjbpm.rule.common.utils.http.SsrfValidator;
import cn.xjbpm.rule.repository.entity.MessageChannelEntity;
import cn.xjbpm.rule.security.EgressPolicy;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.*;

import java.nio.charset.StandardCharsets;
import java.util.Map;

/**
 * Webhook 消息发送基类 - 封装通用 HTTP POST 逻辑
 *
 * @author 黄川 huchuc@vip.qq.com
 */
@Slf4j
public abstract class AbstractWebhookMessageSender implements MessageSenderStrategy {

    protected static final ObjectMapper OBJECT_MAPPER = new ObjectMapper();

    /**
     * 字段注入而非构造器：10 个子类都是无参 @Component，避免逐个改构造器。
     * 单测不启动 Spring 容器时为 null，退回 SsrfValidator 的静态配置
     */
    @Autowired(required = false)
    private EgressPolicy egressPolicy;

    @Override
    public MessageSendResult send(MessageChannelEntity channel, String content, String msgType, String title) {
        try {
            Object payload = buildPayload(channel, content, msgType, title);
            String url = buildUrl(channel);
            checkEgress(url);
            HttpHeaders headers = buildHeaders(channel);

            String jsonBody;
            if (payload instanceof String s) {
                jsonBody = s;
            } else {
                jsonBody = OBJECT_MAPPER.writeValueAsString(payload);
            }

            HttpEntity<String> entity = new HttpEntity<>(jsonBody, headers);
            log.info("发送消息: channel={}, type={}, url={}", channel.getName(), channel.getType(), LogMaskUtils.maskUrl(url));
            log.debug("消息内容长度: {}", jsonBody.length());

            ResponseEntity<String> response = RestTemplateFactory.getRestTemplate()
                    .exchange(url, HttpMethod.POST, entity, String.class);
            String responseBody = response.getBody();
            boolean httpOk = response.getStatusCode().is2xxSuccessful();
            if (!httpOk) {
                return new MessageSendResult(false, responseBody, "HTTP " + response.getStatusCode());
            }
            return parseResult(channel, responseBody);
        } catch (Exception e) {
            log.error("消息发送失败: channel={}", channel.getName(), e);
            return new MessageSendResult(false, null, e.getMessage());
        }
    }

    /**
     * 出站校验统一走 EgressPolicy（allow-private-networks / allowed-hosts）；
     * 没有 Spring 容器时退回静态配置，语义与 EgressPolicy.apply 一致
     */
    private void checkEgress(String url) {
        if (egressPolicy != null) {
            egressPolicy.check(url);
        } else {
            SsrfValidator.validate(url);
        }
    }

    /**
     * 构建目标平台的 JSON payload
     */
    protected abstract Object buildPayload(MessageChannelEntity channel, String content, String msgType, String title);

    /**
     * 构建请求 URL（子类可覆写以添加签名参数等）
     */
    protected String buildUrl(MessageChannelEntity channel) {
        return channel.getWebhookUrl();
    }

    /**
     * 构建请求头（子类可覆写以添加自定义 header）
     */
    protected HttpHeaders buildHeaders(MessageChannelEntity channel) {
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        headers.setAcceptCharset(java.util.List.of(StandardCharsets.UTF_8));
        return headers;
    }

    protected Map<String, Object> textPayload(String content) {
        return Map.of("content", content);
    }

    /**
     * 解析响应体判断业务是否成功（子类可覆写）
     */
    protected MessageSendResult parseResult(MessageChannelEntity channel, String responseBody) {
        return new MessageSendResult(true, responseBody, null);
    }
}
