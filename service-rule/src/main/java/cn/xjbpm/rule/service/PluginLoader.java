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

import cn.xjbpm.rule.plugin.api.PluginTool;
import cn.xjbpm.rule.properties.PluginProperties;
import cn.xjbpm.rule.properties.RuleProperties;
import cn.xjbpm.rule.utils.PathSafety;
import cn.xjbpm.rule.vo.PluginVO;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;

import javax.tools.*;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.*;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipOutputStream;

/**
 * 插件加载器 — ZIP 解析、Java 编译、文件存储、导出打包
 *
 * @author 黄川 huchuc@vip.qq.com
 */
@Slf4j
@Service
public class PluginLoader {

    private final RuleProperties ruleProperties;
    private final PluginProperties pluginProperties;
    private final ObjectMapper objectMapper;

    public PluginLoader(RuleProperties ruleProperties, PluginProperties pluginProperties, ObjectMapper objectMapper) {
        this.ruleProperties = ruleProperties;
        this.pluginProperties = pluginProperties;
        this.objectMapper = objectMapper;
    }

    /** Java 类名，防止 className 里带路径分隔符把源码写到插件目录之外 */
    private static final Pattern CLASS_NAME_PATTERN =
            Pattern.compile("^[A-Za-z_$][A-Za-z0-9_$]*(\\.[A-Za-z_$][A-Za-z0-9_$]*)*$");

    /**
     * 解析上传的 ZIP 包
     */
    public PluginParseResult parseZip(MultipartFile file) throws IOException {
        Path tempDir = Files.createTempDirectory("plugin-upload-");
        try {
            Path zipPath = tempDir.resolve("plugin.zip");
            file.transferTo(zipPath.toFile());
            return parseZip(zipPath);
        } finally {
            deleteDir(tempDir);
        }
    }

