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

import cn.xjbpm.rule.converter.ConverterHolder;
import cn.xjbpm.rule.mcp.config.McpServerProperties;
import cn.xjbpm.rule.mcp.converter.McpResponseConverter;
import cn.xjbpm.rule.repository.McpServerRepository;
import cn.xjbpm.rule.security.EgressPolicy;
import io.modelcontextprotocol.client.McpSyncClient;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * MCP 执行熔断：连续失败后直接拒绝，成功一次即清零
 */
class McpClientManagerCircuitTest {

    private McpClientManager manager;
    private McpSyncClient client;

    @BeforeEach
    void setUp() throws Exception {
        McpServerProperties properties = new McpServerProperties();
        properties.setBreakerThreshold(2);
        properties.setBreakerSeconds(30);
        manager = new McpClientManager(mock(McpServerRepository.class), mock(ConverterHolder.class),
                mock(EgressPolicy.class), properties, mock(LarkTenantTokenProvider.class));
        client = mock(McpSyncClient.class);
        @SuppressWarnings("unchecked")
        Map<Long, McpSyncClient> clients = (Map<Long, McpSyncClient>) field("clients");
        clients.put(1L, client);
    }

    @Test
    void opensAfterConsecutiveFailures() {
        when(client.callTool(any())).thenThrow(new IllegalStateException("connection refused"));

        assertThat(manager.executeTool(1L, "t", Map.of())).contains("执行异常");
        assertThat(manager.executeTool(1L, "t", Map.of())).contains("执行异常");
        assertThat(manager.executeTool(1L, "t", Map.of())).contains("暂时不可用");

        verify(client, times(2)).callTool(any());
    }

    @Test
    void successResetsFailureCount() {
        when(client.callTool(any()))
                .thenThrow(new IllegalStateException("boom"))
                .thenReturn(McpResponseConverter.successText("ok"))
                .thenThrow(new IllegalStateException("boom"));

        assertThat(manager.executeTool(1L, "t", Map.of())).contains("执行异常");
        assertThat(manager.executeTool(1L, "t", Map.of())).isEqualTo("ok");
        // 成功已清零，第一次失败只计 1，不会熔断
        assertThat(manager.executeTool(1L, "t", Map.of())).contains("执行异常");
        // 这里是清零后的第二次连续失败：本次仍真实执行，在返回前触发熔断
        assertThat(manager.executeTool(1L, "t", Map.of())).contains("执行异常");
        assertThat(manager.executeTool(1L, "t", Map.of())).contains("暂时不可用");

        verify(client, times(4)).callTool(any());
    }

    private Object field(String name) throws Exception {
        Field field = McpClientManager.class.getDeclaredField(name);
        field.setAccessible(true);
        return field.get(manager);
    }
}
