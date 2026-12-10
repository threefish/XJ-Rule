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

import cn.xjbpm.rule.properties.PluginProperties;
import io.modelcontextprotocol.spec.McpSchema;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.tools.JavaCompiler;
import javax.tools.ToolProvider;
import java.io.IOException;
import java.lang.reflect.Field;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * 执行器配置注入、必填拦截与脱敏测试：在临时目录真实编译一个插件类再加载执行。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
class PluginToolExecutorConfigTest {

    private static final String PLUGIN_KEY = "demo";
    private static final String TOOL_NAME = "demo_tool";
    private static final String SECRET = "ak-demo-secret-123456";

    private static final String SOURCE = """
            package demo;

            import cn.xjbpm.rule.plugin.api.PluginTool;
            import java.util.LinkedHashMap;
            import java.util.Map;

            public class DemoTool implements PluginTool {

                private String apiKey;
                private String baseUrl;

                @Override
                public void configure(Map<String, Object> config) {
                    if (Boolean.TRUE.equals(config.get("mutate"))) {
                        config.put("injected", "x");
                    }
                    this.apiKey = (String) config.get("apiKey");
                    this.baseUrl = (String) config.get("baseUrl");
                }

                @Override
                public Object execute(Map<String, Object> args) {
                    if ("fail".equals(args.get("mode"))) {
                        throw new IllegalStateException("调用失败，key=" + apiKey);
                    }
                    Map<String, Object> result = new LinkedHashMap<>();
                    result.put("key", apiKey);
                    result.put("baseUrl", baseUrl);
                    result.put("nested", Map.of("echo", "Bearer " + apiKey));
                    return result;
                }
            }
            """;

    @TempDir
    Path tempDir;

    private PluginConfigService configService;
    private PluginToolExecutor executor;

    @BeforeEach
    void setUp() throws Exception {
        configService = mock(PluginConfigService.class);
        executor = new PluginToolExecutor();
        PluginProperties properties = new PluginProperties();
        properties.setIsolation("in-jvm");
        properties.setExecuteTimeoutSeconds(10);
        setField("pluginProperties", properties);
        setField("pluginConfigService", configService);
        setField("chatFileAttachmentService", mock(ChatFileAttachmentService.class));
    }

    @Test
    void configureReceivesValuesAndResultIsRedacted() throws Exception {
        loadPlugin();
        when(configService.runtime(PLUGIN_KEY))
                .thenReturn(new PluginRuntimeConfig(
                        Map.of("apiKey", SECRET, "baseUrl", "https://api.example.com"),
                        List.of(), List.of(SECRET)));

        McpSchema.CallToolResult result = executor.execute(PLUGIN_KEY, TOOL_NAME, Map.of());

        assertFalse(result.isError());
        String text = text(result);
        assertFalse(text.contains(SECRET), "结果中不应包含密钥原文: " + text);
        assertTrue(text.contains("***"));
        assertTrue(text.contains("https://api.example.com"));
    }

    @Test
    void missingRequiredConfigBlocksExecution() throws Exception {
        loadPlugin();
        when(configService.runtime(PLUGIN_KEY))
                .thenReturn(new PluginRuntimeConfig(Map.of(), List.of("apiKey"), List.of()));

        McpSchema.CallToolResult result = executor.execute(PLUGIN_KEY, TOOL_NAME, Map.of());

        assertTrue(result.isError());
        String text = text(result);
        assertTrue(text.contains("缺少必填配置"), text);
        assertTrue(text.contains("apiKey"), text);
    }

    @Test
    void errorMessageIsRedacted() throws Exception {
        loadPlugin();
        when(configService.runtime(PLUGIN_KEY))
                .thenReturn(new PluginRuntimeConfig(
                        Map.of("apiKey", SECRET), List.of(), List.of(SECRET)));

        McpSchema.CallToolResult result = executor.execute(PLUGIN_KEY, TOOL_NAME, Map.of("mode", "fail"));

        assertTrue(result.isError());
        String text = text(result);
        assertTrue(text.contains("***"), text);
        assertFalse(text.contains(SECRET), text);
    }

    @Test
    void snapshotIsReadOnlySoPluginsCannotMutateCache() throws Exception {
        loadPlugin();
        when(configService.runtime(PLUGIN_KEY))
                .thenReturn(new PluginRuntimeConfig(
                        Map.of("apiKey", SECRET, "mutate", true), List.of(), List.of(SECRET)));

        McpSchema.CallToolResult result = executor.execute(PLUGIN_KEY, TOOL_NAME, Map.of());

        assertTrue(result.isError());
        assertTrue(text(result).contains("应用插件配置失败"), text(result));
    }

    private void loadPlugin() throws IOException {
        Path classesDir = tempDir.resolve("classes");
        Files.createDirectories(classesDir.resolve("demo"));
        Path sourceFile = tempDir.resolve("DemoTool.java");
        Files.writeString(sourceFile, SOURCE, StandardCharsets.UTF_8);

        JavaCompiler compiler = ToolProvider.getSystemJavaCompiler();
        assertNotNull(compiler, "测试需要 JDK（而非 JRE）");
        int exit = compiler.run(null, null, null,
                "-encoding", "UTF-8",
                "-classpath", System.getProperty("java.class.path"),
                "-d", classesDir.toString(),
                sourceFile.toString());
        assertEquals(0, exit, "测试插件编译失败");

        executor.loadPlugin(PLUGIN_KEY, classesDir, Map.of(TOOL_NAME, "demo.DemoTool"));
    }

    private String text(McpSchema.CallToolResult result) {
        return ((McpSchema.TextContent) result.content().get(0)).text();
    }

    private void setField(String name, Object value) throws Exception {
        Field field = PluginToolExecutor.class.getDeclaredField(name);
        field.setAccessible(true);
        field.set(executor, value);
    }
}
