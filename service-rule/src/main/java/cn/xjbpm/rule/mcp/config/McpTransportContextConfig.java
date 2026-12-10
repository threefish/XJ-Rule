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
import cn.xjbpm.rule.constant.HttpHeaders;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.modelcontextprotocol.common.McpTransportContext;
import io.modelcontextprotocol.json.jackson.JacksonMcpJsonMapper;
import io.modelcontextprotocol.server.transport.WebMvcSseServerTransportProvider;
import io.modelcontextprotocol.server.transport.WebMvcStreamableServerTransportProvider;
import org.springframework.ai.mcp.server.common.autoconfigure.properties.McpServerSseProperties;
import org.springframework.ai.mcp.server.common.autoconfigure.properties.McpServerStreamableHttpProperties;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.function.ServerRequest;

import java.util.Map;

/**
 * 把 HTTP 请求头里的 API Key 注入 MCP 传输层上下文，供 Tool 做规则流级授权。
 * <p>
 * 自动配置的 Streamable HTTP transport 是 {@code @ConditionalOnMissingBean}，
 * 这里定义同类型 Bean 接管它并补充 {@code contextExtractor}。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
@Configuration
@EnableConfigurationProperties({McpServerStreamableHttpProperties.class, McpServerSseProperties.class})
@ConditionalOnProperty(prefix = ConfigKeys.MCP_PREFIX, name = "enabled", havingValue = "true", matchIfMissing = true)
public class McpTransportContextConfig {

    @Bean
    @ConditionalOnProperty(prefix = "spring.ai.mcp.server", name = "protocol", havingValue = "STREAMABLE")
    public WebMvcStreamableServerTransportProvider webMvcStreamableServerTransportProvider(
            @Qualifier("mcpServerObjectMapper") ObjectMapper objectMapper,
            McpServerStreamableHttpProperties properties) {
        var builder = WebMvcStreamableServerTransportProvider.builder()
                .jsonMapper(new JacksonMcpJsonMapper(objectMapper))
                .mcpEndpoint(properties.getMcpEndpoint())
                .disallowDelete(properties.isDisallowDelete())
                .contextExtractor(McpTransportContextConfig::extractContext);
        if (properties.getKeepAliveInterval() != null) {
            builder.keepAliveInterval(properties.getKeepAliveInterval());
        }
        return builder.build();
    }

    @Bean
    @ConditionalOnProperty(prefix = "spring.ai.mcp.server", name = "protocol", havingValue = "SSE")
    public WebMvcSseServerTransportProvider webMvcSseServerTransportProvider(
            @Qualifier("mcpServerObjectMapper") ObjectMapper objectMapper,
            McpServerSseProperties properties) {
        var builder = WebMvcSseServerTransportProvider.builder()
                .jsonMapper(new JacksonMcpJsonMapper(objectMapper))
                .baseUrl(properties.getBaseUrl())
                .messageEndpoint(properties.getSseMessageEndpoint())
                .sseEndpoint(properties.getSseEndpoint())
                .contextExtractor(McpTransportContextConfig::extractContext);
        if (properties.getKeepAliveInterval() != null) {
            builder.keepAliveInterval(properties.getKeepAliveInterval());
        }
        return builder.build();
    }

    static McpTransportContext extractContext(ServerRequest request) {
        String apiKey = McpApiKeyHeaders.extract(
                request.headers().firstHeader("X-API-Key"),
                request.headers().firstHeader(HttpHeaders.AUTHORIZATION));
        if (apiKey == null) {
            return McpTransportContext.EMPTY;
        }
        return McpTransportContext.create(Map.of(McpApiKeyHeaders.CONTEXT_KEY, apiKey));
    }
}
