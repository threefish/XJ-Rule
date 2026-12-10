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

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * 插件执行隔离：每插件并发名额、有界队列、超时熔断
 */
class PluginToolExecutorIsolationTest {

    private static final String PLUGIN_KEY = "demo";
    private static final String TOOL_NAME = "sleep_tool";

    private static final String SOURCE = """
            package demo;

            import cn.xjbpm.rule.plugin.api.PluginTool;
            import java.util.Map;

            public class SleepTool implements PluginTool {

                @Override
                public Object execute(Map<String, Object> args) {
                    Object value = args.get("sleepMs");
                    long sleepMs = value instanceof Number ? ((Number) value).longValue() : 0L;
                    try {
                        Thread.sleep(sleepMs);
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                        return Map.of("interrupted", true);
                    }
                    return Map.of("ok", true);
                }
            }
            """;

    @TempDir
    Path tempDir;

    private PluginConfigService configService;

    @BeforeEach
    void setUp() throws Exception {
        configService = mock(PluginConfigService.class);
        when(configService.runtime(PLUGIN_KEY))
                .thenReturn(new PluginRuntimeConfig(Map.of(), List.of(), List.of()));
    }

    @Test
    void secondCallBeyondPerPluginLimitIsRejected() throws Exception {
        PluginToolExecutor executor = executor(10, 1, 8, 64);
        try {
            Thread first = new Thread(() -> executor.execute(PLUGIN_KEY, TOOL_NAME, Map.of("sleepMs", 1500)));
            first.start();
            Thread.sleep(300);

            McpSchema.CallToolResult second = executor.execute(PLUGIN_KEY, TOOL_NAME, Map.of("sleepMs", 0));

            first.join(5000);
            assertThat(second.isError()).isTrue();
            assertThat(text(second)).contains("并发执行已达上限");
        } finally {
            executor.shutdownExecutor();
        }
    }

    @Test
    void consecutiveTimeoutsOpenBreaker() throws Exception {
        PluginToolExecutor executor = executor(1, 2, 8, 64);
        try {
            for (int i = 0; i < 2; i++) {
                McpSchema.CallToolResult timeout = executor.execute(PLUGIN_KEY, TOOL_NAME, Map.of("sleepMs", 5000));
                assertThat(timeout.isError()).isTrue();
                assertThat(text(timeout)).contains("超时");
            }

            McpSchema.CallToolResult rejected = executor.execute(PLUGIN_KEY, TOOL_NAME, Map.of("sleepMs", 0));

            assertThat(rejected.isError()).isTrue();
            assertThat(text(rejected)).contains("已暂停调用");
        } finally {
            executor.shutdownExecutor();
        }
    }

    @Test
    void saturatedQueueRejectsInsteadOfGrowing() throws Exception {
        PluginToolExecutor executor = executor(10, 5, 1, 1);
        try {
            Thread occupant = new Thread(() -> executor.execute(PLUGIN_KEY, TOOL_NAME, Map.of("sleepMs", 1500)));
            occupant.start();
            Thread.sleep(300);
            Thread queued = new Thread(() -> executor.execute(PLUGIN_KEY, TOOL_NAME, Map.of("sleepMs", 300)));
            queued.start();
            Thread.sleep(300);

            McpSchema.CallToolResult rejected = executor.execute(PLUGIN_KEY, TOOL_NAME, Map.of("sleepMs", 0));

            occupant.join(5000);
            queued.join(5000);
            assertThat(rejected.isError()).isTrue();
            assertThat(text(rejected)).contains("队列已满");
        } finally {
            executor.shutdownExecutor();
        }
    }

    private PluginToolExecutor executor(long timeoutSeconds, int perPlugin, int threads, int queue) throws Exception {
        PluginToolExecutor executor = new PluginToolExecutor();
        PluginProperties properties = new PluginProperties();
        properties.setIsolation("in-jvm");
        properties.setExecuteTimeoutSeconds((int) timeoutSeconds);
        properties.setMaxConcurrentPerPlugin(perPlugin);
        properties.setMaxThreads(threads);
        properties.setQueueCapacity(queue);
        properties.setBreakerThreshold(2);
        properties.setBreakerSeconds(30);
        setField(executor, "pluginProperties", properties);
        setField(executor, "pluginConfigService", configService);
        setField(executor, "chatFileAttachmentService", mock(ChatFileAttachmentService.class));
        executor.loadPlugin(PLUGIN_KEY, compilePlugin(), Map.of(TOOL_NAME, "demo.SleepTool"));
        return executor;
    }

    private Path compilePlugin() throws IOException {
        Path classesDir = tempDir.resolve("classes");
        Files.createDirectories(classesDir.resolve("demo"));
        Path sourceFile = tempDir.resolve("SleepTool.java");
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

    private String text(McpSchema.CallToolResult result) {
        return ((McpSchema.TextContent) result.content().get(0)).text();
    }

    private void setField(PluginToolExecutor executor, String name, Object value) throws Exception {
        Field field = PluginToolExecutor.class.getDeclaredField(name);
        field.setAccessible(true);
        field.set(executor, value);
    }
}
