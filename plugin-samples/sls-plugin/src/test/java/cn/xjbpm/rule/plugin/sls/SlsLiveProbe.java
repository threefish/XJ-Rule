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

package cn.xjbpm.rule.plugin.sls;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;

/**
 * 本地联调探针：直接用插件自身的 QueryTool 请求真实 SLS，打印结果与签名诊断。
 * <p>
 * 用法：java -cp target/test-classes cn.xjbpm.rule.plugin.sls.SlsLiveProbe [live.properties] [project] [logstore]
 * <p>
 * 配置项（properties）：endpoint、accessKeyId、accessKeySecret 必填；
 * project、logstore、query、from、limit 可选。命令行 project/logstore 优先于文件。
 * 密钥只从文件读取，不经过命令行与对话。
 */
public class SlsLiveProbe {

    public static void main(String[] args) throws Exception {
        Path file = Path.of(args.length > 0 ? args[0] : "live.properties").toAbsolutePath();
        if (!Files.exists(file)) {
            System.err.println("找不到配置文件：" + file);
            System.exit(1);
            return;
        }
        Properties props = new Properties();
        try (var reader = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
            props.load(reader);
        }
        String endpoint = value(props, "endpoint");
        String akId = value(props, "accessKeyId");
        String akSecret = value(props, "accessKeySecret");
        if (endpoint == null || akId == null || akSecret == null) {
            System.err.println("配置缺少 endpoint / accessKeyId / accessKeySecret");
            System.exit(1);
            return;
        }
        String project = override(props, args, 1, "project");
        String logstore = override(props, args, 2, "logstore");
        String query = override(props, args, 3, "query");
        String limitArg = override(props, args, 4, "limit");
        int limit = limitArg == null ? 5 : Integer.parseInt(limitArg);
        String from = value(props, "from");
        String topic = value(props, "topic");

        Map<String, Object> row = new LinkedHashMap<>();
        row.put("name", "probe");
        row.put("endpoint", endpoint);
        row.put("accessKeyId", akId);
        row.put("accessKeySecret", akSecret);

        Map<String, Object> config = new LinkedHashMap<>();
        config.put("instances", List.of(row));
        config.put("debug", true);
        config.put("allowTestEndpoint", endpoint.startsWith("http://"));
        config.put("requestTimeoutSeconds", 10);
        config.put("maxRangeHours", 24);
        config.put("logStoreDir", Path.of("target", "sls-probe-logs").toAbsolutePath().toString());

        QueryTool tool = new QueryTool();
        tool.configure(config);

        run(tool, "projects", Map.of("action", "projects", "limit", 20));
        if (project != null) {
            run(tool, "logstores", Map.of("action", "logstores", "project", project, "limit", 20));
            if (logstore != null) {
                Map<String, Object> search = new LinkedHashMap<>();
                search.put("action", "search");
                search.put("project", project);
                search.put("logstore", logstore);
                search.put("query", query == null ? "*" : query);
                search.put("limit", limit);
                if (from != null) {
                    search.put("from", from);
                }
                if (topic != null) {
                    search.put("topic", topic);
                }
                Object searched = run(tool, "search", search);
                if (searched instanceof Map<?, ?> spilled && spilled.get("logId") != null) {
                    String logId = String.valueOf(spilled.get("logId"));
                    System.out.println("--- 大结果落盘：logId=" + logId + "，验证本地翻页与检索");
                    run(tool, "log_page", Map.of("action", "log_page",
                            "logId", logId, "startLine", 1, "lineCount", 3));
                    run(tool, "log_search", Map.of("action", "log_search",
                            "logId", logId, "keyword", "http", "contextLines", 0, "maxMatches", 2));
                }
                Map<String, Object> histogram = new LinkedHashMap<>();
                histogram.put("action", "histogram");
                histogram.put("project", project);
                histogram.put("logstore", logstore);
                histogram.put("query", query == null ? "*" : query);
                if (from != null) {
                    histogram.put("from", from);
                }
                if (topic != null) {
                    histogram.put("topic", topic);
                }
                run(tool, "histogram", histogram);
                run(tool, "logstore_detail", Map.of("action", "logstore_detail",
                        "project", project, "logstore", logstore));
                Map<String, Object> sql = new LinkedHashMap<>();
                sql.put("action", "search");
                sql.put("project", project);
                sql.put("logstore", logstore);
                sql.put("query", "* | select count(*) as pv");
                sql.put("limit", 5);
                if (from != null) {
                    sql.put("from", from);
                }
                run(tool, "search-sql", sql);
            }
            run(tool, "saved_searches", Map.of("action", "saved_searches", "project", project, "limit", 10));
        }
    }

    private static Object run(QueryTool tool, String label, Map<String, Object> args) {
        System.out.println("=== " + label + " " + filter(args));
        try {
            Object result = tool.execute(args);
            System.out.println("OK " + summarize(result));
            System.out.println();
            return result;
        } catch (Exception e) {
            System.out.println("FAIL " + e.getClass().getSimpleName() + ": " + e.getMessage());
            System.out.println();
            return null;
        }
    }

    private static String filter(Map<String, Object> args) {
        Map<String, Object> copy = new LinkedHashMap<>(args);
        copy.remove("accessKeySecret");
        return copy.toString();
    }

    private static String summarize(Object result) {
        String text = String.valueOf(result);
        return text.length() <= 1200 ? text : text.substring(0, 1200) + "...(截断)";
    }

    private static String override(Properties props, String[] args, int index, String key) {
        if (args.length > index && !args[index].isBlank()) {
            return args[index].trim();
        }
        return value(props, key);
    }

    private static String value(Properties props, String key) {
        String raw = props.getProperty(key);
        if (raw == null) {
            return null;
        }
        String trimmed = raw.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }
}
