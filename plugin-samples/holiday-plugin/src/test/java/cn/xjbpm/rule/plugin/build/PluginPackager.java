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

package cn.xjbpm.rule.plugin.build;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/**
 * 插件打包工具 - 将插件目录打包为 ZIP 文件
 * <p>
 * 用法: java cn.xjbpm.rule.plugin.build.PluginPackager [插件目录路径]
 * <p>
 * 示例:
 * - 在插件目录运行: java cn.xjbpm.rule.plugin.build.PluginPackager
 * - 指定目录: java cn.xjbpm.rule.plugin.build.PluginPackager /path/to/my-plugin
 */
public class PluginPackager {

    public static void main(String[] args) {
        // 默认使用当前工作目录
        String pluginDir = args.length > 0 ? args[0] : ".";
        try {
            Path pluginPath = Paths.get(pluginDir).toAbsolutePath().normalize();
            
            if (!Files.isDirectory(pluginPath)) {
                System.err.println("错误: 目录不存在或不是目录: " + pluginPath);
                System.exit(1);
            }

            // 读取 plugin.json 获取插件名
            Path pluginJsonPath = pluginPath.resolve("plugin.json");
            if (!Files.exists(pluginJsonPath)) {
                System.err.println("错误: 缺少 plugin.json 文件");
                System.exit(1);
            }

            String pluginName = extractPluginName(pluginJsonPath);
            Path outputZip = pluginPath.resolve(pluginName + ".zip");

            System.out.println("打包插件: " + pluginName);
            System.out.println("源目录: " + pluginPath);
            System.out.println("输出文件: " + outputZip);

            // 创建 ZIP 文件
            createZip(pluginPath, outputZip);

            long sizeKB = Files.size(outputZip) / 1024;
            System.out.println("打包完成: " + outputZip);
            System.out.println("文件大小: " + sizeKB + " KB");

        } catch (Exception e) {
            System.err.println("打包失败: " + e.getMessage());
            e.printStackTrace();
            System.exit(1);
        }
    }

    /**
     * 从 plugin.json 提取插件名称
     */
    private static String extractPluginName(Path pluginJsonPath) throws IOException {
        String content = Files.readString(pluginJsonPath);
        // 简单解析 JSON，查找 "name": "xxx"
        int nameIdx = content.indexOf("\"name\"");
        if (nameIdx < 0) {
            throw new IOException("plugin.json 中缺少 name 字段");
        }
        
        int colonIdx = content.indexOf(':', nameIdx);
        int startIdx = content.indexOf('"', colonIdx + 1);
        int endIdx = content.indexOf('"', startIdx + 1);
        
        if (startIdx < 0 || endIdx < 0) {
            throw new IOException("无法解析 plugin.json 中的 name 字段");
        }
        
        return content.substring(startIdx + 1, endIdx);
    }

    /**
     * 创建 ZIP 文件，只包含必要的文件和目录
     */
    private static void createZip(Path rootDir, Path outputZip) throws IOException {
        try (FileOutputStream fos = new FileOutputStream(outputZip.toFile());
             ZipOutputStream zos = new ZipOutputStream(fos)) {

            // 添加 plugin.json
            addFileToZip(rootDir, rootDir.resolve("plugin.json"), "", zos);

            // 添加 tools/ 目录
            Path toolsDir = rootDir.resolve("tools");
            if (Files.isDirectory(toolsDir)) {
                addDirectoryToZip(rootDir, toolsDir, "tools", zos);
            }

            // 添加 src/main/java/ 目录（排除 api/PluginTool.java）
            Path srcJavaDir = rootDir.resolve("src/main/java");
            if (Files.isDirectory(srcJavaDir)) {
                addSourceDirectoryToZip(rootDir, srcJavaDir, "src/main/java", zos);
            }

            // 添加 test-cases/ 目录
            Path testCasesDir = rootDir.resolve("test-cases");
            if (Files.isDirectory(testCasesDir)) {
                addDirectoryToZip(rootDir, testCasesDir, "test-cases", zos);
            }
        }
    }

    /**
     * 添加单个文件到 ZIP
     */
    private static void addFileToZip(Path rootDir, Path filePath, String zipPath, ZipOutputStream zos) 
            throws IOException {
        if (!Files.exists(filePath)) {
            return;
        }

        String entryName = zipPath.isEmpty() 
            ? rootDir.relativize(filePath).toString().replace('\\', '/')
            : zipPath + "/" + filePath.getFileName();

        System.out.println("  添加: " + entryName);
        
        ZipEntry entry = new ZipEntry(entryName);
        zos.putNextEntry(entry);
        
        try (FileInputStream fis = new FileInputStream(filePath.toFile())) {
            byte[] buffer = new byte[8192];
            int len;
            while ((len = fis.read(buffer)) > 0) {
                zos.write(buffer, 0, len);
            }
        }
        
        zos.closeEntry();
    }

    /**
     * 递归添加目录到 ZIP
     */
    private static void addDirectoryToZip(Path rootDir, Path dirPath, String zipPath, ZipOutputStream zos) 
            throws IOException {
        if (!Files.isDirectory(dirPath)) {
            return;
        }

        try (var stream = Files.list(dirPath)) {
            for (Path child : stream.toList()) {
                if (Files.isDirectory(child)) {
                    String childZipPath = zipPath + "/" + child.getFileName();
                    addDirectoryToZip(rootDir, child, childZipPath, zos);
                } else {
                    addFileToZip(rootDir, child, zipPath, zos);
                }
            }
        }
    }

    /**
     * 添加源码目录到 ZIP，排除 PluginTool.java 接口副本
     */
    private static void addSourceDirectoryToZip(Path rootDir, Path srcJavaDir, String zipPath, ZipOutputStream zos) 
            throws IOException {
        try (var stream = Files.walk(srcJavaDir)) {
            for (Path filePath : stream.filter(Files::isRegularFile).toList()) {
                String relativePath = srcJavaDir.relativize(filePath).toString();
                
                // 排除 PluginTool.java 接口副本
                if (relativePath.contains("cn/xjbpm/rule/plugin/api/PluginTool.java") ||
                    relativePath.contains("cn\\xjbpm\\rule\\plugin\\api\\PluginTool.java")) {
                    System.out.println("  跳过: " + zipPath + "/" + relativePath.replace('\\', '/'));
                    continue;
                }
                
                String entryName = zipPath + "/" + relativePath.replace('\\', '/');
                System.out.println("  添加: " + entryName);
                
                ZipEntry entry = new ZipEntry(entryName);
                zos.putNextEntry(entry);
                
                try (FileInputStream fis = new FileInputStream(filePath.toFile())) {
                    byte[] buffer = new byte[8192];
                    int len;
                    while ((len = fis.read(buffer)) > 0) {
                        zos.write(buffer, 0, len);
                    }
                }
                
                zos.closeEntry();
            }
        }
    }
}
