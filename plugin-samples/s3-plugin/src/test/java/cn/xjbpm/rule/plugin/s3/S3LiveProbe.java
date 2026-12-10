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

package cn.xjbpm.rule.plugin.s3;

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
import java.util.Set;

/**
 * 联调探针（不随插件打包）：用本地属性文件里的真实凭据跑一遍只读链路。
 * <p>
 * 用法：
 *
 * <pre>
 * # s3-live.properties 放在工作目录或通过参数指定；不要把凭据贴进对话或提交到仓库
 * java -cp target/test-classes cn.xjbpm.rule.plugin.s3.S3LiveProbe [s3-live.properties] [--write]
 * </pre>
 *
 * 默认只执行 buckets → objects → stat → get（文本内联 / 二进制只打印已生成预签名 URL）。
 * 加 {@code --write} 才会在 {@code __xj_probe/} 前缀下写一个小对象并立即删除同一个 Key。
 */
public final class S3LiveProbe {

    private static final Set<String> TEXT_EXTENSIONS =
            Set.of("txt", "log", "md", "json", "xml", "csv", "yml", "yaml", "ini", "conf",
                    "properties", "html", "htm", "js", "ts", "java", "py", "sql", "sh");

    public static void main(String[] args) throws Exception {
        List<String> arguments = new ArrayList<>(Arrays.asList(args));
        boolean write = arguments.remove("--write");
        Path file = Path.of(arguments.isEmpty() ? "s3-live.properties" : arguments.get(0));
        if (!Files.isRegularFile(file)) {
            System.out.println("未找到属性文件：" + file.toAbsolutePath());
            System.out.println("请创建 s3-live.properties，内容示例：");
            System.out.println("""
                    provider=aliyun
                    region=cn-hangzhou
                    endpoint=
                    addressingStyle=
                    accessKeyId=你的AK
                    accessKeySecret=你的SK
                    sessionToken=
                    bucket=your-bucket
                    prefix=
                    """);
            System.out.println("凭据只写在这个本地文件里，不要粘贴到对话中。");
            return;
        }

        Properties props = new Properties();
        try (var reader = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
            props.load(reader);
        }

        Map<String, Object> row = new LinkedHashMap<>();
        row.put("name", "probe");
        row.put("provider", require(props, "provider"));
        row.put("region", require(props, "region"));
        putIfPresent(row, "endpoint", props.getProperty("endpoint"));
        putIfPresent(row, "addressingStyle", props.getProperty("addressingStyle"));
        row.put("accessKeyId", require(props, "accessKeyId"));
        row.put("accessKeySecret", require(props, "accessKeySecret"));
        putIfPresent(row, "sessionToken", props.getProperty("sessionToken"));
        row.put("allowWrite", write);

        Map<String, Object> config = new LinkedHashMap<>();
        config.put("instances", List.of(row));
        config.put("debug", Boolean.parseBoolean(props.getProperty("debug", "false")));

        ObjectTool tool = new ObjectTool();
        tool.configure(config);

        String bucket = require(props, "bucket");
        String prefix = props.getProperty("prefix", "").trim();

        int failures = 0;
        try {
            Map<String, Object> buckets = call(tool, "action", "buckets");
            System.out.println("[buckets] count=" + buckets.get("count")
                    + " truncated=" + buckets.get("truncated"));
            List<?> bucketItems = (List<?>) buckets.get("buckets");
            for (int i = 0; i < Math.min(10, bucketItems.size()); i++) {
                System.out.println("  - " + ((Map<?, ?>) bucketItems.get(i)).get("name"));
            }

            Map<String, Object> listed = call(tool, "action", "objects", "bucket", bucket,
                    "prefix", prefix, "delimiter", "", "maxKeys", 10);
            System.out.println("[objects] count=" + listed.get("count")
                    + " truncated=" + listed.get("isTruncated"));
            List<?> objects = (List<?>) listed.get("objects");
            String sampleKey = null;
            for (int i = 0; i < Math.min(10, objects.size()); i++) {
                Map<?, ?> item = (Map<?, ?>) objects.get(i);
                System.out.println("  - " + item.get("key") + "  " + item.get("size") + "B");
                if (sampleKey == null) {
                    sampleKey = String.valueOf(item.get("key"));
                }
            }

            if (sampleKey == null) {
                System.out.println("[sample] 前缀下没有对象，跳过 stat/get");
            } else {
                Map<String, Object> stat = call(tool, "action", "stat", "bucket", bucket, "key", sampleKey);
                System.out.println("[stat] " + sampleKey + " size=" + stat.get("size")
                        + " type=" + stat.get("contentType") + " etag=" + stat.get("etag")
                        + " modified=" + stat.get("lastModified"));

                if (looksText(sampleKey)) {
                    Map<String, Object> got = call(tool, "action", "get", "bucket", bucket,
                            "key", sampleKey, "length", 1024);
                    String text = String.valueOf(got.get("text"));
                    System.out.println("[get] bytes=" + got.get("bytes")
                            + " truncated=" + got.get("truncated")
                            + " nextOffset=" + got.get("nextOffset"));
                    System.out.println("  >>> " + text.replace("\n", "\n  >>> "));
                } else {
                    Map<String, Object> got = call(tool, "action", "get", "bucket", bucket, "key", sampleKey);
                    System.out.println("[get] 二进制对象已生成预签名下载地址（不打印签名）："
                            + got.get("fileName") + " " + got.get("size") + "B");
                }
            }

            if (write) {
                String key = "__xj_probe/probe-" + System.currentTimeMillis() + ".txt";
                String content = "s3-plugin probe\n";
                Map<String, Object> put = call(tool, "action", "put", "bucket", bucket, "key", key,
                        "content", content, "confirm", true);
                System.out.println("[put] " + key + " etag=" + put.get("etag") + " size=" + put.get("size"));

                Map<String, Object> deleted = call(tool, "action", "delete", "bucket", bucket,
                        "key", key, "confirm", true);
                System.out.println("[delete] " + deleted.get("deleted"));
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

    private static boolean looksText(String key) {
        int dot = key.lastIndexOf('.');
        return dot >= 0 && TEXT_EXTENSIONS.contains(key.substring(dot + 1).toLowerCase(Locale.ROOT));
    }

    private static Map<String, Object> call(ObjectTool tool, Object... kv) {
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

    private S3LiveProbe() {
    }
}
