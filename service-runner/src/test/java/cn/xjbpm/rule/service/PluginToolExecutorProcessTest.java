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
import com.fasterxml.jackson.databind.ObjectMapper;
import io.modelcontextprotocol.spec.McpSchema;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * process 模式接入 PluginToolExecutor：结果/异常脱敏、超时熔断
 */
class PluginToolExecutorProcessTest {

    private static final String PLUGIN_KEY = "demo";
    private static final String ECHO_TOOL = "echo_tool";
    private static final String SLEEP_TOOL = "sleep_tool";
    private static final String SECRET = "ak-process-secret-123456";

    private static final String ECHO_SOURCE = """
            package demo;

            import cn.xjbpm.rule.plugin.api.PluginTool;
            import java.util.Map;

            public class EchoDemo implements PluginTool {

                private String apiKey;

                @Override
                public void configure(Map<String, Object> config) {
                    this.apiKey = (String) config.get("apiKey");
                }

                @Override
                public Object execute(Map<String, Object> args) {
                    if ("fail".equals(args.get("mode"))) {
                        throw new IllegalStateException("调用失败，key=" + apiKey);
                    }
                    return Map.of("secretEcho", "Bearer " + apiKey);
                }
            }
            """;

    private static final String SLEEP_SOURCE = """
            package demo;

            import cn.xjbpm.rule.plugin.api.PluginTool;
            import java.util.Map;

            public class SleepDemo implements PluginTool {

                @Override
                public Object execute(Map<String, Object> args) {
                    try {
                        Thread.sleep(5000);
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                    }
                    return Map.of("ok", true);
                }
            }
            """;

    @TempDir
    static Path tempDir;

    private static Path classesDir;

    private PluginConfigService configService;
    private PluginProcessExecutor processExecutor;
    private PluginToolExecutor executor;

    @BeforeAll
    static void compilePlugin() throws IOException {
        classesDir = compileAll();
    }

    @BeforeEach
    void setUp() throws Exception {
        configService = mock(PluginConfigService.class);
        when(configService.runtime(PLUGIN_KEY)).thenReturn(new PluginRuntimeConfig(
                Map.of("apiKey", SECRET), List.of(), List.of(SECRET)));

        processExecutor = new PluginProcessExecutor(new ObjectMapper());
        PluginProperties processProperties = new PluginProperties();
        processProperties.setWorkerClasspath(System.getProperty("java.class.path"));
        processProperties.setWorkerProbe(false);
        processProperties.setWorkerStartGraceSeconds(0);
        setField(processExecutor, "pluginProperties", processProperties);

        executor = newExecutor(10);
        setUpPlugin(classesDir);
    }

    @AfterEach
    void tearDown() {
        processExecutor.shutdown();
        executor.shutdownExecutor();
    }

    @Test
    void processResultAndErrorAreRedacted() {
        McpSchema.CallToolResult ok = executor.execute(PLUGIN_KEY, ECHO_TOOL, Map.of());
        assertFalse(ok.isError(), text(ok));
        assertFalse(text(ok).contains(SECRET), text(ok));
        assertTrue(text(ok).contains("Bearer ***"), text(ok));

        McpSchema.CallToolResult failed = executor.execute(PLUGIN_KEY, ECHO_TOOL, Map.of("mode", "fail"));
        assertTrue(failed.isError());
        assertFalse(text(failed).contains(SECRET), text(failed));
        assertTrue(text(failed).contains("***"), text(failed));
    }

    @Test
    void processTimeoutTripsBreaker() throws Exception {
        executor = newExecutor(1);
        properties(executor).setBreakerThreshold(1);
        setUpPlugin(classesDir);

        McpSchema.CallToolResult timeout = executor.execute(PLUGIN_KEY, SLEEP_TOOL, Map.of());
        assertTrue(timeout.isError());
        assertTrue(text(timeout).contains("超时"), text(timeout));

        McpSchema.CallToolResult rejected = executor.execute(PLUGIN_KEY, SLEEP_TOOL, Map.of());
        assertTrue(rejected.isError());
        assertTrue(text(rejected).contains("已暂停调用"), text(rejected));
    }

    @Test
    void missingProcessExecutorFailsClosed() throws Exception {
        PluginToolExecutor broken = new PluginToolExecutor();
        PluginProperties properties = new PluginProperties();
        properties.setIsolation("process");
        setField(broken, "pluginProperties", properties);
        setField(broken, "pluginConfigService", configService);
        setField(broken, "chatFileAttachmentService", mock(ChatFileAttachmentService.class));
        broken.loadPlugin(PLUGIN_KEY, classesDir, Map.of(ECHO_TOOL, "demo.EchoDemo"));

        McpSchema.CallToolResult result = broken.execute(PLUGIN_KEY, ECHO_TOOL, Map.of());

        assertTrue(result.isError());
        assertTrue(text(result).contains("进程隔离不可用"), text(result));
    }

    private PluginToolExecutor newExecutor(long timeoutSeconds) throws Exception {
        PluginToolExecutor created = new PluginToolExecutor();
        setField(created, "pluginConfigService", configService);
        setField(created, "chatFileAttachmentService", mock(ChatFileAttachmentService.class));
        setField(created, "processExecutor", processExecutor);
        PluginProperties properties = new PluginProperties();
        properties.setIsolation("process");
        properties.setExecuteTimeoutSeconds((int) timeoutSeconds);
        setField(created, "pluginProperties", properties);
        return created;
    }

    private PluginProperties properties(PluginToolExecutor executor) throws Exception {
        Field field = PluginToolExecutor.class.getDeclaredField("pluginProperties");
        field.setAccessible(true);
        return (PluginProperties) field.get(executor);
    }

    private void setUpPlugin(Path classesDir) {
        executor.loadPlugin(PLUGIN_KEY, classesDir,
                Map.of(ECHO_TOOL, "demo.EchoDemo", SLEEP_TOOL, "demo.SleepDemo"));
    }

    private static Path compileAll() throws IOException {
        Path classes = tempDir.resolve("classes-" + System.nanoTime());
        Files.createDirectories(classes.resolve("demo"));
        Path echoSource = tempDir.resolve("EchoDemo.java");
        Path sleepSource = tempDir.resolve("SleepDemo.java");
        Files.writeString(echoSource, ECHO_SOURCE, StandardCharsets.UTF_8);
        Files.writeString(sleepSource, SLEEP_SOURCE, StandardCharsets.UTF_8);

        JavaCompiler compiler = ToolProvider.getSystemJavaCompiler();
        assertNotNull(compiler, "测试需要 JDK（而非 JRE）");
        int exit = compiler.run(null, null, null,
                "-encoding", "UTF-8",
                "-classpath", System.getProperty("java.class.path"),
                "-d", classes.toString(),
                echoSource.toString(),
                sleepSource.toString());
        assertEquals(0, exit, "测试插件编译失败");
        return classes;
    }

    private String text(McpSchema.CallToolResult result) {
        return ((McpSchema.TextContent) result.content().get(0)).text();
    }

    private void setField(Object target, String name, Object value) throws Exception {
        Field field = target.getClass().getDeclaredField(name);
        field.setAccessible(true);
        field.set(target, value);
    }
}
