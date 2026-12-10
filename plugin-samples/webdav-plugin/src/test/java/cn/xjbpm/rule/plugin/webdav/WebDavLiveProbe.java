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

package cn.xjbpm.rule.plugin.webdav;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;

/**
 * 联调探针（不随插件打包）：用本地属性文件里的真实地址与凭据跑一遍只读链路。
 * <p>
 * 用法：
 *
 * <pre>
 * # webdav-live.properties 放在工作目录或通过参数指定；不要把密码贴进对话或提交到仓库
 * java -cp target/test-classes cn.xjbpm.rule.plugin.webdav.WebDavLiveProbe [webdav-live.properties] [--write]
 * </pre>
 *
 * 默认只执行 list → stat → get（文本内联 / 二进制只打印落盘文件名）。
 * 加 {@code --write} 才会在 {@code __xj_probe/} 目录下写一个文本文件并立即删除。
 */
public final class WebDavLiveProbe {

    private static final int LIVE_TIMEOUT_BUDGET = 60;

    public static void main(String[] args) throws Exception {
        List<String> arguments = new ArrayList<>(Arrays.asList(args));
        boolean write = arguments.remove("--write");
        Path file = Path.of(arguments.isEmpty() ? "webdav-live.properties" : arguments.get(0));
        if (!Files.isRegularFile(file)) {
            System.out.println("未找到属性文件：" + file.toAbsolutePath());
            System.out.println("请创建 webdav-live.properties，内容示例：");
            System.out.println("""
                    url=https://cloud.example.com/remote.php/dav/files/alice
                    username=alice
                    password=应用密码
                    basePath=
                    samplePath=Documents/报表.txt
                    allowHttpEndpoint=false
                    insecureSkipTlsVerify=false
                    debug=false
                    """);
            System.out.println("凭据只写在这个本地文件里，不要粘贴到对话中。");
            return;
        }

        Properties props = new Properties();
        try (var reader = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
            props.load(reader);
        }

        Path artifacts = Files.createTempDirectory("webdav-probe-");
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("name", "probe");
        row.put("url", require(props, "url"));
        putIfPresent(row, "username", props.getProperty("username"));
        putIfPresent(row, "password", props.getProperty("password"));
        putIfPresent(row, "basePath", props.getProperty("basePath"));
        row.put("allowWrite", write);
        row.put("insecureSkipTlsVerify",
                Boolean.parseBoolean(props.getProperty("insecureSkipTlsVerify", "false")));

        Map<String, Object> config = new LinkedHashMap<>();
        config.put("instances", List.of(row));
        config.put("requestTimeoutSeconds", LIVE_TIMEOUT_BUDGET);
        config.put("allowHttpEndpoint", Boolean.parseBoolean(props.getProperty("allowHttpEndpoint", "false")));
        config.put("debug", Boolean.parseBoolean(props.getProperty("debug", "false")));
        config.put("__artifactDir", artifacts.toString());

        ResourceTool tool = new ResourceTool();
        tool.configure(config);

        String sample = props.getProperty("samplePath", "").trim();
        int failures = 0;
        try {
            Map<String, Object> listed = call(tool, "action", "list", "maxEntries", 50);
            System.out.println("[list] count=" + listed.get("count")
                    + " truncated=" + listed.get("truncated"));
            List<?> entries = (List<?>) listed.get("entries");
            for (int i = 0; i < Math.min(10, entries.size()); i++) {
                Map<?, ?> item = (Map<?, ?>) entries.get(i);
                System.out.println("  - " + item.get("path")
                        + (Boolean.TRUE.equals(item.get("isDirectory")) ? "/" : "  " + item.get("size") + "B")
                        + "  " + item.get("lastModified"));
            }
            if (sample.isEmpty() && !entries.isEmpty()) {
                sample = String.valueOf(((Map<?, ?>) entries.get(0)).get("path"));
            }

            if (sample.isEmpty()) {
                System.out.println("[sample] 目录为空，跳过 stat/get");
            } else {
                Map<String, Object> stat = call(tool, "action", "stat", "path", sample);
                System.out.println("[stat] " + sample + " dir=" + stat.get("isDirectory")
                        + " size=" + stat.get("size") + " type=" + stat.get("contentType")
                        + " modified=" + stat.get("lastModified"));

                if (Boolean.TRUE.equals(stat.get("isDirectory"))) {
                    Map<String, Object> inside = call(tool, "action", "list", "path", sample, "maxEntries", 20);
                    System.out.println("[list] " + sample + " count=" + inside.get("count"));
                } else if (looksText(String.valueOf(stat.get("contentType")), sample)) {
                    Map<String, Object> got = call(tool, "action", "get", "path", sample, "length", 1024);
                    String text = String.valueOf(got.get("text"));
                    System.out.println("[get] bytes=" + got.get("bytes")
                            + " truncated=" + got.get("truncated")
                            + " nextOffset=" + got.get("nextOffset"));
                    System.out.println("  >>> " + text.replace("\n", "\n  >>> "));
                } else {
                    Map<String, Object> got = call(tool, "action", "get", "path", sample);
                    System.out.println("[get] 二进制文件已落盘：" + got.get("fileName")
                            + " " + got.get("size") + "B（" + artifacts + "）");
                }
            }

            if (write) {
                String path = "__xj_probe/probe-" + System.currentTimeMillis() + ".txt";
                String content = "webdav-plugin probe\n";
                Map<String, Object> put = call(tool, "action", "put", "path", path,
                        "content", content, "confirm", true);
                System.out.println("[put] " + path + " bytes=" + put.get("bytes")
                        + " etag=" + put.get("etag"));

                Map<String, Object> deleted = call(tool, "action", "delete",
                        "paths", List.of(path), "confirm", true);
                System.out.println("[delete] deleted=" + deleted.get("deleted")
                        + " failed=" + deleted.get("failed"));
            } else {
                System.out.println("[write] 未开启 --write，本次只做只读验证");
            }
        } catch (RuntimeException e) {
            failures++;
            System.err.println("[失败] " + e.getMessage());
        }

        System.out.println();
        System.out.println(failures == 0 ? "探针执行完成" : "探针执行失败");
        if (failures > 0) {
            System.exit(1);
        }
    }