    /**
     * 解析 ZIP 文件
     */
    public PluginParseResult parseZip(Path zipPath) throws IOException {
        PluginParseResult result = new PluginParseResult();
        Map<String, String> toolSources = new LinkedHashMap<>();
        Map<String, String> toolDefs = new LinkedHashMap<>();
        Map<String, String> testCaseMap = new LinkedHashMap<>();

        // 用 ZipFile 而不是 ZipInputStream：前者先读中央目录，条目声明尺寸/压缩比才是准的，
        // 压缩炸弹能在解压前被识别；读取仍然逐条目流式进行，不会把整个包读进内存
        try (ZipFile zip = new ZipFile(zipPath.toFile())) {
            Enumeration<? extends ZipEntry> entries = zip.entries();
            int entryCount = 0;
            long totalSize = 0;
            long totalLimit = pluginProperties.getZipMaxTotalKb() * 1024L;
            int maxEntries = pluginProperties.getZipMaxEntries();

            while (entries.hasMoreElements()) {
                ZipEntry entry = entries.nextElement();
                entryCount++;
                if (entryCount > maxEntries) {
                    throw new IllegalArgumentException("ZIP 条目数超过限制 (" + maxEntries + ")");
                }
                if (entry.isDirectory()) {
                    continue;
                }
                String name = normalizeEntryName(entry.getName());
                EntryType type = classify(name);
                if (type == EntryType.SKIP) {
                    continue;
                }
                checkDeclaredSizes(entry, name);
                byte[] data;
                try (InputStream in = zip.getInputStream(entry)) {
                    data = readEntry(in, name, totalLimit - totalSize);
                }
                totalSize += data.length;

                switch (type) {
                    case MANIFEST -> {
                        result.setManifestJson(new String(data, StandardCharsets.UTF_8));
                        log.info("找到插件清单: {}", name);
                    }
                    case TOOL_DEF -> {
                        String toolName = extractFileName(name);
                        toolDefs.put(toolName, new String(data, StandardCharsets.UTF_8));
                        log.debug("解析工具定义: {} -> {}", name, toolName);
                    }
                    case JAVA_SOURCE -> {
                        String fileName = extractFileName(name);
                        toolSources.put(fileName, new String(data, StandardCharsets.UTF_8));
                        log.info("解析 Java 源文件: {} -> {}", name, fileName);
                    }
                    case TEST_CASE -> {
                        String fileName = extractFileName(name);
                        testCaseMap.put(fileName, new String(data, StandardCharsets.UTF_8));
                        log.debug("解析测试用例: {} -> {}", name, fileName);
                    }
                }
            }
        }

        log.info("ZIP 解析完成: 工具定义={}个, Java源文件={}个, 测试用例={}个", 
                toolDefs.size(), toolSources.size(), testCaseMap.size());

        if (result.getManifestJson() == null) {
            throw new IllegalArgumentException("ZIP 中缺少 plugin.json 清单文件");
        }

        PluginManifest manifest = objectMapper.readValue(result.getManifestJson(), PluginManifest.class);
        result.setManifest(manifest);
        if (manifest.getConfig() != null && !manifest.getConfig().isEmpty()) {
            result.setConfigSchemaJson(objectMapper.writeValueAsString(manifest.getConfig()));
        }

        log.info("插件清单解析完成: name={}, tools={}, config={}", manifest.getName(), manifest.getTools(),
                manifest.getConfig() == null ? 0 : manifest.getConfig().size());
        log.debug("工具定义文件列表: {}", toolDefs.keySet());
        log.debug("Java 源文件列表: {}", toolSources.keySet());

        List<PluginVO.ToolDefinition> definitions = new ArrayList<>();
        for (String toolName : manifest.getTools()) {
            String jsonKey = toolName + ".json";
            String json = toolDefs.get(jsonKey);
            if (json == null) {
                log.error("找不到工具定义文件: 期望={}, 实际可用={}", jsonKey, toolDefs.keySet());
                throw new IllegalArgumentException("缺少工具定义文件: tools/" + toolName + ".json");
            }
            definitions.add(objectMapper.readValue(json, PluginVO.ToolDefinition.class));
        }
        result.setToolDefinitions(definitions);

        Map<String, String> sourceByToolName = new LinkedHashMap<>();
        for (PluginVO.ToolDefinition def : definitions) {
            String toolName = def.getName();
            String className = def.getClassName();

            log.info("处理工具: toolName={}, className={}", toolName, className);

            if (className == null || className.trim().isEmpty()) {
                log.warn("工具 {} 未配置 className，跳过源文件检查", toolName);
                continue;
            }
            className = className.trim();
            if (!CLASS_NAME_PATTERN.matcher(className).matches()) {
                throw new IllegalArgumentException("工具 className 不合法: " + className);
            }
            
            // 从完整类名提取简单类名
            String simpleClassName = className.substring(className.lastIndexOf('.') + 1) + ".java";
            log.info("查找源文件: 期望={}, 可用={}", simpleClassName, toolSources.keySet());
            
            String source = toolSources.get(simpleClassName);
            if (source == null) {
                log.error("找不到工具实现文件: 期望={}, 实际可用={}", simpleClassName, toolSources.keySet());
                throw new IllegalArgumentException("缺少工具实现文件: src/main/java/" + simpleClassName);
            }
            // key 使用完整类名（带 .java），value 是源码内容
            sourceByToolName.put(className + ".java", source);
            log.info("成功加载工具源文件: {} -> {}", simpleClassName, className);
        }
        result.setToolSources(sourceByToolName);
        result.setTestCases(testCaseMap);

        return result;
    }

