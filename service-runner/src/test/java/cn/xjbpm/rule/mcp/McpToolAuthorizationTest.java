/**
 * Copyright 2025 threefish.
 * <p>
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 * <p>
 * http://www.apache.org/licenses/LICENSE-2.0
 */
package cn.xjbpm.rule.mcp;

import cn.xjbpm.rule.custom.RuleFlowModelCacheManager;
import cn.xjbpm.rule.mcp.config.McpAccessDeniedException;
import cn.xjbpm.rule.mcp.config.McpAuthorizer;
import cn.xjbpm.rule.mcp.tool.RuleFlowManageToolHandler;
import cn.xjbpm.rule.service.RuleFlowService;
import io.modelcontextprotocol.server.McpSyncServerExchange;
import io.modelcontextprotocol.spec.McpSchema;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.fail;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;

/**
 * 对外 MCP 工具的授权守卫。
 * <p>
 * 第一部分是静态检查：{@code McpToolRegistrar} 注册的每个工具，其处理方法的源码里必须出现
 * {@code mcpAuthorizer} 调用。这样新增工具忘记鉴权时测试会直接失败，而不是等到上线后才发现。
 * 第二部分验证部署/禁用对受限 Key 的实际拒绝行为。
 */
class McpToolAuthorizationTest {

    private static final Pattern REGISTERED = Pattern.compile(
            "handlerMap\\.put\\((?:ToolNames\\.(\\w+)|\"([^\"]+)\")\\s*,\\s*\\w+::(\\w+)\\)");
    private static final Pattern TOOL_NAME_CONSTANT = Pattern.compile(
            "String\\s+(\\w+)\\s*=\\s*\"([^\"]+)\"");
    private static final Pattern HANDLER_METHOD = Pattern.compile(
            "public McpSchema\\.CallToolResult (\\w+)\\(McpSyncServerExchange");

    /**
     * 不读写任何规则流数据、仅做本地 JSON 校验的工具无需规则流授权。
     * 新增例外必须在此显式列出并在评审时确认没有数据面影响。
     */
    private static final Set<String> AUTHORIZATION_EXEMPT_TOOLS = Set.of("validate_ruleflow_json");

    @Test
    void everyExternallyRegisteredToolCallsAuthorizer() throws IOException {
        Path root = moduleSourceRoot();
        String registrarSource = Files.readString(
                root.resolve("mcp/config/McpServerConfig.java"));
        Map<String, String> registered = new LinkedHashMap<>();
        Map<String, String> toolNameConstants = toolNameConstants(root.resolve("constant/ToolNames.java"));
        Matcher matcher = REGISTERED.matcher(registrarSource);
        while (matcher.find()) {
            String toolName = matcher.group(1) != null
                    ? toolNameConstants.getOrDefault(matcher.group(1), matcher.group(1))
                    : matcher.group(2);
            registered.put(toolName, matcher.group(3));
        }
        assertThat(registered).as("McpToolRegistrar 应注册对外工具").isNotEmpty();

        Map<String, String> methodToFile = handlerMethods(root.resolve("mcp/tool"));
        Set<String> missing = new LinkedHashSet<>();
        for (Map.Entry<String, String> entry : registered.entrySet()) {
            String toolName = entry.getKey();
            if (AUTHORIZATION_EXEMPT_TOOLS.contains(toolName)) {
                continue;
            }
            String methodName = entry.getValue();
            String file = methodToFile.get(methodName);
            if (file == null) {
                missing.add(toolName + "(" + methodName + ") 未找到处理方法");
                continue;
            }
            String body = methodBody(Files.readString(Path.of(file)), methodName);
            if (body == null || !body.contains("mcpAuthorizer.")) {
                missing.add(toolName + "(" + methodName + ") 未调用 mcpAuthorizer");
            }
        }
        assertThat(missing).as("对外 MCP 工具必须做授权校验").isEmpty();
    }

    @Test
    void deployAndDisableRejectScopedKeys() {
        RuleFlowService ruleFlowService = mock(RuleFlowService.class);
        McpAuthorizer authorizer = mock(McpAuthorizer.class);
        doThrow(new McpAccessDeniedException("当前 API Key 无权使用工具: deploy_ruleflow"))
                .when(authorizer).requireFullAccess(any(), anyString());
        RuleFlowManageToolHandler handler = new RuleFlowManageToolHandler(
                ruleFlowService, mock(RuleFlowModelCacheManager.class), authorizer);
        McpSyncServerExchange exchange = mock(McpSyncServerExchange.class);

        McpSchema.CallToolResult deployResult = handler.deployRuleFlow(exchange, Map.of("id", "1"));
        McpSchema.CallToolResult disableResult = handler.disableRuleFlow(exchange, Map.of("id", "1"));

        assertThat(deployResult.isError()).isTrue();
        assertThat(text(deployResult)).contains("无权");
        assertThat(disableResult.isError()).isTrue();
        assertThat(text(disableResult)).contains("无权");
        verifyNoInteractions(ruleFlowService);
    }

    private String text(McpSchema.CallToolResult result) {
        return result.content().stream()
                .filter(McpSchema.TextContent.class::isInstance)
                .map(McpSchema.TextContent.class::cast)
                .map(McpSchema.TextContent::text)
                .findFirst()
                .orElse("");
    }

    private Map<String, String> toolNameConstants(Path toolNamesFile) throws IOException {
        Map<String, String> constants = new LinkedHashMap<>();
        Matcher matcher = TOOL_NAME_CONSTANT.matcher(Files.readString(toolNamesFile));
        while (matcher.find()) {
            constants.put(matcher.group(1), matcher.group(2));
        }
        return constants;
    }

    private Map<String, String> handlerMethods(Path toolDir) throws IOException {
        Map<String, String> methods = new LinkedHashMap<>();
        try (var files = Files.list(toolDir)) {
            for (Path file : files.filter(path -> path.getFileName().toString().endsWith(".java")).toList()) {
                Matcher matcher = HANDLER_METHOD.matcher(Files.readString(file));
                while (matcher.find()) {
                    methods.put(matcher.group(1), file.toString());
                }
            }
        }
        return methods;
    }

    private String methodBody(String source, String methodName) {
        int declaration = source.indexOf("public McpSchema.CallToolResult " + methodName + "(McpSyncServerExchange");
        if (declaration < 0) {
            return null;
        }
        int bodyStart = source.indexOf('{', declaration);
        int bodyEnd = source.indexOf("\n    }", bodyStart);
        return bodyStart < 0 ? null : source.substring(bodyStart, bodyEnd < 0 ? source.length() : bodyEnd);
    }

    private Path moduleSourceRoot() {
        Path current = Path.of("").toAbsolutePath();
        for (int i = 0; i < 4 && current != null; i++) {
            for (String relative : List.of("src/main/java/cn/xjbpm/rule",
                    "service-rule/src/main/java/cn/xjbpm/rule")) {
                Path candidate = current.resolve(relative);
                if (Files.isDirectory(candidate.resolve("mcp/config"))) {
                    return candidate;
                }
            }
            current = current.getParent();
        }
        fail("找不到包含 MCP 配置的模块源码目录，请从模块目录运行测试");
        return null;
    }
}