    private static String require(Properties props, String key) {
        String value = props.getProperty(key);
        if (value == null || value.trim().isEmpty()) {
            throw new IllegalArgumentException("属性文件缺少 " + key);
        }
        return value.trim();
    }

    private static void putIfPresent(Map<String, Object> row, String key, String value) {
        if (value != null && !value.trim().isEmpty()) {
            row.put(key, value.trim());
        }
    }

    private static boolean looksText(String contentType, String path) {
        if (contentType != null && contentType.toLowerCase(Locale.ROOT).startsWith("text/")) {
            return true;
        }
        int dot = path.lastIndexOf('.');
        return dot >= 0 && List.of("txt", "log", "md", "json", "xml", "csv", "yml", "yaml",
                "ini", "conf", "properties", "html", "js", "ts", "java", "py", "sql", "sh")
                .contains(path.substring(dot + 1).toLowerCase(Locale.ROOT));
    }

    private static Map<String, Object> call(ResourceTool tool, Object... kv) {
        Map<String, Object> args = new LinkedHashMap<>();
        for (int i = 0; i + 1 < kv.length; i += 2) {
            args.put(String.valueOf(kv[i]), kv[i + 1]);
        }
        try {
            Object out = tool.execute(args);
            if (!(out instanceof Map<?, ?> map)) {
                throw new IllegalStateException("返回结果不是 Map：" + out);
            }
            Map<String, Object> copy = new LinkedHashMap<>();
            map.forEach((k, v) -> copy.put(String.valueOf(k), v));
            return copy;
        } catch (RuntimeException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalStateException(e.getMessage(), e);
        }
    }

    private WebDavLiveProbe() {
    }
}
