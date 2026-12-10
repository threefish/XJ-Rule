/**
 * Copyright 2025 threefish.
 * <p>
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 * <p>
 * http://www.apache.org/licenses/LICENSE-2.0
 */
package cn.xjbpm.rule.handler;

import cn.xjbpm.rule.engine.runtime.RuleFlowExcuteService;
import cn.xjbpm.rule.handler.auth.DynamicUrlAuthenticator;
import cn.xjbpm.rule.handler.auth.DynamicUrlAuthenticatorManager;
import cn.xjbpm.rule.properties.DynamicUrlProperties;
import cn.xjbpm.rule.repository.entity.DynamicUrlMappingEntity;
import cn.xjbpm.rule.repository.enums.AuthType;
import cn.xjbpm.rule.service.ExecutionPolicyService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.mock.web.MockHttpServletRequest;

import java.util.HashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 动态 URL 拒绝公开与危险节点的回归测试（P0-3）
 */
class DynamicUrlHandlerTest {

    private RuleFlowExcuteService ruleFlowExcuteService;
    private DynamicUrlAuthenticatorManager authenticatorManager;
    private DynamicUrlProperties properties;
    private ExecutionPolicyService executionPolicyService;
    private Map<String, DynamicUrlMappingEntity> cache;
    private DynamicUrlHandler handler;

    @BeforeEach
    void setUp() {
        ruleFlowExcuteService = mock(RuleFlowExcuteService.class);
        authenticatorManager = mock(DynamicUrlAuthenticatorManager.class);
        properties = new DynamicUrlProperties();
        executionPolicyService = mock(ExecutionPolicyService.class);
        cache = new HashMap<>();
        handler = new DynamicUrlHandler(ruleFlowExcuteService, cache, authenticatorManager,
                properties, executionPolicyService);
    }

    @Test
    void legacyMappingWithoutAuthIsRejected() {
        cache.put("POST:/legacy", mapping(AuthType.NONE));

        Object result = handler.handle(request("POST", "/legacy"));

        assertTrue(result instanceof ResponseEntity<?>);
        assertEquals(HttpStatus.UNAUTHORIZED, ((ResponseEntity<?>) result).getStatusCode());
        verify(ruleFlowExcuteService, never()).startFlow(any());
        verify(executionPolicyService, never()).assertAllowed(anyString(), any());
    }

    @Test
    void dangerousFlowIsRejectedAfterAuthentication() {
        DynamicUrlAuthenticator authenticator = mock(DynamicUrlAuthenticator.class);
        when(authenticatorManager.getAuthenticator(AuthType.BASIC)).thenReturn(authenticator);
        when(authenticator.authenticate(any(), any())).thenReturn(DynamicUrlAuthenticator.AuthResult.success());
        cache.put("POST:/basic", mapping(AuthType.BASIC));
        doThrow(new SecurityException("rule contains ShellNode")).when(executionPolicyService)
                .assertAllowed(anyString(), any());

        Object result = handler.handle(request("POST", "/basic"));

        assertTrue(result instanceof ResponseEntity<?>);
        assertEquals(HttpStatus.FORBIDDEN, ((ResponseEntity<?>) result).getStatusCode());
        verify(ruleFlowExcuteService, never()).startFlow(any());
    }

    private DynamicUrlMappingEntity mapping(AuthType authType) {
        DynamicUrlMappingEntity entity = new DynamicUrlMappingEntity();
        entity.setUrlPath("/demo");
        entity.setHttpMethod("POST");
        entity.setRuleFlowKey("demo-flow");
        entity.setAuthType(authType);
        entity.setAsync(false);
        return entity;
    }

    private MockHttpServletRequest request(String method, String uri) {
        return new MockHttpServletRequest(method, uri);
    }
}
