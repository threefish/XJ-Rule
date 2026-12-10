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

import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/**
 * 插件打包工具：把插件工程打包成可上传的 ZIP。
 * <p>
 * 用法：在插件目录运行
 * <pre>
 * javac -encoding UTF-8 -d target/test-classes src/test/java/cn/xjbpm/rule/plugin/build/PluginPackager.java
 * java -cp target/test-classes cn.xjbpm.rule.plugin.build.PluginPackager
 * </pre>
 * 或指定目录：java ...PluginPackager /path/to/my-plugin
 * <p>
 * ZIP 会包含 plugin.json、tools/、src/main/java/、test-cases/，
 * 以及 pom.xml、README.md、Skill.md、config.example.json（存在时），方便导出后继续开发。
 * 宿主解析时只读取 plugin.json、tools、src/main/java 和 test-cases，多余文件会被忽略。
 */
public class PluginPackager {

    /** 根目录需要一并打包的说明文件 */
    private static final List<String> ROOT_DOCS = List.of(
            "pom.xml", "README.md", "Skill.md", "config.example.json");

    public static void main(String[] args) {
        String pluginDir = args.length > 0 ? args[0] : ".";
        try {
            Path pluginPath = Paths.get(pluginDir).toAbsolutePath().normalize();
            if (!Files.isDirectory(pluginPath)) {
                System.err.println("错误: 目录不存在或不是目录: " + pluginPath);
                System.exit(1);
            }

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

            createZip(pluginPath, outputZip);

            System.out.println("打包完成: " + outputZip);
            System.out.println("文件大小: " + Files.size(outputZip) / 1024 + " KB");
        } catch (Exception e) {
            System.err.println("打包失败: " + e.getMessage());
            e.printStackTrace();
            System.exit(1);
        }
    }

    private static String extractPluginName(Path pluginJsonPath) throws IOException {
        String content = Files.readString(pluginJsonPath);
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

    private static void createZip(Path rootDir, Path outputZip) throws IOException {
        try (FileOutputStream fos = new FileOutputStream(outputZip.toFile());
             ZipOutputStream zos = new ZipOutputStream(fos)) {

            addFileToZip(rootDir, rootDir.resolve("plugin.json"), "", zos);

            Path toolsDir = rootDir.resolve("tools");
            if (Files.isDirectory(toolsDir)) {
                addDirectoryToZip(toolsDir, "tools", zos);
            }

            Path srcJavaDir = rootDir.resolve("src/main/java");
            if (Files.isDirectory(srcJavaDir)) {
                addSourceDirectoryToZip(srcJavaDir, "src/main/java", zos);
            }

            Path testCasesDir = rootDir.resolve("test-cases");
            if (Files.isDirectory(testCasesDir)) {
                addDirectoryToZip(testCasesDir, "test-cases", zos);
            }

            for (String doc : ROOT_DOCS) {
                addFileToZip(rootDir, rootDir.resolve(doc), "", zos);
            }
        }
    }

    private static void addFileToZip(Path rootDir, Path filePath, String zipPath, ZipOutputStream zos)
            throws IOException {
        if (!Files.exists(filePath)) {
            return;
        }
        String entryName = zipPath.isEmpty()
                ? rootDir.relativize(filePath).toString().replace('\\', '/')
                : zipPath + "/" + filePath.getFileName();

        System.out.println("  添加: " + entryName);
        zos.putNextEntry(new ZipEntry(entryName));
        try (FileInputStream fis = new FileInputStream(filePath.toFile())) {
            byte[] buffer = new byte[8192];
            int len;
            while ((len = fis.read(buffer)) > 0) {
                zos.write(buffer, 0, len);
            }
        }
        zos.closeEntry();
    }

    private static void addDirectoryToZip(Path dirPath, String zipPath, ZipOutputStream zos) throws IOException {
        if (!Files.isDirectory(dirPath)) {
            return;
        }
        try (var stream = Files.list(dirPath)) {
            for (Path child : stream.toList()) {
                if (Files.isDirectory(child)) {
                    addDirectoryToZip(child, zipPath + "/" + child.getFileName(), zos);
                } else {
                    addFileToZip(child.getParent(), child, zipPath, zos);
                }
            }
        }
    }

    /**
     * 添加源码目录，排除 PluginTool.java 接口副本（运行时由宿主提供）。
     */
    private static void addSourceDirectoryToZip(Path srcJavaDir, String zipPath, ZipOutputStream zos)
            throws IOException {
        try (var stream = Files.walk(srcJavaDir)) {
            for (Path filePath : stream.filter(Files::isRegularFile).toList()) {
                String relativePath = srcJavaDir.relativize(filePath).toString().replace('\\', '/');
                if (relativePath.equals("cn/xjbpm/rule/plugin/api/PluginTool.java")) {
                    System.out.println("  跳过: " + zipPath + "/" + relativePath);
                    continue;
                }
                String entryName = zipPath + "/" + relativePath;
                System.out.println("  添加: " + entryName);
                zos.putNextEntry(new ZipEntry(entryName));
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
