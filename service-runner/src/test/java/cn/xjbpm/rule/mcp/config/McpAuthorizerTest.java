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
import io.modelcontextprotocol.common.McpTransportContext;
import io.modelcontextprotocol.server.McpSyncServerExchange;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * MCP 工具级授权：全量权限只来自内部 Agent 或匿名调试，服务授权 Key 按规则通配匹配
 */
class McpAuthorizerTest {

    private OpenApiAuthoriztionService authoriztionService;
    private McpServerProperties properties;
    private McpAuthorizer authorizer;

    @BeforeEach
    void setUp() {
        authoriztionService = mock(OpenApiAuthoriztionService.class);
        properties = new McpServerProperties();
        authorizer = new McpAuthorizer(authoriztionService, properties);
    }

    @Test
    void internalAgentHasFullAccess() {
        assertTrue(authorizer.resolve(null).fullAccess());
        assertDoesNotThrow(() -> authorizer.requireFlow(null, "anything"));
        assertDoesNotThrow(() -> authorizer.requireFullAccess(null, "search_knowledge"));
    }

    @Test
    void anonymousModeGrantsFullAccess() {
        properties.setAllowAnonymous(true);

        assertTrue(authorizer.resolve(exchangeWithoutKey()).fullAccess());
    }

    @Test
    void httpRequestWithoutKeyAndWithoutAnonymousIsDenied() {
        McpSyncServerExchange exchange = exchangeWithoutKey();

        assertFalse(authorizer.isAllowed(exchange, "ruleA"));
        assertThrows(McpAccessDeniedException.class, () -> authorizer.requireFlow(exchange, "ruleA"));
    }

    @Test
    void scopedKeyOnlyAllowsMatchingFlows() {
        when(authoriztionService.resolveMcpRules("service-key")).thenReturn(List.of("rule*"));
        McpSyncServerExchange exchange = exchangeWithKey("service-key");

        assertTrue(authorizer.isAllowed(exchange, "ruleA"));
        assertFalse(authorizer.isAllowed(exchange, "otherFlow"));
        assertDoesNotThrow(() -> authorizer.requireFlow(exchange, "ruleA"));
        assertThrows(McpAccessDeniedException.class, () -> authorizer.requireFlow(exchange, "otherFlow"));
    }

    @Test
    void wildcardRuleMatchesAllFlows() {
        when(authoriztionService.resolveMcpRules("service-key")).thenReturn(List.of("**"));
        McpSyncServerExchange exchange = exchangeWithKey("service-key");

        assertTrue(authorizer.isAllowed(exchange, "any_flow_key"));
    }

    @Test
    void invalidKeyCannotAccessAnything() {
        when(authoriztionService.resolveMcpRules("disabled-key")).thenReturn(null);
        McpSyncServerExchange exchange = exchangeWithKey("disabled-key");

        assertFalse(authorizer.isAllowed(exchange, "ruleA"));
        assertThrows(McpAccessDeniedException.class, () -> authorizer.requireFullAccess(exchange, "search_knowledge"));
    }

    @Test
    void scopedKeyCannotUseNonFlowTools() {
        when(authoriztionService.resolveMcpRules("service-key")).thenReturn(List.of("rule*"));
        McpSyncServerExchange exchange = exchangeWithKey("service-key");

        assertThrows(McpAccessDeniedException.class, () -> authorizer.requireFullAccess(exchange, "search_knowledge"));
    }

    private McpSyncServerExchange exchangeWithoutKey() {
        McpSyncServerExchange exchange = mock(McpSyncServerExchange.class);
        when(exchange.transportContext()).thenReturn(McpTransportContext.EMPTY);
        return exchange;
    }

    private McpSyncServerExchange exchangeWithKey(String apiKey) {
        McpSyncServerExchange exchange = mock(McpSyncServerExchange.class);
        when(exchange.transportContext()).thenReturn(
                McpTransportContext.create(Map.of(McpApiKeyHeaders.CONTEXT_KEY, apiKey)));
        return exchange;
    }
}
