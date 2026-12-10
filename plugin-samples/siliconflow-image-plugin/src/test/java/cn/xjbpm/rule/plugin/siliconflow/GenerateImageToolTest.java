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

package cn.xjbpm.rule.plugin.siliconflow;

import java.io.File;
import java.nio.file.Files;
import java.util.List;
import java.util.Map;

/**
 * 文生图插件测试入口。
 * <p>
 * 分两段：
 * 1. 离线自检（参数校验 + JSON 读写），无需 API Key；
 * 2. 联网用例，读取 test-cases/*.json 真实调用 SiliconFlow，仅在配置了密钥时执行。
 * <p>
 * 用法: javac -encoding UTF-8 -d target/classes src/main/java/cn/xjbpm/rule/plugin/api/PluginTool.java
 * src/main/java/cn/xjbpm/rule/plugin/siliconflow/*.java
 * && javac -encoding UTF-8 -cp target/classes -d target/test-classes
 * src/test/java/cn/xjbpm/rule/plugin/siliconflow/GenerateImageToolTest.java
 * && java -Dfile.encoding=UTF-8 -cp target/classes:target/test-classes
 * cn.xjbpm.rule.plugin.siliconflow.GenerateImageToolTest
 */
public class GenerateImageToolTest {

    private static int passCount;
    private static int failCount;

    public static void main(String[] args) throws Exception {
        System.out.println("=== 文生图插件测试 ===\n");

        runOfflineChecks();
        runNetworkCases();

        System.out.println("\n=== 测试总结 ===");
        System.out.println("通过: " + passCount);
        System.out.println("失败: " + failCount);
        System.out.println("总计: " + (passCount + failCount));
        if (failCount > 0) {
            System.exit(1);
        }
    }

