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
import cn.xjbpm.rule.properties.RuleProperties;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Random;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 插件 ZIP 解析：流式解压上限、路径校验、压缩炸弹与类名校验
 */
class PluginLoaderZipSecurityTest {

    @TempDir
    Path tempDir;

    private PluginLoader loader() {
        return loader(new PluginProperties());
    }

    private PluginLoader loader(PluginProperties properties) {
        return new PluginLoader(new RuleProperties(), properties, new ObjectMapper());
    }

    @Test
    void parsesValidPluginZip() throws Exception {
        PluginLoader.PluginParseResult result = loader().parseZip(zip(validEntries()));

        assertThat(result.getManifest().getName()).isEqualTo("demo");
        assertThat(result.getToolDefinitions()).hasSize(1);
        assertThat(result.getToolSources()).containsKey("demo.HelloTool.java");
        assertThat(result.getTestCases()).containsKey("happy.json");
    }

    @Test
    void rejectsRelativeTraversalEntry() throws Exception {
        Map<String, byte[]> entries = new LinkedHashMap<>(validEntries());
        entries.put("../evil.json", "{}".getBytes(StandardCharsets.UTF_8));

        assertThatThrownBy(() -> loader().parseZip(zip(entries)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("路径非法");
    }

    @Test
    void rejectsAbsoluteEntry() throws Exception {
        Map<String, byte[]> entries = new LinkedHashMap<>(validEntries());
        entries.put("/etc/passwd", "x".getBytes(StandardCharsets.UTF_8));

        assertThatThrownBy(() -> loader().parseZip(zip(entries)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("路径非法");
    }

    @Test
    void rejectsEntryLargerThanLimit() throws Exception {
        PluginProperties properties = new PluginProperties();
        properties.setZipMaxEntryKb(512);
        PluginLoader loader = loader(properties);
        Map<String, byte[]> entries = new LinkedHashMap<>(validEntries());
        entries.put("src/main/java/Huge.java", randomBytes(700 * 1024));

        assertThatThrownBy(() -> loader.parseZip(zip(entries)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("超过限制");
    }

    @Test
    void rejectsSuspiciousCompressionRatio() throws Exception {
        PluginProperties properties = new PluginProperties();
        properties.setZipMaxEntryKb(10 * 1024);
        PluginLoader loader = loader(properties);
        Map<String, byte[]> entries = new LinkedHashMap<>(validEntries());
        entries.put("src/main/java/Bomb.java", new byte[2 * 1024 * 1024]);

        assertThatThrownBy(() -> loader.parseZip(zip(entries)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("压缩比");
    }

    @Test
    void rejectsTooManyEntries() throws Exception {
        PluginProperties properties = new PluginProperties();
        properties.setZipMaxEntries(3);
        PluginLoader loader = loader(properties);
        Map<String, byte[]> entries = new LinkedHashMap<>(validEntries());
        entries.put("assets/a.txt", new byte[1]);
        entries.put("assets/b.txt", new byte[1]);

        assertThatThrownBy(() -> loader.parseZip(zip(entries)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("条目数");
    }

    @Test
    void rejectsTotalSizeBeyondLimit() throws Exception {
        PluginProperties properties = new PluginProperties();
        properties.setZipMaxTotalKb(4 * 1024);
        PluginLoader loader = loader(properties);
        Map<String, byte[]> entries = new LinkedHashMap<>(validEntries());
        entries.put("src/main/java/A.java", randomBytes(3 * 1024 * 1024));
        entries.put("src/main/java/B.java", randomBytes(3 * 1024 * 1024));

        assertThatThrownBy(() -> loader.parseZip(zip(entries)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("总大小");
    }

    @Test
    void rejectsClassNameWithTraversal() throws Exception {
        Map<String, byte[]> entries = new LinkedHashMap<>();
        entries.put("plugin.json", "{\"name\":\"demo\",\"tools\":[\"hello\"]}".getBytes(StandardCharsets.UTF_8));
        entries.put("tools/hello.json",
                "{\"name\":\"hello\",\"className\":\"demo/../../Evil\"}".getBytes(StandardCharsets.UTF_8));

        assertThatThrownBy(() -> loader().parseZip(zip(entries)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("className 不合法");
    }

    private Map<String, byte[]> validEntries() {
        Map<String, byte[]> entries = new LinkedHashMap<>();
        entries.put("plugin.json", "{\"name\":\"demo\",\"tools\":[\"hello\"]}".getBytes(StandardCharsets.UTF_8));
        entries.put("tools/hello.json",
                "{\"name\":\"hello\",\"className\":\"demo.HelloTool\"}".getBytes(StandardCharsets.UTF_8));
        entries.put("src/main/java/HelloTool.java",
                "package demo; public class HelloTool {}".getBytes(StandardCharsets.UTF_8));
        entries.put("test-cases/happy.json", "{}".getBytes(StandardCharsets.UTF_8));
        return entries;
    }

    private Path zip(Map<String, byte[]> entries) throws IOException {
        Path file = tempDir.resolve("plugin-" + System.nanoTime() + ".zip");
        try (ZipOutputStream zos = new ZipOutputStream(Files.newOutputStream(file))) {
            for (Map.Entry<String, byte[]> entry : entries.entrySet()) {
                zos.putNextEntry(new ZipEntry(entry.getKey()));
                zos.write(entry.getValue());
                zos.closeEntry();
            }
        }
        return file;
    }

    private byte[] randomBytes(int size) {
        byte[] bytes = new byte[size];
        new Random(42).nextBytes(bytes);
        return bytes;
    }
}
