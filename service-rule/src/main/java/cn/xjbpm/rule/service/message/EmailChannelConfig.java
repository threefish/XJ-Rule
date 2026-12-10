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

import cn.xjbpm.rule.engine.runtime.model.credentials.EmailCredential;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.mail.internet.AddressException;
import jakarta.mail.internet.InternetAddress;

import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;

/**
 * 邮件通道的 SMTP 配置（存于通道 extraConfig），密码单独存加密字段
 *
 * @author 黄川 huchuc@vip.qq.com
 */
public record EmailChannelConfig(String host, int port, String username, String from,
                                 String fromName, boolean useSSL, String to, String cc, String bcc) {

    private static final ObjectMapper OBJECT_MAPPER = new ObjectMapper();
    private static final int DEFAULT_SSL_PORT = 465;
    private static final int DEFAULT_STARTTLS_PORT = 587;

    /**
     * 解析 extraConfig；配置缺失或格式错误时抛出 IllegalArgumentException
     */
    public static EmailChannelConfig parse(String extraConfig) {
        if (extraConfig == null || extraConfig.isBlank()) {
            throw new IllegalArgumentException("邮件通道必须配置 SMTP 信息");
        }
        JsonNode node;
        try {
            node = OBJECT_MAPPER.readTree(extraConfig);
        } catch (Exception e) {
            throw new IllegalArgumentException("SMTP 配置格式错误");
        }
        if (node == null || !node.isObject()) {
            throw new IllegalArgumentException("SMTP 配置格式错误");
        }

        boolean useSSL = !node.has("useSSL") || node.get("useSSL").asBoolean(true);
        int port = readPort(node.get("port"), useSSL);
        String username = text(node, "username");
        String from = text(node, "from");
        if (from.isBlank()) {
            from = username;
        }
        return new EmailChannelConfig(
                text(node, "host"),
                port,
                username,
                from,
                text(node, "fromName"),
                useSSL,
                normalizeAddresses(text(node, "to")),
                normalizeAddresses(text(node, "cc")),
                normalizeAddresses(text(node, "bcc")));
    }

    /**
     * 列表展示用：配置不合法时返回 null，不抛异常
     */
    public static EmailChannelConfig parseOrNull(String extraConfig) {
        try {
            return parse(extraConfig);
        } catch (Exception e) {
            return null;
        }
    }

    public void validate() {
        if (blank(host)) {
            throw new IllegalArgumentException("SMTP 服务器地址不能为空");
        }
        if (host.contains("/") || host.contains("://")) {
            throw new IllegalArgumentException("SMTP 服务器地址格式不正确（只需主机名，如 smtp.qq.com）");
        }
        if (port < 1 || port > 65535) {
            throw new IllegalArgumentException("SMTP 端口必须在 1-65535 之间");
        }
        if (blank(username)) {
            throw new IllegalArgumentException("SMTP 账号不能为空");
        }
        if (blank(from)) {
            throw new IllegalArgumentException("发件人地址不能为空");
        }
        if (blank(to)) {
            throw new IllegalArgumentException("收件人地址不能为空");
        }
        validateAddresses(from, "发件人");
        validateAddresses(to, "收件人");
        validateAddresses(cc, "抄送");
        validateAddresses(bcc, "密送");
    }

    /**
     * 单次发送时覆盖默认收件人（如 AI 在对话中指定）；留空表示沿用通道配置
     */
    public EmailChannelConfig withRecipients(String recipients) {
        if (blank(recipients)) {
            return this;
        }
        String normalized = normalizeAddresses(recipients);
        validateAddresses(normalized, "收件人");
        return new EmailChannelConfig(host, port, username, from, fromName, useSSL, normalized, cc, bcc);
    }

    public EmailCredential toCredential(String password) {        EmailCredential credential = new EmailCredential();
        credential.setHost(host);
        credential.setPort(port);
        credential.setUsername(username);
        credential.setPassword(password);
        credential.setFrom(from);
        credential.setFromName(fromName);
        return credential;
    }

    /**
     * 归一化后写回 extraConfig，保证默认值、去空格和分隔符统一
     */
    public String toJson() {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("host", host);
        map.put("port", port);
        map.put("username", username);
        map.put("from", from);
        map.put("fromName", fromName);
        map.put("useSSL", useSSL);
        map.put("to", to);
        map.put("cc", cc);
        map.put("bcc", bcc);
        try {
            return OBJECT_MAPPER.writeValueAsString(map);
        } catch (Exception e) {
            throw new IllegalArgumentException("SMTP 配置序列化失败");
        }
    }

    public String target() {
        return host + ":" + port;
    }

    private static int readPort(JsonNode portNode, boolean useSSL) {
        if (portNode == null || portNode.isNull()) {
            return useSSL ? DEFAULT_SSL_PORT : DEFAULT_STARTTLS_PORT;
        }
        int port;
        if (portNode.isNumber()) {
            port = portNode.asInt();
        } else {
            try {
                port = Integer.parseInt(portNode.asText().trim());
            } catch (NumberFormatException e) {
                throw new IllegalArgumentException("SMTP 端口必须在 1-65535 之间");
            }
        }
        if (port < 1 || port > 65535) {
            throw new IllegalArgumentException("SMTP 端口必须在 1-65535 之间");
        }
        return port;
    }

    private static String text(JsonNode node, String key) {
        JsonNode value = node.get(key);
        return value == null || value.isNull() ? "" : value.asText("").trim();
    }

    private static String normalizeAddresses(String addresses) {
        Set<String> result = new LinkedHashSet<>();
        for (String address : splitAddresses(addresses)) {
            result.add(address);
        }
        return String.join(",", result);
    }

    private static void validateAddresses(String addresses, String label) {
        for (String address : splitAddresses(addresses)) {
            if (address.contains("\r") || address.contains("\n")) {
                throw new IllegalArgumentException("邮箱地址格式不正确: " + address);
            }
            try {
                InternetAddress internetAddress = new InternetAddress(address, true);
                internetAddress.validate();
            } catch (AddressException e) {
                throw new IllegalArgumentException("邮箱地址格式不正确: " + address);
            }
        }
    }

    private static String[] splitAddresses(String addresses) {
        if (blank(addresses)) {
            return new String[0];
        }
        return java.util.Arrays.stream(addresses.split("[,;，；\\s]+"))
                .map(String::trim)
                .filter(address -> !address.isEmpty())
                .toArray(String[]::new);
    }

    private static boolean blank(String value) {
        return value == null || value.isBlank();
    }
}