    private static void runOfflineChecks() {
        System.out.println("--- 离线自检 ---");

        GenerateImageTool tool = new GenerateImageTool();
        tool.configure(Map.of());

        check("prompt 缺失时抛出 IllegalArgumentException", () -> {
            expectThrows(IllegalArgumentException.class, () -> tool.execute(Map.of()));
        });
        check("prompt 全空白时抛出 IllegalArgumentException", () -> {
            expectThrows(IllegalArgumentException.class, () -> tool.execute(Map.of("prompt", "   ")));
        });
        check("image_size 非法时抛出 IllegalArgumentException", () -> {
            expectThrows(IllegalArgumentException.class,
                    () -> tool.execute(Map.of("prompt", "cat", "image_size", "1024*1024")));
        });
        check("非 Kolors 支持的尺寸被拒绝并列出可用尺寸", () -> {
            IllegalArgumentException e = expectThrows(IllegalArgumentException.class,
                    () -> tool.execute(Map.of("prompt", "cat", "image_size", "928x1664")));
            if (!e.getMessage().contains("1024x1024")) {
                throw new AssertionError("错误信息未列出可用尺寸: " + e.getMessage());
            }
        });
        check("num_inference_steps 越界时抛出 IllegalArgumentException", () -> {
            expectThrows(IllegalArgumentException.class,
                    () -> tool.execute(Map.of("prompt", "cat", "num_inference_steps", 200)));
        });
        check("seed 越界时抛出 IllegalArgumentException", () -> {
            expectThrows(IllegalArgumentException.class,
                    () -> tool.execute(Map.of("prompt", "cat", "seed", 999999999999L)));
        });
        check("数字以字符串下发时不误判为非法参数", () -> {
            expectThrows(IllegalArgumentException.class,
                    () -> tool.execute(Map.of("prompt", "cat", "guidance_scale", "abc")));
            try {
                tool.execute(Map.of("prompt", "cat", "num_inference_steps", "25"));
            } catch (IllegalStateException e) {
                // 参数校验已通过，只是没配密钥，符合预期
                System.out.println("    （字符串数字被接受，后续因缺少密钥中断: " + e.getMessage().substring(0, 20) + "...）");
            }
        });

        check("API Key 未配置时给出可操作提示", () -> {
            if (hasApiKey()) {
                System.out.println("    （已检测到环境变量密钥，跳过该用例）");
                return;
            }
            IllegalStateException e = expectThrows(IllegalStateException.class,
                    () -> tool.execute(Map.of("prompt", "cat")));
            if (!e.getMessage().contains("SILICONFLOW_API_KEY")) {
                throw new AssertionError("提示语未包含环境变量名: " + e.getMessage());
            }
        });

        check("JSON 写入正确转义", () -> {
            Map<String, Object> body = new java.util.LinkedHashMap<>();
            body.put("model", "Qwen/Qwen-Image");
            body.put("prompt", "一只\"白猫\"\n戴帽\t子 与\\反斜杠");
            body.put("num_inference_steps", 20);
            body.put("guidance_scale", 7.5);
            body.put("flag", true);
            String json = GenerateImageTool.Json.write(body);
            String expected = "{\"model\":\"Qwen/Qwen-Image\",\"prompt\":\"一只\\\"白猫\\\"\\n戴帽\\t子 与\\\\反斜杠\","
                    + "\"num_inference_steps\":20,\"guidance_scale\":7.5,\"flag\":true}";
            if (!expected.equals(json)) {
                throw new AssertionError("实际: " + json);
            }
        });

        check("JSON 解析官方成功响应结构", () -> {
            String response = "{\"images\":[{\"url\":\"https://cdn.siliconflow.cn/a/b.png\"}],"
                    + "\"timings\":{\"inference\":3.14},\"seed\":123}";
            Map<?, ?> parsed = (Map<?, ?>) GenerateImageTool.Json.parse(response);
            List<?> images = (List<?>) parsed.get("images");
            if (images.size() != 1) {
                throw new AssertionError("images 数量不符: " + images.size());
            }
            String url = (String) ((Map<?, ?>) images.get(0)).get("url");
            if (!"https://cdn.siliconflow.cn/a/b.png".equals(url)) {
                throw new AssertionError("url 解析错误: " + url);
            }
            if (!Long.valueOf(123L).equals(parsed.get("seed"))) {
                throw new AssertionError("seed 解析错误: " + parsed.get("seed"));
            }
            if (!Double.valueOf(3.14).equals(((Map<?, ?>) parsed.get("timings")).get("inference"))) {
                throw new AssertionError("timings.inference 解析错误");
            }
        });

        check("JSON 解析错误响应与 unicode 转义", () -> {
            Map<?, ?> parsed = (Map<?, ?>) GenerateImageTool.Json.parse(
                    "{\"code\":20001,\"message\":\"Invalid API key\\uFF01\",\"data\":null,\"items\":[]}");
            if (!Long.valueOf(20001L).equals(parsed.get("code"))) {
                throw new AssertionError("code 解析错误: " + parsed.get("code"));
            }
            if (!"Invalid API key！".equals(parsed.get("message"))) {
                throw new AssertionError("unicode 转义解析错误: " + parsed.get("message"));
            }
            if (parsed.get("data") != null || !((List<?>) parsed.get("items")).isEmpty()) {
                throw new AssertionError("null 或空数组解析错误");
            }
        });

        check("JSON 写入再解析可往返", () -> {
            Map<String, Object> origin = new java.util.LinkedHashMap<>();
            origin.put("a", "中文");
            origin.put("b", List.of(1, 2, 3));
            origin.put("c", Map.of("nested", "x"));
            origin.put("d", -1L);
            Map<?, ?> parsed = (Map<?, ?>) GenerateImageTool.Json.parse(GenerateImageTool.Json.write(origin));
            if (!"中文".equals(parsed.get("a")) || !List.of(1L, 2L, 3L).equals(parsed.get("b"))
                    || !"x".equals(((Map<?, ?>) parsed.get("c")).get("nested"))
                    || !Long.valueOf(-1L).equals(parsed.get("d"))) {
                throw new AssertionError("往返结果不一致: " + parsed);
            }
        });

        check("JSON 对畸形 JSON 报错", () -> {
            expectThrows(IllegalArgumentException.class, () -> GenerateImageTool.Json.parse("{\"a\":"));
            expectThrows(IllegalArgumentException.class, () -> GenerateImageTool.Json.parse("{\"a\":1,}"));
            expectThrows(IllegalArgumentException.class, () -> GenerateImageTool.Json.parse("[1,2] garbage"));
        });

        System.out.println();
    }

