/**
 * Copyright 2025 threefish.
 * <p>
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 * <p>
 * http://www.apache.org/licenses/LICENSE-2.0
 */
package cn.xjbpm.rule.engine.runtime.trace;

import cn.xjbpm.rule.common.utils.JsonUtils;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * 调试 trace 脱敏：凭据类字段掩码，凭据管理器注入的字段直接剔除。
 * <p>
 * trace 会落库并在页面展示，任何可能承载密钥的字段都不能以明文出现。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
public final class TraceRedactor {

    public static final String MASK = "******";

    /**
     * 命中任意子串即掩码，覆盖 authorization / x-api-key / access_token / client_secret 等常见命名
     */
    private static final List<String> SENSITIVE_KEYWORDS = List.of(
            "authorization", "cookie", "token", "api-key", "api_key", "apikey",
            "secret", "password", "passwd", "credential", "private-key", "privatekey", "signature");

    private TraceRedactor() {
    }

    /**
     * @param injectedKeys 由凭据管理器注入的键，直接从 trace 中移除而不是掩码
     */
    public static Map<String, String> header(Map<String, String> headers, Collection<String> injectedKeys) {
        return sanitize(headers, injectedKeys);
    }

    /**
     * @param injectedKeys 由凭据管理器注入的键，直接从 trace 中移除
     */
    public static Map<String, String> params(Map<String, String> params, Collection<String> injectedKeys) {
        return sanitize(params, injectedKeys);
    }

    public static String body(String body) {
        if (body == null || body.isBlank()) {
            return body;
        }
        String trimmed = body.trim();
        if (trimmed.startsWith("{") || trimmed.startsWith("[")) {
            try {
                Object parsed = JsonUtils.json2Obj(trimmed, Object.class);
                return JsonUtils.obj2Json(redactValue(parsed));
            } catch (RuntimeException ignored) {
                // 非法 JSON 走下面的非结构化兜底
            }
        }
        if (looksLikeForm(trimmed)) {
            return redactForm(trimmed);
        }
        // 无法可靠识别字段边界时宁可整段隐藏，也不能让密钥以明文落 trace
        return containsSensitiveKeyword(trimmed) ? MASK : body;
    }

    private static Map<String, String> sanitize(Map<String, String> source, Collection<String> injectedKeys) {
        if (source == null || source.isEmpty()) {
            return Map.of();
        }
        Set<String> excluded = injectedKeys == null ? Set.of() : injectedKeys.stream()
                .filter(key -> key != null && !key.isBlank())
                .map(key -> key.toLowerCase(Locale.ROOT))
                .collect(java.util.stream.Collectors.toSet());
        Map<String, String> result = new LinkedHashMap<>();
        source.forEach((key, value) -> {
            if (key == null || excluded.contains(key.toLowerCase(Locale.ROOT))) {
                return;
            }
            result.put(key, isSensitive(key) ? MASK : value);
        });
        return result;
    }

    private static Object redactValue(Object value) {
        if (value instanceof Map<?, ?> map) {
            Map<String, Object> result = new LinkedHashMap<>();
            map.forEach((key, item) -> {
                String name = String.valueOf(key);
                result.put(name, isSensitive(name) ? MASK : redactValue(item));
            });
            return result;
        }
        if (value instanceof List<?> list) {
            List<Object> result = new ArrayList<>(list.size());
            list.forEach(item -> result.add(redactValue(item)));
            return result;
        }
        return value;
    }

    private static boolean looksLikeForm(String body) {
        return body.contains("=") && !body.contains("\n") && !body.contains(" ");
    }

    private static String redactForm(String body) {
        String[] pairs = body.split("&");
        StringBuilder sb = new StringBuilder();
        for (String pair : pairs) {
            if (!sb.isEmpty()) {
                sb.append('&');
            }
            int idx = pair.indexOf('=');
            if (idx <= 0) {
                sb.append(pair);
                continue;
            }
            String key = pair.substring(0, idx);
            sb.append(key).append('=').append(isSensitive(key) ? MASK : pair.substring(idx + 1));
        }
        return sb.toString();
    }

    private static boolean containsSensitiveKeyword(String text) {
        String lower = text.toLowerCase(Locale.ROOT);
        for (String keyword : SENSITIVE_KEYWORDS) {
            if (lower.contains(keyword)) {
                return true;
            }
        }
        return false;
    }

    private static boolean isSensitive(String key) {
        if (key == null) {
            return false;
        }
        String lower = key.toLowerCase(Locale.ROOT);
        for (String keyword : SENSITIVE_KEYWORDS) {
            if (lower.contains(keyword)) {
                return true;
            }
        }
        return false;
    }
}
