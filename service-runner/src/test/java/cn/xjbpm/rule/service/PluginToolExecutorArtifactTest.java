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

import cn.xjbpm.rule.properties.PluginProperties;
import io.modelcontextprotocol.spec.McpSchema;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.ArgumentCaptor;

import javax.tools.JavaCompiler;
import javax.tools.ToolProvider;
import java.io.IOException;
import java.lang.reflect.Field;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 插件产出目录注入、登记时机与清理
 */
class PluginToolExecutorArtifactTest {

    private static final String PLUGIN_KEY = "demo";
    private static final String TOOL_NAME = "artifact_tool";

    private static final String SOURCE = """
            package demo;

            import cn.xjbpm.rule.plugin.api.PluginTool;
            import java.nio.charset.StandardCharsets;
            import java.nio.file.Files;
            import java.nio.file.Path;
            import java.nio.file.Paths;
            import java.util.LinkedHashMap;
            import java.util.Map;

            public class ArtifactTool implements PluginTool {

                private String artifactDir;

                @Override
                public void configure(Map<String, Object> config) {
                    this.artifactDir = (String) config.get("__artifactDir");
                }

                @Override
                public Object execute(Map<String, Object> args) throws Exception {
                    if (artifactDir == null) {
                        throw new IllegalStateException("__artifactDir 未注入");
                    }
                    Files.writeString(Paths.get(artifactDir, "demo.txt"), "artifact-body", StandardCharsets.UTF_8);
                    Object marker = args.get("marker");
                    if (marker != null) {
                        Files.writeString(Path.of(marker.toString()), artifactDir, StandardCharsets.UTF_8);
                    }
                    if (Boolean.TRUE.equals(args.get("fail"))) {
                        throw new IllegalStateException("boom");
                    }
                    Map<String, Object> out = new LinkedHashMap<>();
                    out.put("ok", true);
                    return out;
                }
            }
            """;

    @TempDir
    Path tempDir;

    private PluginConfigService configService;
    private ChatFileAttachmentService attachmentService;
    private PluginToolExecutor executor;

    @BeforeEach
    void setUp() throws Exception {
        configService = mock(PluginConfigService.class);
        when(configService.runtime(PLUGIN_KEY))
                .thenReturn(new PluginRuntimeConfig(Map.of(), List.of(), List.of()));
        attachmentService = mock(ChatFileAttachmentService.class);

        executor = new PluginToolExecutor();
        PluginProperties properties = new PluginProperties();
        properties.setIsolation("in-jvm");
        properties.setExecuteTimeoutSeconds(10);
        setField(executor, "pluginProperties", properties);
        setField(executor, "pluginConfigService", configService);
        setField(executor, "chatFileAttachmentService", attachmentService);
        executor.loadPlugin(PLUGIN_KEY, compilePlugin(), Map.of(TOOL_NAME, "demo.ArtifactTool"));
        SessionContext.setSessionId("session-artifact");
    }

    @AfterEach
    void tearDown() {
        SessionContext.clear();
        executor.shutdownExecutor();
    }

    @Test
    void injectsArtifactDirAndRegistersFilesBeforeCleanup() throws Exception {
        ArgumentCaptor<Path> dirCaptor = ArgumentCaptor.forClass(Path.class);
        doAnswer(invocation -> {
            Path dir = invocation.getArgument(1);
            assertThat(Files.exists(dir.resolve("demo.txt"))).isTrue();
            assertThat(Files.readString(dir.resolve("demo.txt"))).isEqualTo("artifact-body");
            return null;
        }).when(attachmentService).attachGeneratedArtifacts(anyMap(), dirCaptor.capture(), eq("session-artifact"));

        McpSchema.CallToolResult result = executor.execute(PLUGIN_KEY, TOOL_NAME, Map.of());

        assertThat(result.isError()).isFalse();
        verify(attachmentService).attachGeneratedFiles(anyMap(), anyMap(), eq("session-artifact"));
        assertThat(dirCaptor.getAllValues()).hasSize(1);
        assertThat(Files.exists(dirCaptor.getValue())).isFalse();
    }

    @Test
    void cleansArtifactDirWhenPluginThrows() throws Exception {
        Path marker = tempDir.resolve("marker.txt");
        McpSchema.CallToolResult result = executor.execute(PLUGIN_KEY, TOOL_NAME,
                Map.of("fail", true, "marker", marker.toString()));

        assertThat(result.isError()).isTrue();
        verify(attachmentService, never()).attachGeneratedArtifacts(anyMap(), any(), anyString());
        Path dir = Path.of(Files.readString(marker));
        assertThat(Files.exists(dir)).isFalse();
    }

    private Path compilePlugin() throws IOException {
        Path classesDir = tempDir.resolve("classes");
        Files.createDirectories(classesDir.resolve("demo"));
        Path sourceFile = tempDir.resolve("ArtifactTool.java");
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

    private void setField(PluginToolExecutor target, String name, Object value) throws Exception {
        Field field = PluginToolExecutor.class.getDeclaredField(name);
        field.setAccessible(true);
        field.set(target, value);
    }
}
