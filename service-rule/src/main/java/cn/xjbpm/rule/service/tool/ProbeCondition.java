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

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.util.Collection;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * wait_for 的探测条件求值。
 * <p>
 * 路径只支持 {@code $}、{@code $.a.b} 与 {@code $.items[0]}，转换成 JSON Pointer 后交给 Jackson，
 * 不接受通配、过滤表达式或递归下降，避免模型构造出不可控的求值。
 */
public final class ProbeCondition {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    public record Condition(String path, String op, Object value) {
    }

    private ProbeCondition() {
    }

    /**
     * @param raw 模型传入的 until / failIf 结构
     * @return 校验并补全默认值后的条件
     */
    public static Condition parse(Object raw) {
        if (!(raw instanceof Map<?, ?> map)) {
            throw new IllegalArgumentException("条件必须是对象，例如 {\"path\":\"$.building\",\"op\":\"eq\",\"value\":false}");
        }
        Object pathValue = map.get("path");
        String path = pathValue == null ? "$" : String.valueOf(pathValue).trim();
        Object opValue = map.get("op");
        String op = opValue == null ? "eq" : String.valueOf(opValue).trim();
        if (!isSupportedOp(op)) {
            throw new IllegalArgumentException("不支持的条件算子: " + op);
        }
        // 提前校验路径，避免等待期间才发现写错
        toPointer(path);
        return new Condition(path, op, map.get("value"));
    }

    /**
     * @param condition  已解析的条件
     * @param probeResult 工具返回的原始文本，优先按 JSON 解析，失败则按纯文本处理
     */
    public static boolean matches(Condition condition, String probeResult) {
        if (condition == null) {
            return false;
        }
        String text = probeResult == null ? "" : probeResult;
        JsonNode root = readTree(text);
        String pointer = toPointer(condition.path());
        JsonNode node = root == null ? null : root.at(pointer);
        boolean missing = node == null || node.isMissingNode() || node.isNull();

        return switch (condition.op()) {
            case "exists" -> !missing && (root != null || !text.isBlank());
            case "notExists" -> missing && (root != null || text.isBlank());
            default -> {
                if (missing) {
                    // 非 JSON 文本只能落在根路径上做文本匹配
                    if (root == null && pointer.isEmpty()) {
                        yield matchesText(condition, text);
                    }
                    // 字段缺失与显式 null 同义，仅 eq null 视为满足
                    if (condition.value() == null) {
                        yield "eq".equals(condition.op());
                    }
                    yield false;
                }
                yield compare(condition, node);
            }
        };
    }

    private static boolean matchesText(Condition condition, String text) {
        return switch (condition.op()) {
            case "contains" -> text.contains(String.valueOf(condition.value()));
            case "regex" -> Pattern.compile(String.valueOf(condition.value())).matcher(text).find();
            case "eq" -> text.equals(String.valueOf(condition.value()));
            case "ne" -> !text.equals(String.valueOf(condition.value()));
            default -> false;
        };
    }

    private static boolean compare(Condition condition, JsonNode node) {
        Object expected = condition.value();
        return switch (condition.op()) {
            case "eq" -> equalsValue(node, expected);
            case "ne" -> !equalsValue(node, expected);
            case "in" -> expected instanceof Collection<?> values
                    && values.stream().anyMatch(v -> equalsValue(node, v));
            case "notIn" -> !(expected instanceof Collection<?> values
                    && values.stream().anyMatch(v -> equalsValue(node, v)));
            case "contains" -> containsValue(node, expected);
            case "regex" -> Pattern.compile(String.valueOf(expected)).matcher(node.asText("")).find();
            case "lt" -> compareOrder(node, expected) < 0;
            case "lte" -> compareOrder(node, expected) <= 0;
            case "gt" -> compareOrder(node, expected) > 0;
            case "gte" -> compareOrder(node, expected) >= 0;
            default -> false;
        };
    }

    private static boolean equalsValue(JsonNode node, Object expected) {
        if (expected == null) {
            return node.isNull();
        }
        if (node.isBoolean()) {
            if (expected instanceof Boolean b) {
                return node.booleanValue() == b;
            }
            return String.valueOf(expected).equalsIgnoreCase(String.valueOf(node.booleanValue()));
        }
        if (node.isNumber()) {
            Double left = node.asDouble();
            Double right = toDouble(expected);
            return right != null && Double.compare(left, right) == 0;
        }
        if (node.isArray() || node.isObject()) {
            return node.equals(MAPPER.valueToTree(expected));
        }
        return node.asText("").equals(String.valueOf(expected));
    }

    private static boolean containsValue(JsonNode node, Object expected) {
        if (node.isArray()) {
            for (JsonNode item : node) {
                if (equalsValue(item, expected)) {
                    return true;
                }
            }
            return false;
        }
        return node.asText("").contains(String.valueOf(expected));
    }

    private static int compareOrder(JsonNode node, Object expected) {
        if (expected == null) {
            return 1;
        }
        Double left = toDouble(node.isNumber() ? node.numberValue() : node.asText(""));
        Double right = toDouble(expected);
        if (left != null && right != null) {
            return Double.compare(left, right);
        }
        return node.asText("").compareTo(String.valueOf(expected));
    }

    private static Double toDouble(Object value) {
        if (value instanceof Number n) {
            return n.doubleValue();
        }
        if (value instanceof String s) {
            try {
                return Double.parseDouble(s.trim());
            } catch (NumberFormatException e) {
                return null;
            }
        }
        return null;
    }

    static JsonNode readTree(String text) {
        if (text == null || text.isBlank()) {
            return null;
        }
        String trimmed = text.trim();
        if (!(trimmed.startsWith("{") || trimmed.startsWith("["))) {
            return null;
        }
        try {
            return MAPPER.readTree(trimmed);
        } catch (Exception e) {
            return null;
        }
    }

    /**
     * {@code $.a.b[0]} → {@code /a/b/0}，根路径返回空串。
     */
    static String toPointer(String path) {
        if (path == null || path.isBlank() || "$".equals(path.trim())) {
            return "";
        }
        String value = path.trim();
        if (!value.startsWith("$")) {
            throw new IllegalArgumentException("path 必须以 $ 开头: " + path);
        }
        StringBuilder pointer = new StringBuilder();
        int index = 1;
        while (index < value.length()) {
            char c = value.charAt(index);
            if (c == '.') {
                int end = index + 1;
                while (end < value.length() && value.charAt(end) != '.' && value.charAt(end) != '[') {
                    end++;
                }
                if (end == index + 1) {
                    throw new IllegalArgumentException("path 含空字段: " + path);
                }
                pointer.append('/').append(escapeField(value.substring(index + 1, end)));
                index = end;
            } else if (c == '[') {
                int end = value.indexOf(']', index);
                if (end < 0) {
                    throw new IllegalArgumentException("path 括号未闭合: " + path);
                }
                String subscript = value.substring(index + 1, end).trim();
                if (!subscript.matches("\\d+")) {
                    throw new IllegalArgumentException("只支持数字下标: " + path);
                }
                pointer.append('/').append(subscript);
                index = end + 1;
            } else {
                throw new IllegalArgumentException("path 语法错误: " + path);
            }
        }
        return pointer.toString();
    }

    private static String escapeField(String field) {
        return field.replace("~", "~0").replace("/", "~1");
    }

    private static boolean isSupportedOp(String op) {
        return switch (op) {
            case "eq", "ne", "in", "notIn", "contains", "regex",
                    "exists", "notExists", "lt", "lte", "gt", "gte" -> true;
            default -> false;
        };
    }
}