    /**
     * 编译 Java 源码，返回编译输出目录路径
     */
    public Path compilePlugin(String pluginKey, Map<String, String> javaSources) throws IOException {
        JavaCompiler compiler = ToolProvider.getSystemJavaCompiler();
        if (compiler == null) {
            throw new IllegalStateException("未找到 Java 编译器，请确保使用 JDK (而非 JRE) 运行");
        }

        Path pluginDir = getPluginDir(pluginKey);
        Path sourcesDir = pluginDir.resolve("sources");
        Path classesDir = pluginDir.resolve("classes");
        Files.createDirectories(sourcesDir);
        Files.createDirectories(classesDir);

        List<Path> sourceFiles = new ArrayList<>();
        for (Map.Entry<String, String> entry : javaSources.entrySet()) {
            // key 是完整类名，可能带 .java 后缀；类名先校验再转路径，否则 "a/../../x" 会把源码写到插件目录外
            String classNameKey = entry.getKey();
            String className = classNameKey.endsWith(".java")
                    ? classNameKey.substring(0, classNameKey.length() - 5) : classNameKey;
            if (!CLASS_NAME_PATTERN.matcher(className).matches()) {
                throw new IllegalArgumentException("Java 类名不合法: " + classNameKey);
            }
            Path sourceFile = sourcesDir.resolve(className.replace('.', '/') + ".java").normalize();
            if (!sourceFile.startsWith(sourcesDir.normalize())) {
                throw new IllegalArgumentException("源码路径越界: " + classNameKey);
            }
            Files.createDirectories(sourceFile.getParent());
            Files.writeString(sourceFile, entry.getValue(), StandardCharsets.UTF_8);
            sourceFiles.add(sourceFile);
        }

        DiagnosticCollector<JavaFileObject> diagnostics = new DiagnosticCollector<>();
        StandardJavaFileManager fileManager = compiler.getStandardFileManager(diagnostics, null, StandardCharsets.UTF_8);

        Path apiClassesDir = materializeApiClasses(pluginDir);
        String classpath = compileClasspath(apiClassesDir);
        List<String> options = List.of(
                "-classpath", classpath,
                "-d", classesDir.toString(),
                "-source", "21",
                "-target", "21",
                "-encoding", "UTF-8"
        );

        Iterable<? extends JavaFileObject> compilationUnits = fileManager.getJavaFileObjectsFromPaths(sourceFiles);
        JavaCompiler.CompilationTask task = compiler.getTask(null, fileManager, diagnostics, options, null, compilationUnits);
        boolean success = task.call();
        fileManager.close();

        if (!success) {
            StringBuilder errors = new StringBuilder();
            for (Diagnostic<? extends JavaFileObject> d : diagnostics.getDiagnostics()) {
                if (d.getKind() == Diagnostic.Kind.ERROR) {
                    errors.append(String.format("行 %d: %s%n", d.getLineNumber(), d.getMessage(null)));
                }
            }
            throw new PluginCompileException("编译失败:\n" + errors);
        }

        log.info("插件 {} 编译成功，输出目录: {}", pluginKey, classesDir);
        return classesDir;
    }

    /**
     * 编译期 classpath：优先与 worker 保持一致（让插件能引用宿主 classpath 上的库），
     * 再追加释放出来的 API 字节码目录。
     * <p>
     * fat jar 部署时 java.class.path 只有 jar 本身，javac 读不到 BOOT-INF 里的
     * cn.xjbpm.rule.plugin.api，所以 API 类必须单独落盘后加入 classpath。
     */
    private String compileClasspath(Path apiClassesDir) {
        String configured = pluginProperties.getWorkerClasspath();
        String base = configured == null || configured.isBlank()
                ? System.getProperty("java.class.path")
                : configured.trim();
        if (base == null || base.isBlank()) {
            return apiClassesDir.toString();
        }
        return base + File.pathSeparator + apiClassesDir;
    }

    /**
     * 把运行期的 API 接口字节码释放到插件目录，供 javac 解析。
     * classloader 在 fat jar 下能读取嵌套资源，javac 不能，因此不能只依赖 java.class.path。
     */
    private Path materializeApiClasses(Path pluginDir) throws IOException {
        Path dir = pluginDir.resolve("api-classes");
        Path target = dir.resolve("cn/xjbpm/rule/plugin/api/PluginTool.class");
        try (InputStream in = PluginTool.class.getResourceAsStream("PluginTool.class")) {
            if (in == null) {
                throw new IOException("无法从运行环境读取 cn.xjbpm.rule.plugin.api.PluginTool，插件编译中止");
            }
            Files.createDirectories(target.getParent());
            Files.copy(in, target, StandardCopyOption.REPLACE_EXISTING);
        }
        return dir;
    }

