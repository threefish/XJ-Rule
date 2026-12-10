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

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 插件编译 classpath：fat jar 下宿主类不在 java.class.path 时也能解析 PluginTool
 */
class PluginLoaderCompileClasspathTest {

    @TempDir
    Path tempDir;

    private static final String HELLO_TOOL_SOURCE = """
            package demo;

            import cn.xjbpm.rule.plugin.api.PluginTool;
            import java.util.Map;

            public class HelloTool implements PluginTool {
                @Override
                public Object execute(Map<String, Object> args) {
                    return Map.of("ok", true);
                }
            }
            """;

    private PluginLoader loader(PluginProperties properties) {
        RuleProperties ruleProperties = new RuleProperties();
        ruleProperties.setAttachmentPath(tempDir.toString());
        return new PluginLoader(ruleProperties, properties, new ObjectMapper());
    }

    @Test
    void compilesWhenClasspathHasNoHostClasses() throws Exception {
        // 模拟 fat jar / 未配置展开 classpath：目录里没有任何宿主类
        Path emptyClasspath = Files.createDirectories(tempDir.resolve("empty-classpath"));
        PluginProperties properties = new PluginProperties();
        properties.setWorkerClasspath(emptyClasspath.toString());
        PluginLoader loader = loader(properties);

        Path classesDir = loader.compilePlugin("demo", Map.of("demo.HelloTool.java", HELLO_TOOL_SOURCE));

        assertThat(classesDir.resolve("demo/HelloTool.class")).exists();
        assertThat(loader.getPluginDir("demo")
                .resolve("api-classes/cn/xjbpm/rule/plugin/api/PluginTool.class")).exists();
    }

    @Test
    void compilesWithJavaClassPathFallback() throws Exception {
        PluginLoader loader = loader(new PluginProperties());

        Path classesDir = loader.compilePlugin("demo", Map.of("demo.HelloTool.java", HELLO_TOOL_SOURCE));

        assertThat(classesDir.resolve("demo/HelloTool.class")).exists();
    }
}
