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
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.tools.JavaCompiler;
import javax.tools.ToolProvider;
import java.io.IOException;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class PluginToolExecutorCacheDirTest {

    private static final String PLUGIN_KEY = "demo";
    private static final String TOOL_NAME = "cache_tool";

    private static final String SOURCE = """
            package demo;

            import cn.xjbpm.rule.plugin.api.PluginTool;
            import java.nio.charset.StandardCharsets;
            import java.nio.file.Files;
            import java.nio.file.Path;
            import java.util.Map;

            public class CacheDirTool implements PluginTool {

                private String cacheDir;

                @Override
                public void configure(Map<String, Object> config) {
                    this.cacheDir = (String) config.get("__cacheDir");
                }

                @Override
                public Object execute(Map<String, Object> args) throws Exception {
                    if (cacheDir == null) {
                        throw new IllegalStateException("__cacheDir 未注入");
                    }
                    Path dir = Path.of(cacheDir);
                    Files.writeString(dir.resolve("marker.txt"), "cached", StandardCharsets.UTF_8);
                    Object marker = args.get("marker");
                    if (marker != null) {
                        Files.writeString(Path.of(marker.toString()), cacheDir, StandardCharsets.UTF_8);
                    }
                    return Map.of("ok", true);
                }
            }
            """;

    @TempDir
    Path tempDir;

    private PluginToolExecutor executor;

    @BeforeEach
    void setUp() throws Exception {
        PluginConfigService configService = mock(PluginConfigService.class);
        when(configService.runtime(PLUGIN_KEY))
                .thenReturn(new PluginRuntimeConfig(Map.of(), java.util.List.of(), java.util.List.of()));

        executor = new PluginToolExecutor();
        PluginProperties properties = new PluginProperties();
        properties.setIsolation("in-jvm");
        properties.setExecuteTimeoutSeconds(10);
        properties.setCacheDir(tempDir.resolve("cache").toString());
        setField("pluginProperties", properties);
        setField("pluginConfigService", configService);
        setField("chatFileAttachmentService", mock(ChatFileAttachmentService.class));
        executor.loadPlugin(PLUGIN_KEY, compilePlugin(), Map.of(TOOL_NAME, "demo.CacheDirTool"));
    }

    @AfterEach
    void tearDown() {
        SessionContext.clear();
        executor.shutdownExecutor();
    }

    @Test
    void cacheDirIsStablePerSessionAndIsolatedAcrossSessions() throws Exception {
        SessionContext.setSessionId("session-a");
        Path markerA = tempDir.resolve("path-a.txt");
        McpSchema.CallToolResult first = executor.execute(PLUGIN_KEY, TOOL_NAME, Map.of("marker", markerA.toString()));
        assertFalse(first.isError());
        String cacheA = Files.readString(markerA);
        Path dirA = Path.of(cacheA);
        assertTrue(dirA.startsWith(tempDir.resolve("cache")));
        assertTrue(Files.exists(dirA.resolve("marker.txt")));

        SessionContext.setSessionId("session-a");
        Path markerAgain = tempDir.resolve("path-a-again.txt");
        McpSchema.CallToolResult second = executor.execute(PLUGIN_KEY, TOOL_NAME, Map.of("marker", markerAgain.toString()));
        assertFalse(second.isError());
        assertEquals(cacheA, Files.readString(markerAgain));

        SessionContext.setSessionId("session-b");
        Path markerB = tempDir.resolve("path-b.txt");
        McpSchema.CallToolResult third = executor.execute(PLUGIN_KEY, TOOL_NAME, Map.of("marker", markerB.toString()));
        assertFalse(third.isError());
        String cacheB = Files.readString(markerB);
        assertThat(cacheB).isNotEqualTo(cacheA);
    }

    @Test
    @SuppressWarnings("unchecked")
    void savedConfigCannotInjectRuntimeDirs() throws Exception {
        Method method = PluginToolExecutor.class.getDeclaredMethod(
                "configWithRuntimeDirs", Map.class, Path.class, Path.class);
        method.setAccessible(true);
        Map<String, Object> snapshot = Map.of(
                "__cacheDir", "spoofed-cache", "__artifactDir", "spoofed-artifacts", "normal", "value");
        Map<String, Object> config = (Map<String, Object>) method.invoke(executor, snapshot, null, null);
        assertFalse(config.containsKey("__cacheDir"));
        assertFalse(config.containsKey("__artifactDir"));
        assertEquals("value", config.get("normal"));
        assertThrows(UnsupportedOperationException.class, () -> config.put("normal", "changed"));
    }

    private Path compilePlugin() throws IOException {
        Path classesDir = tempDir.resolve("classes");
        Files.createDirectories(classesDir.resolve("demo"));
        Path sourceFile = tempDir.resolve("CacheDirTool.java");
        Files.writeString(sourceFile, SOURCE, StandardCharsets.UTF_8);

        JavaCompiler compiler = ToolProvider.getSystemJavaCompiler();
        assertNotNull(compiler, "测试需要 JDK（而非 JRE）");
        int exit = compiler.run(null, null, null,
                "-encoding", "UTF-8",
                "-classpath", System.getProperty("java.class.path"),
                "-d", classesDir.toString(),
                sourceFile.toString());
        assertEquals(0, exit, "测试插件编译失败");
        return classesDir;
    }

    private void setField(String name, Object value) throws Exception {
        Field field = PluginToolExecutor.class.getDeclaredField(name);
        field.setAccessible(true);
        field.set(executor, value);
    }
}
