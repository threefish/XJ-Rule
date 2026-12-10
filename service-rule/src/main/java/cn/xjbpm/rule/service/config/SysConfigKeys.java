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
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.Supplier;

/**
 * 可热改配置键的构造工厂。
 * <p>
 * 供注册表与各模块的 {@link SysConfigContributor} 共用，避免每处重复拼 builder。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
public final class SysConfigKeys {

    private SysConfigKeys() {
    }

    public static SysConfigKey intKey(String key, String group, String displayName, String description,
                                      Integer min, Integer max,
                                      Supplier<Object> reader, Consumer<Object> applier) {
        return SysConfigKey.builder()
                .key(key)
                .type(SysConfigType.INT)
                .group(group)
                .displayName(displayName)
                .description(description)
                .min(min == null ? null : BigDecimal.valueOf(min))
                .max(max == null ? null : BigDecimal.valueOf(max))
                .reader(reader)
                .applier(applier)
                .build();
    }

    public static SysConfigKey longKey(String key, String group, String displayName, String description,
                                       Long min, Long max,
                                       Supplier<Object> reader, Consumer<Object> applier) {
        return SysConfigKey.builder()
                .key(key)
                .type(SysConfigType.LONG)
                .group(group)
                .displayName(displayName)
                .description(description)
                .min(min == null ? null : BigDecimal.valueOf(min))
                .max(max == null ? null : BigDecimal.valueOf(max))
                .reader(reader)
                .applier(applier)
                .build();
    }

    public static SysConfigKey stringKey(String key, String group, String displayName, String description,
                                         Supplier<Object> reader, Consumer<Object> applier) {
        return stringKey(key, group, displayName, description, null, reader, applier);
    }

    public static SysConfigKey stringKey(String key, String group, String displayName, String description,
                                         Supplier<List<SysConfigOption>> options,
                                         Supplier<Object> reader, Consumer<Object> applier) {
        return SysConfigKey.builder()
                .key(key)
                .type(SysConfigType.STRING)
                .group(group)
                .displayName(displayName)
                .description(description)
                .optionsSupplier(options)
                .reader(reader)
                .applier(applier)
                .build();
    }

    public static SysConfigKey csvKey(String key, String group, String displayName, String description,
                                      Supplier<Object> reader, Consumer<Object> applier) {
        return csvKey(key, group, displayName, description, null, reader, applier);
    }

    public static SysConfigKey csvKey(String key, String group, String displayName, String description,
                                      Supplier<List<SysConfigOption>> options,
                                      Supplier<Object> reader, Consumer<Object> applier) {
        return SysConfigKey.builder()
                .key(key)
                .type(SysConfigType.CSV)
                .group(group)
                .displayName(displayName)
                .description(description)
                .optionsSupplier(options)
                .reader(reader)
                .applier(applier)
                .build();
    }

    @SuppressWarnings("unchecked")
    public static Consumer<Object> csvApplier(Consumer<List<String>> setter) {
        return value -> setter.accept((List<String>) value);
    }

    @SuppressWarnings("unchecked")
    public static Consumer<Object> csvSetApplier(Consumer<Set<String>> setter) {
        return value -> setter.accept(new LinkedHashSet<>((List<String>) value));
    }

    public static SysConfigKey decimalKey(String key, String group, String displayName, String description,
                                          BigDecimal min, BigDecimal max,
                                          Supplier<Object> reader, Consumer<Object> applier) {
        return SysConfigKey.builder()
                .key(key)
                .type(SysConfigType.DECIMAL)
                .group(group)
                .displayName(displayName)
                .description(description)
                .min(min)
                .max(max)
                .reader(reader)
                .applier(applier)
                .build();
    }

    public static SysConfigKey booleanKey(String key, String group, String displayName, String description,
                                          Supplier<Object> reader, Consumer<Object> applier) {
        return SysConfigKey.builder()
                .key(key)
                .type(SysConfigType.BOOLEAN)
                .group(group)
                .displayName(displayName)
                .description(description)
                .reader(reader)
                .applier(applier)
                .build();
    }

    public static SysConfigKey enumKey(String key, String group, String displayName, String description,
                                       List<String> allowedValues,
                                       Supplier<Object> reader, Consumer<Object> applier) {
        return enumKey(key, group, displayName, description, allowedValues, null, reader, applier);
    }

    public static SysConfigKey enumKey(String key, String group, String displayName, String description,
                                       List<String> allowedValues,
                                       Supplier<List<SysConfigOption>> options,
                                       Supplier<Object> reader, Consumer<Object> applier) {
        return SysConfigKey.builder()
                .key(key)
                .type(SysConfigType.ENUM)
                .group(group)
                .displayName(displayName)
                .description(description)
                .enumValues(List.copyOf(allowedValues))
                .optionsSupplier(options)
                .reader(reader)
                .applier(applier)
                .build();
    }
}
