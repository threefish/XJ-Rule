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

package cn.xjbpm.rule.plugin.worker;

import cn.xjbpm.rule.plugin.api.PluginTool;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.io.BufferedReader;
import java.io.FileDescriptor;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.io.PrintStream;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 插件 worker 进程入口：不启动 Spring，常驻处理父进程发来的多次调用。
 * <p>
 * 每行一个请求：{@code {"id":1,"classesDir":"...","className":"...","config":{},"args":{}}}，
 * 回一行 {@code {"id":1,"ok":true,"result":...}}。控制指令 {@code {"op":"ping"}} / {@code {"op":"shutdown"}}。
 * <p>
 * 常驻带来两个变化：按 classesDir 缓存 ClassLoader（省去每次加载类的开销，插件重传后由父进程淘汰本进程），
 * 且 static 字段会跨调用保留；工具实例仍然每次请求新建并重新 configure，实例状态不会串。
 * 插件自己的打印一律丢弃，stdout 只留给协议。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
public final class PluginWorkerMain {

    /** fat jar 下父进程用 -jar 拉起子进程时置位，引导入口据此在 Spring 初始化前转入 worker 模式 */
    public static final String BOOTSTRAP_PROPERTY = "rule.plugin.worker.child";

    private static final ObjectMapper MAPPER = new ObjectMapper();

    /** 一个 worker 可能连续服务多个插件，缓存的 ClassLoader 需要上限，避免元空间随插件数无限增长 */
    private static final int MAX_CACHED_LOADERS = 8;

    private PluginWorkerMain() {
    }

    public static void main(String[] args) {
        // 协议输出显式用 UTF-8：System.out 在 Windows 上跟随控制台代码页（GBK），
        // 中文结果会被父进程按 UTF-8 解码成乱码
        PrintStream protocolOut = new PrintStream(
                new FileOutputStream(FileDescriptor.out), true, StandardCharsets.UTF_8);
        System.setOut(new PrintStream(OutputStream.nullOutputStream()));

        Map<String, URLClassLoader> loaders = new LinkedHashMap<>(16, 0.75f, true);
        try (BufferedReader reader = new BufferedReader(
                new InputStreamReader(System.in, StandardCharsets.UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null) {
                if (line.isBlank()) {
                    continue;
                }
                long id = 0;
                try {
                    JsonNode request = MAPPER.readTree(line);
                    id = request.path("id").asLong(0);
                    String op = request.path("op").asText("");
                    if ("ping".equals(op)) {
                        writeOk(protocolOut, id, Map.of("probe", true));
                        continue;
                    }
                    if ("shutdown".equals(op)) {
                        return;
                    }
                    writeOk(protocolOut, id, execute(loaders, request));
                } catch (Exception e) {
                    writeError(protocolOut, id, describe(e));
                }
            }
        } catch (Exception e) {
            writeError(protocolOut, 0, describe(e));
        }
    }

    private static Object execute(Map<String, URLClassLoader> loaders, JsonNode request) throws Exception {
        String className = request.path("className").asText("");
        if (className.isBlank()) {
            throw new IllegalArgumentException("className 不能为空");
        }
        String classesDir = request.path("classesDir").asText("");
        if (classesDir.isBlank()) {
            throw new IllegalArgumentException("classesDir 不能为空");
        }

        URLClassLoader loader = loaderFor(loaders, classesDir);
        Class<?> clazz = Class.forName(className, true, loader);
        if (!PluginTool.class.isAssignableFrom(clazz)) {
            throw new IllegalArgumentException("类不是 PluginTool: " + className);
        }
        PluginTool tool = (PluginTool) clazz.getDeclaredConstructor().newInstance();
        try {
            tool.configure(asMap(request.get("config")));
        } catch (Exception e) {
            throw new IllegalStateException("应用插件配置失败: " + describe(e), e);
        }
        try {
            return tool.execute(asMap(request.get("args")));
        } catch (Exception e) {
            throw new IllegalStateException("执行失败: " + describe(e), e);
        }
    }

    private static Map<String, Object> asMap(JsonNode node) {
        if (node == null || node.isNull() || !node.isObject()) {
            return Map.of();
        }
        return MAPPER.convertValue(node, new TypeReference<Map<String, Object>>() {
        });
    }

    private static URLClassLoader loaderFor(Map<String, URLClassLoader> loaders, String classesDir) throws IOException {
        URLClassLoader cached = loaders.get(classesDir);
        if (cached != null) {
            return cached;
        }
        URLClassLoader loader = new URLClassLoader(
                new URL[]{Path.of(classesDir).toUri().toURL()}, PluginWorkerMain.class.getClassLoader());
        loaders.put(classesDir, loader);
        while (loaders.size() > MAX_CACHED_LOADERS) {
            Iterator<Map.Entry<String, URLClassLoader>> iterator = loaders.entrySet().iterator();
            Map.Entry<String, URLClassLoader> eldest = iterator.next();
            iterator.remove();
            closeQuietly(eldest.getValue());
        }
        return loader;
    }

    private static void closeQuietly(URLClassLoader loader) {
        try {
            loader.close();
        } catch (IOException ignored) {
            // 淘汰失败不影响后续调用
        }
    }

    private static void writeOk(PrintStream out, long id, Object result) {
        ObjectNode node = MAPPER.createObjectNode();
        node.put("id", id);
        node.put("ok", true);
        if (result == null) {
            node.putNull("result");
        } else {
            node.set("result", MAPPER.valueToTree(result));
        }
        write(out, node);
    }

    private static void writeError(PrintStream out, long id, String message) {
        ObjectNode node = MAPPER.createObjectNode();
        node.put("id", id);
        node.put("ok", false);
        node.put("error", message == null || message.isBlank() ? "插件执行失败" : message);
        write(out, node);
    }

    private static void write(PrintStream out, JsonNode node) {
        try {
            out.println(MAPPER.writeValueAsString(node));
            out.flush();
        } catch (IOException e) {
            out.println("{\"ok\":false,\"error\":\"结果序列化失败\"}");
            out.flush();
        }
    }

    private static String describe(Throwable e) {
        String message = e.getMessage();
        return message == null || message.isBlank() ? e.getClass().getSimpleName() : message;
    }
}
