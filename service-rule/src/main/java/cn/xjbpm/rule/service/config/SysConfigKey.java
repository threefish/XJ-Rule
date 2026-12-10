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

import lombok.Builder;
import lombok.Getter;
import lombok.Setter;

import java.math.BigDecimal;
import java.util.List;
import java.util.function.Consumer;
import java.util.function.Supplier;

/**
 * 一个可热改配置键的完整定义。
 * <p>
 * {@code reader} 取属性 bean 的当前值（启动时作为 baseline），{@code applier} 把生效值写回 bean。
 * 只有“每次调用时读取”的字段才允许注册，构建期冻结项不得放入配置表。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
@Getter
@Builder
public class SysConfigKey {

    private final String key;

    private final SysConfigType type;

    private final String group;

    private final String displayName;

    private final String description;

    private final BigDecimal min;

    private final BigDecimal max;

    private final List<String> enumValues;

    /**
     * 下拉候选值；为空表示该键按文本输入渲染。每次请求现算，避免模型/时区变化后需要重启。
     */
    private final Supplier<List<SysConfigOption>> optionsSupplier;

    private final Supplier<Object> reader;

    private final Consumer<Object> applier;

    @Builder.Default
    private final boolean editable = true;

    @Builder.Default
    private final boolean restartRequired = false;

    /**
     * 页面展示顺序；由注册表按注册顺序赋值，不属于调用方关心的字段
     */
    @Setter
    private int sortOrder;
}
