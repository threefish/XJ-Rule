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
package cn.xjbpm.rule.agentx.tools.platform;

import cn.xjbpm.rule.agentx.kernel.AgentXToolContext;
import cn.xjbpm.rule.mcp.converter.McpResponseConverter;
import cn.xjbpm.rule.mcp.tool.BaiduOcrToolHandler;
import cn.xjbpm.rule.mcp.tool.CachedPageToolHandler;
import cn.xjbpm.rule.mcp.tool.ChatFileToolHandler;
import cn.xjbpm.rule.mcp.tool.DbToolHandler;
import cn.xjbpm.rule.mcp.tool.FetchUrlToolHandler;
import cn.xjbpm.rule.mcp.tool.ModelAsToolHandler;
import cn.xjbpm.rule.mcp.tool.PdfToolHandler;
import cn.xjbpm.rule.mcp.tool.SearchKnowledgeToolHandler;
import cn.xjbpm.rule.properties.KnowledgeProperties;
import cn.xjbpm.rule.service.DbConnectionService;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.agentscope.core.permission.PermissionBehavior;
import io.agentscope.core.permission.PermissionContextState;
import io.agentscope.core.permission.PermissionDecision;
import io.agentscope.core.tool.ToolBase;
import io.agentscope.core.tool.Toolkit;
import io.modelcontextprotocol.spec.McpSchema;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * P3 平台工具：只读声明与 MCP 处理器桥接。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
class AgentXPlatformToolCatalogTest {

    @Test
    void registersOnlyReadOnlyQueryTools() {
        Toolkit toolkit = new Toolkit();
        catalog(true).register(toolkit, AgentXToolContext.capture("s1", "t1"));

        for (String name : List.of("read_uploaded_file", "list_uploaded_files", "pdf_to_image",
                "pdf_read_text", "fetch_url", "read_cached_page", "vision_understand", "baidu_ocr",
                "search_knowledge", "list_knowledge_bases", "list_db_connections", "list_db_tables",
                "describe_db_table", "query_db")) {
            assertNotNull(toolkit.getTool(name), "缺少工具: " + name);
            assertTrue(toolkit.getTool(name).isReadOnly(), "平台工具必须只读，否则计划模式会被拒: " + name);
        }
    }

    @Test
    void databaseWritesRequireExplicitApproval() {
        Toolkit toolkit = new Toolkit();
        catalog(true).register(toolkit, AgentXToolContext.capture("s1", "t1"));

        for (String name : List.of("execute_db_write", "execute_db_ddl")) {
            assertNotNull(toolkit.getTool(name), "缺少工具: " + name);
            assertFalse(toolkit.getTool(name).isReadOnly(), "写工具不能标只读: " + name);
            PermissionDecision decision = ((ToolBase) toolkit.getTool(name))
                    .checkPermissions(Map.of(), PermissionContextState.builder().build())
                    .block();
            assertEquals(PermissionBehavior.ASK, decision.getBehavior(), "写操作必须逐次确认: " + name);
        }
    }

    @Test
    void dbToolsAreSkippedWhenNoAccessibleConnection() {
        Toolkit toolkit = new Toolkit();
        catalog(true, false).register(toolkit, AgentXToolContext.capture("s1", "t1"));

        for (String name : List.of("list_db_connections", "list_db_tables", "describe_db_table",
                "query_db", "execute_db_write", "execute_db_ddl")) {
            assertNull(toolkit.getTool(name), "没有可用数据源时不应下发 DB 工具: " + name);
        }
        assertNotNull(toolkit.getTool("fetch_url"), "非 DB 工具不受影响");
    }

    @Test
    void knowledgeToolsAreSkippedWhenDisabled() {
        Toolkit toolkit = new Toolkit();
        catalog(false).register(toolkit, AgentXToolContext.capture("s1", "t1"));

        assertNull(toolkit.getTool("search_knowledge"));
        assertNull(toolkit.getTool("list_knowledge_bases"));
    }

    @Test
    void bridgePassesNullExchangeAndUnwrapsSuccess() {
        McpSchema.CallToolResult result = new McpSchema.CallToolResult(
                List.of(new McpSchema.TextContent("{\"ok\":true}")), false);

        String output = AgentXMcpBridge.call((exchange, args) -> {
            assertNull(exchange, "内部调用不应伪造 MCP 传输上下文");
            assertEquals("v", args.get("k"));
            return result;
        }, Map.of("k", "v"));

        assertEquals("{\"ok\":true}", output);
    }

    @Test
    void bridgeThrowsOnErrorResultWithoutPrefix() {
        IllegalStateException error = assertThrows(IllegalStateException.class,
                () -> AgentXMcpBridge.call((exchange, args) -> McpResponseConverter.error("连接不可用"), Map.of()));

        assertEquals("连接不可用", error.getMessage());
    }

    private AgentXPlatformToolCatalog catalog(boolean knowledgeEnabled) {
        return catalog(knowledgeEnabled, true);
    }

    private AgentXPlatformToolCatalog catalog(boolean knowledgeEnabled, boolean dbAccessible) {
        KnowledgeProperties properties = mock(KnowledgeProperties.class);
        when(properties.isEnabled()).thenReturn(knowledgeEnabled);
        DbConnectionService dbConnectionService = mock(DbConnectionService.class);
        when(dbConnectionService.anyAccessible(any())).thenReturn(dbAccessible);
        return new AgentXPlatformToolCatalog(
                provider(mock(ChatFileToolHandler.class)),
                provider(mock(FetchUrlToolHandler.class)),
                provider(mock(CachedPageToolHandler.class)),
                mock(PdfToolHandler.class),
                mock(ModelAsToolHandler.class),
                mock(BaiduOcrToolHandler.class),
                mock(DbToolHandler.class),
                dbConnectionService,
                provider(mock(SearchKnowledgeToolHandler.class)),
                properties,
                mock(ObjectMapper.class));
    }

    @SuppressWarnings("unchecked")
    private static <T> ObjectProvider<T> provider(T value) {
        ObjectProvider<T> provider = mock(ObjectProvider.class);
        when(provider.getIfAvailable()).thenReturn(value);
        return provider;
    }
}