    @SuppressWarnings("unchecked")
    private static void runNetworkCases() throws Exception {
        if (!hasApiKey()) {
            System.out.println("--- 联网用例：已跳过 ---");
            System.out.println("配置 SiliconFlow API Key 后重新运行即可执行：");
            System.out.println("  方式一 在后端「插件管理 > 配置」中填写 apiKey（加密存储，推荐）");
            System.out.println("  方式二 export SILICONFLOW_API_KEY=sk-xxx（Windows: set SILICONFLOW_API_KEY=sk-xxx）\n");
            return;
        }

        System.out.println("--- 联网用例（真实调用 SiliconFlow）---");
        File dir = new File("test-cases");
        File[] files = dir.listFiles((d, name) -> name.endsWith(".json"));
        if (files == null || files.length == 0) {
            System.err.println("错误: test-cases 目录未找到用例文件");
            return;
        }

        GenerateImageTool tool = new GenerateImageTool();
        tool.configure(Map.of());
        java.util.Arrays.sort(files);
        for (File file : files) {
            System.out.println("  用例: " + file.getName());
            try {
                Map<String, Object> testCase = (Map<String, Object>) GenerateImageTool.Json.parse(Files.readString(file.toPath()));
                Map<String, Object> caseArgs = (Map<String, Object>) testCase.getOrDefault("args", Map.of());
                System.out.println("    名称: " + testCase.getOrDefault("name", file.getName()));
                long start = System.currentTimeMillis();
                Object result = tool.execute(caseArgs);
                System.out.println("    结果: " + result);
                System.out.println("    耗时: " + (System.currentTimeMillis() - start) + "ms");
                check(file.getName() + " 返回图片地址", () -> {
                    if (!(result instanceof Map<?, ?> map) || !(map.get("imageUrl") instanceof String url)
                            || !url.startsWith("http")) {
                        throw new AssertionError("未取到 imageUrl: " + result);
                    }
                });
            } catch (Exception e) {
                System.out.println("    异常: " + e.getMessage());
                check(file.getName() + " 调用成功", () -> {
                    throw e;
                });
            }
        }
        assertPinnedFreeModel();
        System.out.println();
    }

    /** 模型固定在免费档位是计费防线，即使调用方显式传入 model 也不能生效。 */
    @SuppressWarnings("unchecked")
    private static void assertPinnedFreeModel() {
        System.out.println("  校验: 显式传入计费模型名也不会生效");
        try {
            GenerateImageTool tool = new GenerateImageTool();
            tool.configure(Map.of());
            Map<String, Object> result = (Map<String, Object>) tool
                    .execute(Map.of("prompt", "一朵白云", "model", "Qwen/Qwen-Image"));
            Object used = result.get("model");
            check("实际仍使用 Kwai-Kolors/Kolors", () -> {
                if (!"Kwai-Kolors/Kolors".equals(used)) {
                    throw new AssertionError("实际使用的模型: " + used);
                }
            });
        } catch (Exception e) {
            check("实际仍使用 Kwai-Kolors/Kolors", () -> {
                throw e;
            });
        }
    }

    private static boolean hasApiKey() {
        return GenerateImageTool.configuredApiKey() != null;
    }

    private static void check(String name, Check body) {
        try {
            body.run();
            passCount++;
            System.out.println("    ✓ " + name);
        } catch (Throwable t) {
            failCount++;
            System.out.println("    ✗ " + name + " -> " + t);
        }
    }

    private static <T extends Throwable> T expectThrows(Class<T> expected, Check body) {
        try {
            body.run();
        } catch (Throwable t) {
            if (!expected.isInstance(t)) {
                throw new AssertionError("期望 " + expected.getSimpleName() + "，实际 " + t);
            }
            return expected.cast(t);
        }
        throw new AssertionError("期望抛出 " + expected.getSimpleName() + "，实际未抛出");
    }

    @FunctionalInterface
    private interface Check {
        void run() throws Exception;
    }
}
