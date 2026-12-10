/**
 * Copyright 2025 threefish.
 * <p>
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 * <p>
 * http://www.apache.org/licenses/LICENSE-2.0
 */
package cn.xjbpm.rule.service.tool;

import cn.xjbpm.rule.common.utils.JsonUtils;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * wait_for 的入参与授权指纹。
 * <p>
 * 授权按 {@code 工具名 + 规范化参数} 的哈希绑定：等待期间反复探测的是同一组参数，
 * 用户确认一次即可；参数若变化，指纹不匹配，必须重新审批。
 */
public record WaitForTool(
        String probeTool,
        Map<String, Object> probeArgs,
        ProbeCondition.Condition until,
        ProbeCondition.Condition failIf,
        int intervalSeconds,
        int maxWaitSeconds,
        int requestedMaxWaitSeconds,
        Integer expectedSeconds,
        String reason,
        String argsJson,
        String argsHash) {

    public static final int MIN_INTERVAL_SECONDS = 5;
    public static final int MAX_INTERVAL_SECONDS = 60;
    public static final int DEFAULT_INTERVAL_SECONDS = 10;
    public static final int MIN_MAX_WAIT_SECONDS = 5;
    public static final int MIN_EXPECTED_SECONDS = 5;
    public static final int MAX_EXPECTED_SECONDS = 86_400;

    private static final String PROBE_EXAMPLE = "正确写法：{\"tool\":\"plugin_jenkins_query\","
            + "\"arguments\":{\"action\":\"build_detail\",\"buildNumber\":1657},"
            + "\"until\":{\"path\":\"$.result\",\"op\":\"exists\"}}";

    /**
     * @param raw              模型传入的 wait_for 参数
     * @param maxInlineSeconds 服务端允许的单次内联等待上限
     */
    public static WaitForTool parse(Map<String, Object> raw, int maxInlineSeconds) {
        return parse(raw, maxInlineSeconds, DEFAULT_INTERVAL_SECONDS);
    }

    public static WaitForTool parse(Map<String, Object> raw, int maxInlineSeconds, int defaultIntervalSeconds) {
        if (raw == null) {
            throw new IllegalArgumentException("wait_for 参数不能为空");
        }
        Object toolValue = raw.get("tool");
        Object argumentsValue = raw.get("arguments");
        // 旧版把工具名和入参包在 probe 里，历史消息可能沿用，仍然接受
        if (toolValue == null && raw.get("probe") instanceof Map<?, ?> legacyProbe) {
            toolValue = legacyProbe.get("tool");
            argumentsValue = argumentsValue == null ? legacyProbe.get("arguments") : argumentsValue;
        }
        String probeTool = toolValue == null ? "" : String.valueOf(toolValue).trim();
        if (probeTool.isEmpty()) {
            throw new IllegalArgumentException("tool 不能为空：要轮询的工具名直接放在 tool，"
                    + "该工具的全部入参放在 arguments 里。" + PROBE_EXAMPLE);
        }
        Map<String, Object> probeArgs = toStringMap(argumentsValue);
        ProbeCondition.Condition until = ProbeCondition.parse(raw.get("until"));
        ProbeCondition.Condition failIf = raw.get("failIf") == null
                ? null : ProbeCondition.parse(raw.get("failIf"));

        int interval = clamp(intValue(raw.get("intervalSeconds"), defaultIntervalSeconds),
                MIN_INTERVAL_SECONDS, MAX_INTERVAL_SECONDS);
        int requestedMaxWait = intValue(raw.get("maxWaitSeconds"), maxInlineSeconds);
        int maxWait = clamp(requestedMaxWait, MIN_MAX_WAIT_SECONDS, Math.max(MIN_MAX_WAIT_SECONDS, maxInlineSeconds));
        int expected = intValue(raw.get("expectedSeconds"), 0);
        Integer expectedSeconds = expected <= 0 ? null
                : clamp(expected, MIN_EXPECTED_SECONDS, MAX_EXPECTED_SECONDS);
        String reason = truncate(text(raw.get("reason"), "等待任务完成"), 200);

        String argsJson = canonicalJson(probeArgs);
        String hash = sha256(probeTool + "\n" + argsJson);
        return new WaitForTool(probeTool, probeArgs, until, failIf, interval, maxWait, requestedMaxWait,
                expectedSeconds, reason, argsJson, hash);
    }

    public boolean approvedFor(String tool, Map<String, Object> args) {
        if (tool == null || !tool.equals(probeTool)) {
            return false;
        }
        return fingerprint(tool, args).equals(argsHash);
    }

    /**
     * 工具名 + 规范化参数的 SHA-256 指纹；服务端探测前用它校验授权仍然对应同一组参数。
     */
    public static String fingerprint(String tool, Map<String, Object> args) {
        return sha256(tool + "\n" + canonicalJson(args));
    }

    /**
     * 排序键后的稳定 JSON，保证同一组参数每次得到同一指纹。
     */
    static String canonicalJson(Object value) {
        return JsonUtils.obj2Json(canonicalize(value));
    }

    private static Object canonicalize(Object value) {
        if (value instanceof Map<?, ?> map) {
            Map<String, Object> sorted = new TreeMap<>();
            map.forEach((k, v) -> sorted.put(String.valueOf(k), canonicalize(v)));
            return new LinkedHashMap<>(sorted);
        }
        if (value instanceof Collection<?> collection) {
            List<Object> list = new ArrayList<>(collection.size());
            for (Object item : collection) {
                list.add(canonicalize(item));
            }
            return list;
        }
        return value;
    }

    private static String sha256(String text) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] bytes = digest.digest(text.getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder(bytes.length * 2);
            for (byte b : bytes) {
                sb.append(Character.forDigit((b >> 4) & 0xF, 16)).append(Character.forDigit(b & 0xF, 16));
            }
            return sb.toString();
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 不可用", e);
        }
    }

    /**
     * 部分模型会把嵌套对象序列化成 JSON 字符串，这里兼容解析，避免探针以空参数执行。
     */
    @SuppressWarnings("unchecked")
    private static Map<String, Object> toStringMap(Object raw) {
        Object value = raw;
        if (raw instanceof String text && !text.isBlank()) {
            try {
                value = JsonUtils.json2Obj(text, Map.class);
            } catch (RuntimeException e) {
                throw new IllegalArgumentException("arguments 必须是对象（或对象形式的 JSON 字符串）：" + text);
            }
        }
        if (value instanceof Map<?, ?> map) {
            Map<String, Object> result = new LinkedHashMap<>();
            map.forEach((k, v) -> result.put(String.valueOf(k), v));
            return result;
        }
        return new LinkedHashMap<>();
    }

    private static int intValue(Object raw, int fallback) {
        if (raw instanceof Number number) {
            return number.intValue();
        }
        if (raw instanceof String text) {
            try {
                return Integer.parseInt(text.trim());
            } catch (NumberFormatException ignored) {
                return fallback;
            }
        }
        return fallback;
    }

    private static int clamp(int value, int min, int max) {
        return Math.max(min, Math.min(max, value));
    }

    private static String text(Object raw, String fallback) {
        if (raw == null) {
            return fallback;
        }
        String value = String.valueOf(raw).trim();
        return value.isEmpty() ? fallback : value;
    }

    private static String truncate(String value, int max) {
        return value.length() <= max ? value : value.substring(0, max);
    }
}
