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

package cn.xjbpm.rule.plugin.pixabay;

import cn.xjbpm.rule.plugin.api.PluginTool;
import java.util.HashMap;
import java.util.Map;

/**
 * SearchVideosTool 测试类
 */
public class SearchVideosToolTest {

    public static void main(String[] args) {
        System.out.println("=== Pixabay Video Search Tool Test ===\n");

        String envKey = System.getenv("PIXABAY_API_KEY");
        if (envKey == null || envKey.trim().isEmpty()) {
            System.out.println("未检测到环境变量 PIXABAY_API_KEY，已跳过联网用例。");
            System.out.println("配置方式：插件管理 > 配置中填写 apiKey（宿主注入），"
                    + "或本地调试时 set PIXABAY_API_KEY=xxx");
            return;
        }

        PluginTool tool = new SearchVideosTool();
        tool.configure(Map.of());

        // Test 1: Basic search
        testBasicSearch(tool);

        // Test 2: Filtered search
        testFilteredSearch(tool);

        // Test 3: HD video search
        testHdSearch(tool);

        // Test 4: Animation type
        testAnimationSearch(tool);

        System.out.println("\n=== All tests completed ===");
    }

    private static void testBasicSearch(PluginTool tool) {
        System.out.println("Test 1: Basic search for 'cats playing'");
        try {
            Map<String, Object> args = new HashMap<>();
            args.put("query", "cats playing");
            args.put("per_page", 3);

            Object result = tool.execute(args);
            System.out.println("Result: " + formatResult(result));
            System.out.println("✓ Test 1 passed\n");
        } catch (Exception e) {
            System.err.println("✗ Test 1 failed: " + e.getMessage() + "\n");
            e.printStackTrace();
        }
    }

    private static void testFilteredSearch(PluginTool tool) {
        System.out.println("Test 2: Filtered search (nature category, latest order)");
        try {
            Map<String, Object> args = new HashMap<>();
            args.put("query", "ocean");
            args.put("category", "nature");
            args.put("order", "latest");
            args.put("per_page", 3);

            Object result = tool.execute(args);
            System.out.println("Result: " + formatResult(result));
            System.out.println("✓ Test 2 passed\n");
        } catch (Exception e) {
            System.err.println("✗ Test 2 failed: " + e.getMessage() + "\n");
            e.printStackTrace();
        }
    }

    private static void testHdSearch(PluginTool tool) {
        System.out.println("Test 3: HD video search (min 1920x1080)");
        try {
            Map<String, Object> args = new HashMap<>();
            args.put("query", "sunset");
            args.put("min_width", 1920);
            args.put("min_height", 1080);
            args.put("editors_choice", true);
            args.put("per_page", 3);

            Object result = tool.execute(args);
            System.out.println("Result: " + formatResult(result));
            System.out.println("✓ Test 3 passed\n");
        } catch (Exception e) {
            System.err.println("✗ Test 3 failed: " + e.getMessage() + "\n");
            e.printStackTrace();
        }
    }

    private static void testAnimationSearch(PluginTool tool) {
        System.out.println("Test 4: Animation type search");
        try {
            Map<String, Object> args = new HashMap<>();
            args.put("query", "abstract");
            args.put("video_type", "animation");
            args.put("safesearch", true);
            args.put("per_page", 3);

            Object result = tool.execute(args);
            System.out.println("Result: " + formatResult(result));
            System.out.println("✓ Test 4 passed\n");
        } catch (Exception e) {
            System.err.println("✗ Test 4 failed: " + e.getMessage() + "\n");
            e.printStackTrace();
        }
    }

    private static String formatResult(Object result) {
        if (result instanceof String s) {
            // Truncate long JSON responses
            if (s.length() > 500) {
                return s.substring(0, 500) + "... (truncated, total " + s.length() + " chars)";
            }
            return s;
        }
        return result.toString();
    }
}
