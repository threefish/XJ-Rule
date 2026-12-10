/**
 * Copyright 2025 threefish.
 * <p>
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 * <p>
 * http://www.apache.org/licenses/LICENSE-2.0
 */
package cn.xjbpm.rule.properties;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/**
 * 动态 URL 配置。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
@Data
@Component
@ConfigurationProperties(prefix = "rule.dynamic-url")
public class DynamicUrlProperties {

    /**
     * 是否允许创建完全公开（无认证）的动态 URL。
     * <p>
     * 默认 false：新建映射必须选择 BASIC / CUSTOM 并提供认证配置；
     * 存量未配置认证的映射也会在运行时被拒绝。
     */
    private boolean allowPublic = false;
}
