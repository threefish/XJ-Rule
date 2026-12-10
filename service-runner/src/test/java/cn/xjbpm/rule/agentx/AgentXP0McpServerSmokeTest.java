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
package cn.xjbpm.rule.agentx;

import cn.xjbpm.rule.RuleEngineApplication;
import io.modelcontextprotocol.server.McpAsyncServerExchange;
import io.modelcontextprotocol.server.McpServerFeatures;
import io.modelcontextprotocol.server.McpSyncServer;
import io.modelcontextprotocol.spec.McpSchema;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

import java.lang.reflect.Field;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * P0 红线验证：引入 AgentScope 后，项目对外 MCP Server 仍能完成工具注册、枚举与调用分发。
 * <p>
 * Spring AI 1.1.8 依赖 mcp 0.18.3，而 AgentScope 自带 0.17.2；该测试确保版本对齐后
 * McpSyncServer 能正常启动、列出已注册工具，并通过 SDK 的 Sync→Async 包装层真正调用到业务 handler。
 * <p>
 * 说明：仅覆盖进程内 SDK 分发路径；HTTP 传输与 API Key 认证链路不在 P0 范围。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
@SpringBootTest(classes = RuleEngineApplication.class, properties = {
        "rule.knowledge.enabled=false",
        "rule.plugin.worker-probe=false",
        "rule.mcp.allow-anonymous=true",
        "service.config-refresh-initial-delay-ms=3600000",
        "service.llm.usage-flush-interval-ms=60000"
})
class AgentXP0McpServerSmokeTest {

    @Autowired
    private McpSyncServer mcpSyncServer;

    @Test
    void mcpServerStillListsRegisteredTools() {
        assertNotNull(mcpSyncServer, "Spring AI MCP Server 应正常创建");
        List<McpSchema.Tool> tools = mcpSyncServer.listTools();
        assertFalse(tools.isEmpty(), "MCP Server 应至少注册一个工具");
        List<String> names = tools.stream().map(McpSchema.Tool::name).toList();
        System.out.println("[P0] MCP server tools (" + names.size() + "): " + names);
    }

    @Test
    @SuppressWarnings("unchecked")
    void mcpServerDispatchesToolCallThroughSdkWrapper() throws Exception {
        Field toolsField = mcpSyncServer.getAsyncServer().getClass().getDeclaredField("tools");
        toolsField.setAccessible(true);
        CopyOnWriteArrayList<McpServerFeatures.AsyncToolSpecification> specs =
                (CopyOnWriteArrayList<McpServerFeatures.AsyncToolSpecification>) toolsField.get(mcpSyncServer.getAsyncServer());
        McpServerFeatures.AsyncToolSpecification listSpec = specs.stream()
                .filter(spec -> "list_ruleflows".equals(spec.tool().name()))
                .findFirst()
                .orElseThrow(() -> new AssertionError("未注册 list_ruleflows 工具"));

        // 空交换上下文 + 匿名调试开关 = 全量权限，不依赖 HTTP 传输与 API Key
        McpAsyncServerExchange exchange = Mockito.mock(McpAsyncServerExchange.class);
        McpSchema.CallToolRequest request = new McpSchema.CallToolRequest("list_ruleflows", Map.of());
        McpSchema.CallToolResult result = listSpec.callHandler().apply(exchange, request).block();
        assertNotNull(result, "工具调用应返回结果");
        assertTrue(result.isError() == null || !result.isError(), "工具调用不应报错: " + result.content());
        assertFalse(result.content().isEmpty(), "工具调用应返回内容");
        System.out.println("[P0] list_ruleflows call ok, content types: "
                + result.content().stream().map(Object::getClass).map(Class::getSimpleName).toList());
    }
}
