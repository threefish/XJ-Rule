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

import java.util.ArrayList;
import java.util.List;

/**
 * 跨域配置。
 * <p>
 * 只允许精确列出的前端源携带凭证访问；留空表示禁止任何跨域请求（同源访问不受影响）。
 * 不允许使用通配符：管理端接口返回业务数据，通配符 + credentials 等于向任意站点开放登录态。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
@Data
@Component
@ConfigurationProperties(prefix = "rule.cors")
public class CorsProperties {

    /**
     * 允许携带凭证访问的前端源，例如 http://127.0.0.1:3000
     */
    private List<String> allowedOrigins = new ArrayList<>(List.of(
            "http://127.0.0.1:3000",
            "http://localhost:3000"));
}
