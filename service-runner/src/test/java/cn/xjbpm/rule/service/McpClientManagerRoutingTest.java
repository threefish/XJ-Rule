/**
 * Copyright 2025 threefish.
 * <p>
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 * <p>
 * http://www.apache.org/licenses/LICENSE-2.0
 * <p>
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package cn.xjbpm.rule.service;

import cn.xjbpm.rule.converter.ConverterHolder;
import cn.xjbpm.rule.mcp.config.McpServerProperties;
import cn.xjbpm.rule.repository.McpServerRepository;
import cn.xjbpm.rule.security.EgressPolicy;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * 外部 MCP 工具路由必须按 serverId + 原始工具名精确匹配，
 * 不能因为 serverKey 互为前缀而错路由。
 */
class McpClientManagerRoutingTest {

    private McpClientManager manager;

    @BeforeEach
    void setUp() throws Exception {
        McpServerRepository repository = mock(McpServerRepository.class);
        when(repository.findById(any())).thenReturn(Optional.empty());
        manager = new McpClientManager(repository, mock(ConverterHolder.class), mock(EgressPolicy.class),
                new McpServerProperties(), mock(LarkTenantTokenProvider.class));

        keyToIdMap().put("git", 1L);
        keyToIdMap().put("git_lab", 2L);
        toolCache().put(1L, List.of(tool("status")));
        toolCache().put(2L, List.of(tool("create_issue")));
    }

    @Test
    void routesByExactRegisteredToolName() {
        McpClientManager.ExternalToolRoute route = manager.resolveExternalToolRoute("mcp_git_lab_create_issue");

        assertThat(route).isNotNull();
        assertThat(route.serverId()).isEqualTo(2L);
        assertThat(route.serverKey()).isEqualTo("git_lab");
        assertThat(route.originalName()).isEqualTo("create_issue");
        assertThat(manager.resolveExternalTool("mcp_git_lab_create_issue")).isEqualTo(2L);
    }

    @Test
    void unknownToolUnderKnownServerIsNotRouted() {
        assertThat(manager.resolveExternalToolRoute("mcp_git_lab_missing")).isNull();
        assertThat(manager.resolveExternalTool("mcp_git_lab_missing")).isNull();
        assertThat(manager.resolveExternalToolRoute("mcp_git_status_extra")).isNull();
    }

    @Test
    void nonMcpNamesAreNotRouted() {
        assertThat(manager.resolveExternalToolRoute("read_uploaded_file")).isNull();
        assertThat(manager.resolveExternalToolRoute(null)).isNull();
    }

    @SuppressWarnings("unchecked")
    private Map<String, Long> keyToIdMap() throws Exception {
        return (Map<String, Long>) field("keyToIdMap");
    }

    @SuppressWarnings("unchecked")
    private Map<Long, List<McpClientManager.ExternalToolInfo>> toolCache() throws Exception {
        return (Map<Long, List<McpClientManager.ExternalToolInfo>>) field("toolCache");
    }

    private Object field(String name) throws Exception {
        Field field = McpClientManager.class.getDeclaredField(name);
        field.setAccessible(true);
        return field.get(manager);
    }

    private McpClientManager.ExternalToolInfo tool(String name) {
        McpClientManager.ExternalToolInfo info = new McpClientManager.ExternalToolInfo();
        info.name = name;
        return info;
    }
}
