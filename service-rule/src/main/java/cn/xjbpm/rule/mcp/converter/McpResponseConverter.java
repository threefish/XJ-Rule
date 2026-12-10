/**
 * Copyright 2025 threefish.
 * <p>
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 * <p>
 * http://www.apache.org/licenses/LICENSE-2.0
 */
package cn.xjbpm.rule.mcp.converter;

import cn.xjbpm.rule.common.utils.JsonUtils;
import cn.xjbpm.rule.mcp.config.McpAccessDeniedException;
import io.modelcontextprotocol.spec.McpSchema;
import lombok.extern.slf4j.Slf4j;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;

/**
 * MCP 响应数据转换器
 * <p>
 * 负责将业务对象转换为 MCP 协议的 CallToolResult，
 * 同时处理敏感数据脱敏和大数据截断。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
@Slf4j
public class McpResponseConverter {

    private McpResponseConverter() {
    }

    /**
     * 将业务对象转换为成功的 MCP CallToolResult
     * <p>
     * 同时返回 content（JSON 文本）和 structuredContent（结构化数据），
     * 以兼容不同 MCP 客户端的解析方式。
     */
    public static McpSchema.CallToolResult success(Object data) {
        String json = JsonUtils.obj2Json(data);
        Object structured = toStructuredContent(data);
        return new McpSchema.CallToolResult(
                List.of(new McpSchema.TextContent(json)),
                false,
                structured,
                Map.of()
        );
    }

    /**
     * 将纯文本消息转换为成功的 MCP CallToolResult
     */
    public static McpSchema.CallToolResult successText(String message) {
        Map<String, Object> structured = Map.of("message", message);
        return new McpSchema.CallToolResult(
                List.of(new McpSchema.TextContent(message)),
                false,
                structured,
                Map.of()
        );
    }

    /**
     * 将错误信息转换为失败的 MCP CallToolResult
     */
    public static McpSchema.CallToolResult error(String message) {
        log.warn("MCP Tool 执行失败: {}", message);
        return new McpSchema.CallToolResult(
                List.of(new McpSchema.TextContent("错误: " + message)),
                true
        );
    }

    /**
     * 将异常转换为失败的 MCP CallToolResult（脱敏处理）
     */
    public static McpSchema.CallToolResult error(Throwable e) {
        if (e instanceof McpAccessDeniedException) {
            return error(e.getMessage());
        }
        log.error("MCP Tool 执行异常", e);
        return new McpSchema.CallToolResult(
                List.of(new McpSchema.TextContent("执行异常: " + e.getMessage())),
                true
        );
    }

    /**
     * 从请求参数中安全获取字符串值
     */
    public static String getStringParam(Map<String, Object> args, String key) {
        Object val = args.get(key);
        return val != null ? val.toString() : null;
    }

    /**
     * 从请求参数中安全获取 Long 值
     */
    public static Long getLongParam(Map<String, Object> args, String key) {
        Object val = args.get(key);
        if (val == null) {
            return null;
        }
        if (val instanceof Number num) {
            return num.longValue();
        }
        try {
            return Long.parseLong(val.toString());
        } catch (NumberFormatException e) {
            return null;
        }
    }

    /**
     * 从请求参数中安全获取 Long 列表：兼容数组、单值与逗号分隔字符串，去空去重
     */
    public static List<Long> getLongListParam(Map<String, Object> args, String key) {
        Object val = args.get(key);
        if (val == null) {
            return List.of();
        }
        List<Object> raw = new ArrayList<>();
        if (val instanceof Collection<?> collection) {
            raw.addAll(collection);
        } else if (val instanceof String text) {
            for (String part : text.split(",")) {
                if (!part.isBlank()) {
                    raw.add(part.trim());
                }
            }
        } else {
            raw.add(val);
        }

        LinkedHashSet<Long> result = new LinkedHashSet<>();
        for (Object item : raw) {
            Long parsed = toLong(item);
            if (parsed != null) {
                result.add(parsed);
            }
        }
        return new ArrayList<>(result);
    }

    private static Long toLong(Object value) {
        if (value instanceof Number number) {
            return number.longValue();
        }
        try {
            return Long.parseLong(value.toString().trim());
        } catch (Exception e) {
            return null;
        }
    }

    /**
     * 从请求参数中安全获取 Integer 值
     */
    public static Integer getIntParam(Map<String, Object> args, String key, int defaultValue) {
        Object val = args.get(key);
        if (val == null) {
            return defaultValue;
        }
        if (val instanceof Number num) {
            return num.intValue();
        }
        try {
            return Integer.parseInt(val.toString());
        } catch (NumberFormatException e) {
            return defaultValue;
        }
    }

    /**
     * 从请求参数中安全获取 Boolean 值
     */
    public static boolean getBoolParam(Map<String, Object> args, String key, boolean defaultValue) {
        Object val = args.get(key);
        if (val == null) {
            return defaultValue;
        }
        if (val instanceof Boolean b) {
            return b;
        }
        return Boolean.parseBoolean(val.toString());
    }

    /**
     * 截断过长的字符串
     */
    public static String truncate(String text, int maxLength) {
        if (text == null || text.length() <= maxLength) {
            return text;
        }
        return text.substring(0, maxLength) + "... (已截断，总长度: " + text.length() + ")";
    }

    /**
     * 将业务数据转换为适合作为 structuredContent 的对象
     * <p>
     * MCP 协议要求 structuredContent 为 JSON Object（Map）类型。
     */
    private static Object toStructuredContent(Object data) {
        if (data instanceof Map<?, ?>) {
            return data;
        }
        if (data instanceof java.util.Collection<?> list) {
            return Map.of("items", list);
        }
        return Map.of("result", data != null ? data : Map.of());
    }
}