    /**
     * 保存插件文件到磁盘
     */
    public void savePluginFiles(String pluginKey, PluginParseResult parseResult) throws IOException {
        Path pluginDir = getPluginDir(pluginKey);
        Files.createDirectories(pluginDir);

        Files.writeString(pluginDir.resolve("plugin.json"), parseResult.getManifestJson(), StandardCharsets.UTF_8);

        Path testCasesDir = pluginDir.resolve("test-cases");
        if (parseResult.getTestCases() != null && !parseResult.getTestCases().isEmpty()) {
            Files.createDirectories(testCasesDir);
            for (Map.Entry<String, String> entry : parseResult.getTestCases().entrySet()) {
                Path caseFile = PathSafety.resolveForWriteWithin(testCasesDir.toString(), entry.getKey());
                Files.writeString(caseFile, entry.getValue(), StandardCharsets.UTF_8);
            }
        }
    }

    /**
     * 删除插件文件
     */
    public void deletePluginFiles(String pluginKey) {
        try {
            Path pluginDir = getPluginDir(pluginKey);
            deleteDir(pluginDir);
            log.info("插件 {} 文件已删除", pluginKey);
        } catch (IOException e) {
            log.error("删除插件文件失败: {}", pluginKey, e);
        }
    }

    /**
     * 导出插件为 ZIP
     */
    public byte[] exportPlugin(String pluginKey, String manifestJson, Map<String, String> toolDefs,
                               Map<String, String> toolSources, Map<String, String> testCases) throws IOException {
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        try (ZipOutputStream zos = new ZipOutputStream(baos)) {
            addZipEntry(zos, "plugin.json", manifestJson);

            for (Map.Entry<String, String> entry : toolDefs.entrySet()) {
                addZipEntry(zos, "tools/" + entry.getKey() + ".json", entry.getValue());
            }

            for (Map.Entry<String, String> entry : toolSources.entrySet()) {
                addZipEntry(zos, "src/main/java/" + entry.getKey(), entry.getValue());
            }

            if (testCases != null) {
                for (Map.Entry<String, String> entry : testCases.entrySet()) {
                    addZipEntry(zos, "test-cases/" + entry.getKey(), entry.getValue());
                }
            }
        }
        return baos.toByteArray();
    }

    public Path getPluginDir(String pluginKey) {
        PathSafety.requireSimpleName(pluginKey);
        return PathSafety.resolveWithin(ruleProperties.getAttachmentPath(), "plugins/" + pluginKey);
    }

    public Path getClassesDir(String pluginKey) {
        return getPluginDir(pluginKey).resolve("classes");
    }

    private void addZipEntry(ZipOutputStream zos, String name, String content) throws IOException {
        zos.putNextEntry(new ZipEntry(name));
        zos.write(content.getBytes(StandardCharsets.UTF_8));
        zos.closeEntry();
    }

    private String extractFileName(String path) {
        int idx = path.lastIndexOf('/');
        return idx >= 0 ? path.substring(idx + 1) : path;
    }

    private EntryType classify(String name) {
        if (name.equals("plugin.json")) {
            return EntryType.MANIFEST;
        }
        if (name.matches(".*/tools/[^/]+\\.json$") || name.matches("tools/[^/]+\\.json$")) {
            return EntryType.TOOL_DEF;
        }
        if (name.matches(".*/src/main/java/.+\\.java$") || name.matches("src/main/java/.+\\.java$")) {
            return EntryType.JAVA_SOURCE;
        }
        if (name.matches(".*/test-cases/[^/]+\\.json$") || name.matches("test-cases/[^/]+\\.json$")) {
            return EntryType.TEST_CASE;
        }
        return EntryType.SKIP;
    }

    /**
     * 条目名直接参与后续解压/落盘，绝对路径、盘符、点段一律拒绝
     */
    private String normalizeEntryName(String raw) {
        String name = raw.replace('\\', '/');
        if (name.startsWith("/") || name.matches("^[A-Za-z]:.*")) {
            throw new IllegalArgumentException("ZIP 条目路径非法: " + raw);
        }
        for (String segment : name.split("/")) {
            if (segment.isEmpty() || segment.equals(".") || segment.equals("..")) {
                throw new IllegalArgumentException("ZIP 条目路径非法: " + raw);
            }
        }
        return name;
    }

