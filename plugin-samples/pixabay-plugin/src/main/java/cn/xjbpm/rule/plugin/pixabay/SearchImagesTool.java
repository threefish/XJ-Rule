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
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.Map;

/**
 * Pixabay 图片搜索工具 - 通过 Pixabay API 搜索免版税图片。
 */
public class SearchImagesTool implements PluginTool {

    private static final String API_KEY_ENV = "PIXABAY_API_KEY";
    private static final String API_URL = "https://pixabay.com/api/";

    /** worker 常驻后复用同一个 client，连接池与 TLS 会话才能跨调用生效 */
    private static final HttpClient HTTP = HttpClient.newHttpClient();

    private String apiKey;

    @Override
    public void configure(Map<String, Object> config) {
        Map<String, Object> values = config == null ? Map.of() : config;
        String configured = text(values.get("apiKey"));
        this.apiKey = configured != null ? configured : text(System.getenv(API_KEY_ENV));
    }

    @Override
    public Object execute(Map<String, Object> args) throws Exception {
        if (apiKey == null) {
            throw new IllegalStateException("未配置 Pixabay API Key：请在插件管理 > 配置中填写 apiKey，"
                    + "或为后端进程设置环境变量 " + API_KEY_ENV);
        }
        String query = (String) args.get("query");
        if (query == null || query.trim().isEmpty()) {
            throw new IllegalArgumentException("query parameter is required");
        }

        StringBuilder url = new StringBuilder(API_URL);
        url.append("?key=").append(apiKey);
        url.append("&q=").append(URLEncoder.encode(query.trim(), StandardCharsets.UTF_8));

        appendParam(url, "lang", args, "lang");
        appendParam(url, "image_type", args, "image_type");
        appendParam(url, "orientation", args, "orientation");
        appendParam(url, "category", args, "category");
        appendParam(url, "colors", args, "colors");
        appendParam(url, "order", args, "order");
        appendIntParam(url, "min_width", args, "min_width");
        appendIntParam(url, "min_height", args, "min_height");
        appendIntParam(url, "page", args, "page");
        appendIntParam(url, "per_page", args, "per_page");
        appendBoolParam(url, "editors_choice", args, "editors_choice");
        appendBoolParam(url, "safesearch", args, "safesearch");
        url.append("&pretty=true");

        HttpRequest request = HttpRequest.newBuilder()
                .uri(URI.create(url.toString()))
                .timeout(java.time.Duration.ofSeconds(15))
                .header("Accept", "application/json")
                .GET()
                .build();

        HttpResponse<String> response = HTTP.send(request, HttpResponse.BodyHandlers.ofString());

        if (response.statusCode() == 429) {
            return Map.of("error", "API rate limit exceeded (100 requests per 60 seconds). Please try again later.");
        }
        if (response.statusCode() != 200) {
            return Map.of("error", "Pixabay API request failed", "statusCode", response.statusCode(), "body", response.body());
        }

        return response.body();
    }

    private void appendParam(StringBuilder url, String apiKey, Map<String, Object> args, String argKey) {
        Object val = args.get(argKey);
        if (val instanceof String s && !s.trim().isEmpty()) {
            url.append("&").append(apiKey).append("=").append(URLEncoder.encode(s.trim(), StandardCharsets.UTF_8));
        }
    }

    private void appendIntParam(StringBuilder url, String apiKey, Map<String, Object> args, String argKey) {
        Object val = args.get(argKey);
        if (val instanceof Number n) {
            url.append("&").append(apiKey).append("=").append(n.intValue());
        }
    }

    private void appendBoolParam(StringBuilder url, String apiKey, Map<String, Object> args, String argKey) {
        Object val = args.get(argKey);
        if (val instanceof Boolean b) {
            url.append("&").append(apiKey).append("=").append(b);
        }
    }

    private static String text(Object value) {
        if (value == null) {
            return null;
        }
        String text = String.valueOf(value).trim();
        return text.isEmpty() ? null : text;
    }
}
