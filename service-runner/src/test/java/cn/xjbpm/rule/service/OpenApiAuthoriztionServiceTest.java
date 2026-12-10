/**
 * Copyright 2025 threefish.
 * <p>
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 * <p>
 * http://www.apache.org/licenses/LICENSE-2.0
 */
package cn.xjbpm.rule.service;

import cn.xjbpm.rule.repository.entity.AuthoriztionEntity;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * OpenAPI 授权回归测试（P0-2）
 */
class OpenApiAuthoriztionServiceTest {

    private AuthoriztionService authoriztionService;
    private OpenApiAuthoriztionService service;

    @BeforeEach
    void setUp() {
        authoriztionService = mock(AuthoriztionService.class);
        service = new OpenApiAuthoriztionService(authoriztionService);
    }

    @Test
    void blankCredentialsAreRejected() {
        assertFalse(service.validate(null, "flow-a"));
        assertFalse(service.validate(" ", "flow-a"));
        assertFalse(service.validate("key-a", null));
        assertFalse(service.validate("key-a", " "));
    }

    @Test
    void unknownKeyIsRejectedInsteadOfThrowing() {
        when(authoriztionService.findByApiKey("unknown-key-1")).thenReturn(null);

        assertFalse(service.validate("unknown-key-1", "flow-a"));
    }

    @Test
    void keyWithoutMatchingRuleIsRejected() {
        when(authoriztionService.findByApiKey("key-no-match"))
                .thenReturn(entity("[\"flow-a\"]"));

        assertFalse(service.validate("key-no-match", "flow-b"));
        assertTrue(service.validate("key-no-match", "flow-a"));
    }

    @Test
    void wildcardRuleIsHonored() {
        when(authoriztionService.findByApiKey("key-wildcard"))
                .thenReturn(entity("[\"*\"]"));

        assertTrue(service.validate("key-wildcard", "any-flow"));
    }

    @Test
    void disabledKeyIsNotReturnedByRepositoryQuery() {
        // findByApiKey 只查 enabled=true；这里返回 null 即代表已禁用或不存在
        when(authoriztionService.findByApiKey("key-disabled")).thenReturn(null);

        assertFalse(service.validate("key-disabled", "flow-a"));
    }

    @Test
    void mcpRulesRequireMcpPermission() {
        AuthoriztionEntity withoutMcp = entity("[\"flow-a\"]");
        when(authoriztionService.findByApiKey("key-mcp-off")).thenReturn(withoutMcp);

        assertNull(service.resolveMcpRules("key-mcp-off"));
    }

    @Test
    void mcpRulesReturnedWhenPermissionGranted() {
        AuthoriztionEntity withMcp = entity("[\"flow-a\", \"order*\"]");
        withMcp.setMcpEnabled(true);
        when(authoriztionService.findByApiKey("key-mcp-on")).thenReturn(withMcp);

        assertEquals(java.util.List.of("flow-a", "order*"), service.resolveMcpRules("key-mcp-on"));
    }

    @Test
    void mcpRulesRejectBlankOrUnknownKey() {
        assertNull(service.resolveMcpRules(null));
        assertNull(service.resolveMcpRules(" "));
        when(authoriztionService.findByApiKey("unknown-mcp-key")).thenReturn(null);

        assertNull(service.resolveMcpRules("unknown-mcp-key"));
    }

    private AuthoriztionEntity entity(String rulesJson) {
        AuthoriztionEntity entity = new AuthoriztionEntity();
        entity.setEnabled(true);
        entity.setAuthoriztion(rulesJson);
        return entity;
    }
}