    /**
     * 声明尺寸只用于提前识别 zip bomb：头部信息可以撒谎，真正的上限还是靠流式读取兜底
     */
    private void checkDeclaredSizes(ZipEntry entry, String name) {
        long declared = entry.getSize();
        long compressed = entry.getCompressedSize();
        long entryLimit = pluginProperties.getZipMaxEntryKb() * 1024L;
        if (declared > entryLimit) {
            throw new IllegalArgumentException("ZIP 条目解压后超过限制 (" + pluginProperties.getZipMaxEntryKb() + "KB): " + name);
        }
        int maxRatio = pluginProperties.getZipMaxRatio();
        if (maxRatio > 0 && declared > 1024 * 1024 && compressed > 0
                && declared / compressed > maxRatio) {
            throw new IllegalArgumentException("ZIP 条目压缩比异常（疑似压缩炸弹）: " + name);
        }
    }

    /**
     * 流式读取单个条目：readAllBytes 会先把整个条目解压进内存，
     * 一个声明 2GB 的条目在总量校验之前就能把堆打满
     */
    private byte[] readEntry(InputStream in, String name, long remaining) throws IOException {
        long maxEntryKb = pluginProperties.getZipMaxEntryKb();
        long entryLimit = maxEntryKb * 1024L;
        long limit = Math.min(entryLimit, remaining);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buffer = new byte[8192];
        long readTotal = 0L;
        int read;
        while ((read = in.read(buffer)) > 0) {
            readTotal += read;
            if (readTotal > limit) {
                throw new IllegalArgumentException(readTotal > entryLimit
                        ? "ZIP 条目解压后超过限制 (" + maxEntryKb + "KB): " + name
                        : "ZIP 解压总大小超过限制 (" + pluginProperties.getZipMaxTotalKb() + "KB)");
            }
            out.write(buffer, 0, read);
        }
        return out.toByteArray();
    }

    private enum EntryType {
        MANIFEST, TOOL_DEF, JAVA_SOURCE, TEST_CASE, SKIP
    }

    /**
     * 工具名 → 类名: baidu_search → BaiduSearch
     */
    static String toClassName(String toolName) {
        StringBuilder sb = new StringBuilder();
        boolean upper = true;
        for (char c : toolName.toCharArray()) {
            if (c == '_') {
                upper = true;
            } else {
                sb.append(upper ? Character.toUpperCase(c) : c);
                upper = false;
            }
        }
        return sb.toString();
    }

    private void deleteDir(Path dir) throws IOException {
        if (!Files.exists(dir)) return;
        Files.walkFileTree(dir, new SimpleFileVisitor<>() {
            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) throws IOException {
                Files.delete(file);
                return FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult postVisitDirectory(Path d, IOException exc) throws IOException {
                Files.delete(d);
                return FileVisitResult.CONTINUE;
            }
        });
    }

    @Data
    @NoArgsConstructor
    @AllArgsConstructor
    public static class PluginParseResult {
        private String manifestJson;
        private PluginManifest manifest;
        private List<PluginVO.ToolDefinition> toolDefinitions;
        /** toolName → Java 源码 */
        private Map<String, String> toolSources;
        /** fileName → 测试用例 JSON */
        private Map<String, String> testCases;
        /** plugin.json 中的 config 声明序列化结果 */
        private String configSchemaJson;
    }

    @Data
    @NoArgsConstructor
    @AllArgsConstructor
    public static class PluginManifest {
        private String name;
        private String displayName;
        private String version;
        private String author;
        private String description;
        private List<String> tools;
        /** 插件配置声明（properties/required） */
        private Map<String, Object> config;
    }

    public static class PluginCompileException extends RuntimeException {
        public PluginCompileException(String message) {
            super(message);
        }
    }
}
