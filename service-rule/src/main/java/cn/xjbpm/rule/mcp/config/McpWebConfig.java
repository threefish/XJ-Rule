/**
 * Copyright 2025 threefish.
 * <p>
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 * <p>
 * http://www.apache.org/licenses/LICENSE-2.0
 */
package cn.xjbpm.rule.mcp.config;

import cn.xjbpm.rule.constant.ConfigKeys;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

/**
 * MCP 认证拦截器注册
 * <p>
 * 将 {@link McpAuthInterceptor} 注册到 MCP 端点路径（{@code /mcp/**}、{@code /sse/**}）。
 * 仅在 MCP 功能启用时生效。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
@Configuration
@RequiredArgsConstructor
@ConditionalOnProperty(prefix = ConfigKeys.MCP_PREFIX, name = "enabled", havingValue = "true", matchIfMissing = true)
public class McpWebConfig implements WebMvcConfigurer {

    private final McpAuthInterceptor mcpAuthInterceptor;

    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        registry.addInterceptor(mcpAuthInterceptor)
                .addPathPatterns("/mcp/**", "/sse/**");
    }
}
