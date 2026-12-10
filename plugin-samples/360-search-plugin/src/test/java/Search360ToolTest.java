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

import cn.xjbpm.rule.plugin.api.PluginTool;
import cn.xjbpm.rule.plugin.search360.Search360Tool;

import java.io.File;
import java.nio.file.Files;
import java.util.HashMap;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 360搜索插件测试入口 - 通过 main 方法直接运行测试用例。
 * <p>
 * 用法: javac -d target/classes src/main/java/cn/xjbpm/rule/plugin/api/PluginTool.java src/main/java/Search360Tool.java &&
 *       javac -cp target/classes -d target/test-classes src/test/java/Search360ToolTest.java &&
 *       java -cp target/classes:target/test-classes Search360ToolTest
 */
public class Search360ToolTest {

    public static void main(String[] args) throws Exception {
        System.out.println("=== 360搜索插件测试 ===\n");

        // 加载测试用例
        String testCaseDir = "test-cases";
        File dir = new File(testCaseDir);
        if (!dir.exists() || !dir.isDirectory()) {
            System.err.println("错误: 测试用例目录不存在: " + testCaseDir);
            return;
        }

        File[] testFiles = dir.listFiles((d, name) -> name.endsWith(".json"));
        if (testFiles == null || testFiles.length == 0) {
            System.err.println("错误: 未找到测试用例文件 (*.json)");
            return;
        }

        // 创建工具实例
        PluginTool tool = new Search360Tool();
        int passCount = 0;
        int failCount = 0;

        for (File testFile : testFiles) {
            System.out.println("--- 测试文件: " + testFile.getName() + " ---");
            try {
                // 读取 JSON 测试用例
                String json = Files.readString(testFile.toPath());
                Map<String, Object> testCase = parseJson(json);

                String caseName = (String) testCase.getOrDefault("name", testFile.getName());
                @SuppressWarnings("unchecked")
                Map<String, Object> testArgs = (Map<String, Object>) testCase.getOrDefault("args", new HashMap<>());

                System.out.println("用例名称: " + caseName);
                System.out.println("输入参数: " + testArgs);

                long start = System.currentTimeMillis();
                Object result = tool.execute(testArgs);
                long duration = System.currentTimeMillis() - start;

                System.out.println("执行结果: " + result);
                System.out.println("耗时: " + duration + "ms");
                System.out.println("状态: ✓ PASS\n");
                passCount++;

            } catch (Exception e) {
                System.err.println("状态: ✗ FAIL");
                System.err.println("异常: " + e.getMessage());
                e.printStackTrace();
                System.err.println();
                failCount++;
            }
        }

        System.out.println("=== 测试总结 ===");
        System.out.println("通过: " + passCount);
        System.out.println("失败: " + failCount);
        System.out.println("总计: " + (passCount + failCount));

        if (failCount > 0) {
            System.exit(1);
        }
    }

    /**
     * 简单 JSON 解析器 - 支持单层嵌套对象和字符串/数字/布尔值。
     */
    private static Map<String, Object> parseJson(String json) {
        Map<String, Object> result = new HashMap<>();
        json = json.trim();
        if (!json.startsWith("{") || !json.endsWith("}")) {
            return result;
        }
        
        // 提取顶层键值对
        Pattern pattern = Pattern.compile("\"([^\"]+)\"\\s*:\\s*(\"[^\"]*\"|\\d+|true|false|\\{[^}]*\\})");
        Matcher matcher = pattern.matcher(json.substring(1, json.length() - 1));
        
        while (matcher.find()) {
            String key = matcher.group(1);
            String value = matcher.group(2).trim();
            
            if (value.startsWith("\"") && value.endsWith("\"")) {
                // 字符串
                result.put(key, value.substring(1, value.length() - 1));
            } else if (value.matches("\\d+")) {
                // 整数
                result.put(key, Integer.parseInt(value));
            } else if (value.equals("true") || value.equals("false")) {
                // 布尔
                result.put(key, Boolean.parseBoolean(value));
            } else if (value.startsWith("{")) {
                // 嵌套对象 - 递归解析 args
                if ("args".equals(key)) {
                    result.put(key, parseNestedObject(value));
                }
            }
        }
        
        return result;
    }
    
    private static Map<String, Object> parseNestedObject(String json) {
        Map<String, Object> result = new HashMap<>();
        json = json.trim();
        if (!json.startsWith("{") || !json.endsWith("}")) {
            return result;
        }
        
        Pattern pattern = Pattern.compile("\"([^\"]+)\"\\s*:\\s*(\"[^\"]*\"|\\d+)");
        Matcher matcher = pattern.matcher(json.substring(1, json.length() - 1));
        
        while (matcher.find()) {
            String key = matcher.group(1);
            String value = matcher.group(2).trim();
            
            if (value.startsWith("\"") && value.endsWith("\"")) {
                result.put(key, value.substring(1, value.length() - 1));
            } else if (value.matches("\\d+")) {
                result.put(key, Integer.parseInt(value));
            }
        }
        
        return result;
    }
}
