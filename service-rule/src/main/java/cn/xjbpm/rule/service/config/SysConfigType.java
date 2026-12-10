/**
 * Copyright 2025 threefish.
 * <p>
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 * <p>
 * http://www.apache.org/licenses/LICENSE-2.0
 */
package cn.xjbpm.rule.service.config;

import java.math.BigDecimal;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * 配置值类型：负责字符串与运行时值之间的转换、边界与枚举校验。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
public enum SysConfigType {

    STRING,
    INT,
    LONG,
    BOOLEAN,
    ENUM,
    CSV,
    DECIMAL;

    /**
     * 解析页面/数据库中的原始字符串；失败抛出 {@link IllegalArgumentException}，
     * 消息面向管理员，不包含内部异常细节
     */
    public Object parse(SysConfigKey key, String raw) {
        if (raw == null) {
            throw new IllegalArgumentException("配置值不能为空");
        }
        String value = raw.trim();
        if (value.isEmpty()) {
            throw new IllegalArgumentException("配置值不能为空");
        }
        return switch (this) {
            case STRING -> value;
            case INT -> {
                int parsed;
                try {
                    parsed = Integer.parseInt(value);
                } catch (NumberFormatException e) {
                    throw new IllegalArgumentException("必须是整数");
                }
                checkRange(key, BigDecimal.valueOf(parsed));
                yield parsed;
            }
            case LONG -> {
                long parsed;
                try {
                    parsed = Long.parseLong(value);
                } catch (NumberFormatException e) {
                    throw new IllegalArgumentException("必须是整数");
                }
                checkRange(key, BigDecimal.valueOf(parsed));
                yield parsed;
            }
            case DECIMAL -> {
                BigDecimal parsed;
                try {
                    parsed = new BigDecimal(value);
                } catch (NumberFormatException e) {
                    throw new IllegalArgumentException("必须是数字");
                }
                checkRange(key, parsed);
                yield parsed;
            }
            case BOOLEAN -> parseBoolean(value);
            case ENUM -> parseEnum(key, value);
            case CSV -> parseCsv(value);
        };
    }

    /**
     * 把属性 bean 上的当前值归一化为快照中的标准类型（用于采集 baseline）
     */
    public Object normalize(SysConfigKey key, Object value) {
        if (value == null) {
            throw new IllegalArgumentException("默认值不能为空");
        }
        return switch (this) {
            case STRING, ENUM -> String.valueOf(value);
            case INT -> {
                if (value instanceof Number number) {
                    yield number.intValue();
                }
                throw new IllegalArgumentException("默认值不是整数");
            }
            case LONG -> {
                if (value instanceof Number number) {
                    yield number.longValue();
                }
                throw new IllegalArgumentException("默认值不是整数");
            }
            case DECIMAL -> value instanceof BigDecimal decimal
                    ? decimal
                    : new BigDecimal(String.valueOf(value));
            case BOOLEAN -> {
                if (value instanceof Boolean bool) {
                    yield bool;
                }
                throw new IllegalArgumentException("默认值不是布尔值");
            }
            case CSV -> {
                if (value instanceof Collection<?> collection) {
                    yield normalizeCsv(collection);
                }
                throw new IllegalArgumentException("默认值不是列表");
            }
        };
    }

    /**
     * 页面回显使用；CSV 用逗号连接，DECIMAL 去掉科学计数法
     */
    public String format(Object value) {
        if (value == null) {
            return null;
        }
        return switch (this) {
            case CSV -> String.join(",", asStringList(value));
            case DECIMAL -> ((BigDecimal) value).toPlainString();
            default -> String.valueOf(value);
        };
    }

    @SuppressWarnings("unchecked")
    private static List<String> asStringList(Object value) {
        return (List<String>) value;
    }

    private static void checkRange(SysConfigKey key, BigDecimal value) {
        if (key.getMin() != null && value.compareTo(key.getMin()) < 0) {
            throw new IllegalArgumentException("不能小于 " + key.getMin().stripTrailingZeros().toPlainString());
        }
        if (key.getMax() != null && value.compareTo(key.getMax()) > 0) {
            throw new IllegalArgumentException("不能大于 " + key.getMax().stripTrailingZeros().toPlainString());
        }
    }

    private static Boolean parseBoolean(String value) {
        String normalized = value.toLowerCase(Locale.ROOT);
        return switch (normalized) {
            case "true", "1", "yes", "on" -> Boolean.TRUE;
            case "false", "0", "no", "off" -> Boolean.FALSE;
            default -> throw new IllegalArgumentException("必须是 true 或 false");
        };
    }

    /**
     * 枚举值大小写不敏感，但落库时写回注册表中的规范写法，避免出现两份大小写不同的值
     */
    private static String parseEnum(SysConfigKey key, String value) {
        List<String> allowed = key.getEnumValues();
        if (allowed == null || allowed.isEmpty()) {
            return value;
        }
        for (String candidate : allowed) {
            if (candidate.equalsIgnoreCase(value)) {
                return candidate;
            }
        }
        throw new IllegalArgumentException("可选值: " + String.join(", ", allowed));
    }

    private static List<String> parseCsv(String value) {
        Set<String> values = new LinkedHashSet<>();
        for (String item : value.split(",")) {
            String trimmed = item.trim();
            if (!trimmed.isEmpty()) {
                values.add(trimmed);
            }
        }
        return List.copyOf(values);
    }

    private static List<String> normalizeCsv(Collection<?> collection) {
        Set<String> values = new LinkedHashSet<>();
        for (Object item : collection) {
            if (item == null) {
                continue;
            }
            String trimmed = String.valueOf(item).trim();
            if (!trimmed.isEmpty()) {
                values.add(trimmed);
            }
        }
        return List.copyOf(values);
    }
}
