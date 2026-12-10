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

import cn.xjbpm.rule.service.OpenApiAuthoriztionService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * MCP 认证回归测试：凭证统一来自服务授权，且必须显式允许 MCP
 */
class McpAuthInterceptorTest {

    private McpServerProperties properties;
    private OpenApiAuthoriztionService authoriztionService;
    private McpAuthInterceptor interceptor;

    @BeforeEach
    void setUp() {
        properties = new McpServerProperties();
        authoriztionService = mock(OpenApiAuthoriztionService.class);
        interceptor = new McpAuthInterceptor(properties, authoriztionService);
    }

    @Test
    void missingKeyIsRejectedByDefault() throws Exception {
        MockHttpServletResponse response = new MockHttpServletResponse();

        boolean allowed = interceptor.preHandle(new MockHttpServletRequest("POST", "/mcp"), response, new Object());

        assertFalse(allowed);
        assertEquals(401, response.getStatus());
        assertTrue(response.getContentAsString().contains("缺少 API Key"));
    }

    @Test
    void anonymousModeMustBeExplicitlyEnabled() throws Exception {
        properties.setAllowAnonymous(true);

        boolean allowed = interceptor.preHandle(new MockHttpServletRequest("POST", "/mcp"),
                new MockHttpServletResponse(), new Object());

        assertTrue(allowed);
    }

    @Test
    void serviceApiKeyWithMcpEnabledPasses() throws Exception {
        when(authoriztionService.resolveMcpRules("service-key")).thenReturn(List.of("rule*"));
        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/mcp");
        request.addHeader("X-API-Key", "service-key");

        assertTrue(interceptor.preHandle(request, new MockHttpServletResponse(), new Object()));
    }

    @Test
    void bearerTokenPasses() throws Exception {
        when(authoriztionService.resolveMcpRules("service-key")).thenReturn(List.of("rule*"));
        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/mcp");
        request.addHeader("Authorization", "Bearer service-key");

        assertTrue(interceptor.preHandle(request, new MockHttpServletResponse(), new Object()));
    }

    @Test
    void keyWithoutMcpPermissionIsRejected() throws Exception {
        when(authoriztionService.resolveMcpRules("rest-only-key")).thenReturn(null);
        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/mcp");
        request.addHeader("X-API-Key", "rest-only-key");
        MockHttpServletResponse response = new MockHttpServletResponse();

        assertFalse(interceptor.preHandle(request, response, new Object()));
        assertEquals(401, response.getStatus());
        assertTrue(response.getContentAsString().contains("未授权 MCP"));
    }

    @Test
    void optionsPreflightPassesWithoutKey() throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest("OPTIONS", "/mcp");

        assertTrue(interceptor.preHandle(request, new MockHttpServletResponse(), new Object()));
    }
}
