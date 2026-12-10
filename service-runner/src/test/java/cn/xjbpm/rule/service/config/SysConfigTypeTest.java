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

import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * 纯校验逻辑：类型转换、边界与枚举，不依赖数据库
 */
class SysConfigTypeTest {

    @Test
    void intParsesAndChecksRange() {
        SysConfigKey key = key(SysConfigType.INT, BigDecimal.ONE, BigDecimal.TEN, null);
        assertEquals(5, SysConfigType.INT.parse(key, " 5 "));
        assertThrows(IllegalArgumentException.class, () -> SysConfigType.INT.parse(key, "0"));
        assertThrows(IllegalArgumentException.class, () -> SysConfigType.INT.parse(key, "11"));
        assertThrows(IllegalArgumentException.class, () -> SysConfigType.INT.parse(key, "abc"));
        assertThrows(IllegalArgumentException.class, () -> SysConfigType.INT.parse(key, "1.5"));
    }

    @Test
    void decimalChecksRange() {
        SysConfigKey key = key(SysConfigType.DECIMAL, BigDecimal.ZERO, BigDecimal.ONE, null);
        assertEquals(new BigDecimal("0.95"), SysConfigType.DECIMAL.parse(key, "0.95"));
        assertThrows(IllegalArgumentException.class, () -> SysConfigType.DECIMAL.parse(key, "1.01"));
        assertThrows(IllegalArgumentException.class, () -> SysConfigType.DECIMAL.parse(key, "-0.1"));
    }

    @Test
    void booleanAcceptsCommonForms() {
        SysConfigKey key = key(SysConfigType.BOOLEAN, null, null, null);
        assertEquals(Boolean.TRUE, SysConfigType.BOOLEAN.parse(key, "TRUE"));
        assertEquals(Boolean.TRUE, SysConfigType.BOOLEAN.parse(key, "1"));
        assertEquals(Boolean.FALSE, SysConfigType.BOOLEAN.parse(key, "off"));
        assertThrows(IllegalArgumentException.class, () -> SysConfigType.BOOLEAN.parse(key, "maybe"));
    }

    @Test
    void enumIsCaseInsensitiveAndCanonical() {
        SysConfigKey key = key(SysConfigType.ENUM, null, null,
                List.of("always", "after-failures", "off"));
        assertEquals("after-failures", SysConfigType.ENUM.parse(key, "AFTER-FAILURES"));
        assertThrows(IllegalArgumentException.class, () -> SysConfigType.ENUM.parse(key, "sometimes"));
    }

    @Test
    void csvTrimsDeduplicatesAndKeepsOrder() {
        SysConfigKey key = key(SysConfigType.CSV, null, null, null);
        assertEquals(List.of("b", "a", "c"), SysConfigType.CSV.parse(key, " b, a ,b,, c "));
    }

    @Test
    void normalizeConvertsBeanValues() {
        SysConfigKey intKey = key(SysConfigType.INT, null, null, null);
        assertEquals(3, SysConfigType.INT.normalize(intKey, 3));
        SysConfigKey decimalKey = key(SysConfigType.DECIMAL, null, null, null);
        assertEquals(new BigDecimal("0.95"), SysConfigType.DECIMAL.normalize(decimalKey, 0.95d));
        SysConfigKey csvKey = key(SysConfigType.CSV, null, null, null);
        assertEquals(List.of("x", "y"), SysConfigType.CSV.normalize(csvKey, List.of(" x ", "y", "x")));
    }

    private static SysConfigKey key(SysConfigType type, BigDecimal min, BigDecimal max, List<String> enumValues) {
        return SysConfigKey.builder()
                .key("test.key")
                .type(type)
                .group("test")
                .displayName("test")
                .description("test")
                .min(min)
                .max(max)
                .enumValues(enumValues)
                .reader(() -> null)
                .applier(value -> {
                })
                .build();
    }
}
