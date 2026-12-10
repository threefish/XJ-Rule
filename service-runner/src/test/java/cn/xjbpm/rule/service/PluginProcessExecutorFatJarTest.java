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

import cn.xjbpm.rule.plugin.worker.PluginWorkerMain;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * fat jar 部署下 worker 子进程的启动方式：-jar 重新进入应用并转 worker，而不是 -cp
 */
class PluginProcessExecutorFatJarTest {

    @TempDir
    Path tempDir;

    private final PluginProcessExecutor executor = new PluginProcessExecutor(new ObjectMapper());

    @Test
    void detectsSpringBootFatJar() throws IOException {
        Path jar = jar("app.jar", true);

        assertThat(executor.detectFatJar(jar.toString()))
                .isEqualTo(jar.toAbsolutePath().normalize().toString());
    }

    @Test
    void ignoresJarWithoutWorkerClassAndDirectories() throws IOException {
        Path plainJar = jar("plain.jar", false);

        assertThat(executor.detectFatJar(plainJar.toString())).isNull();
        assertThat(executor.detectFatJar(tempDir.toString())).isNull();
        assertThat(executor.detectFatJar("a:b:c")).isNull();
    }

    @Test
    void detectsMultiModuleFatJarWithWorkerInLibJar() throws IOException {
        Path jar = multiModuleJar("multi-module.jar", true);

        assertThat(executor.detectFatJar(jar.toString()))
                .isEqualTo(jar.toAbsolutePath().normalize().toString());
    }

    @Test
    void ignoresMultiModuleJarWithoutWorkerInLibJars() throws IOException {
        Path jar = multiModuleJar("no-worker-in-lib.jar", false);

        assertThat(executor.detectFatJar(jar.toString())).isNull();
    }

    @Test
    void fatJarCommandUsesBootstrapInsteadOfClasspathArgFile() {
        List<String> command = executor.buildCommand(tempDir.resolve("worker.args"), "/opt/app.jar");

        assertThat(command.subList(command.size() - 3, command.size()))
                .containsExactly("-D" + PluginWorkerMain.BOOTSTRAP_PROPERTY + "=true", "-jar", "/opt/app.jar");
        assertThat(command).doesNotContain("cn.xjbpm.rule.plugin.worker.PluginWorkerMain");
        assertThat(command).noneMatch(part -> part.startsWith("@"));
    }

    @Test
    void classpathCommandStillUsesArgFile() {
        List<String> command = executor.buildCommand(tempDir.resolve("worker.args"), null);

        assertThat(command.get(command.size() - 2)).startsWith("@");
        assertThat(command.get(command.size() - 1)).isEqualTo("cn.xjbpm.rule.plugin.worker.PluginWorkerMain");
    }

    private Path jar(String name, boolean withWorkerClass) throws IOException {
        Path jar = tempDir.resolve(name);
        try (ZipOutputStream zos = new ZipOutputStream(Files.newOutputStream(jar))) {
            if (withWorkerClass) {
                zos.putNextEntry(new ZipEntry(
                        "BOOT-INF/classes/cn/xjbpm/rule/plugin/worker/PluginWorkerMain.class"));
                zos.write(1);
                zos.closeEntry();
            }
            zos.putNextEntry(new ZipEntry("META-INF/MANIFEST.MF"));
            zos.write("Manifest-Version: 1.0\n".getBytes(StandardCharsets.UTF_8));
            zos.closeEntry();
        }
        return jar;
    }

    private Path multiModuleJar(String name, boolean withWorkerClass) throws IOException {
        Path jar = tempDir.resolve(name);
        try (ZipOutputStream zos = new ZipOutputStream(Files.newOutputStream(jar))) {
            zos.putNextEntry(new ZipEntry("BOOT-INF/lib/service-rule-0.0.1-SNAPSHOT.jar"));
            zos.write(moduleJar(withWorkerClass));
            zos.closeEntry();
            zos.putNextEntry(new ZipEntry("BOOT-INF/lib/other-lib.jar"));
            zos.write(moduleJar(false));
            zos.closeEntry();
            zos.putNextEntry(new ZipEntry("META-INF/MANIFEST.MF"));
            zos.write("Manifest-Version: 1.0\n".getBytes(StandardCharsets.UTF_8));
            zos.closeEntry();
        }
        return jar;
    }

    private byte[] moduleJar(boolean withWorkerClass) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (ZipOutputStream zos = new ZipOutputStream(out)) {
            if (withWorkerClass) {
                zos.putNextEntry(new ZipEntry(
                        "cn/xjbpm/rule/plugin/worker/PluginWorkerMain.class"));
                zos.write(1);
                zos.closeEntry();
            }
            zos.putNextEntry(new ZipEntry("META-INF/MANIFEST.MF"));
            zos.write("Manifest-Version: 1.0\n".getBytes(StandardCharsets.UTF_8));
            zos.closeEntry();
        }
        return out.toByteArray();
    }
}
