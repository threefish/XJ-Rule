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

package cn.xjbpm.rule.plugin.template;

import cn.xjbpm.rule.plugin.api.PluginTool;

import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.StringJoiner;

/**
 * 使用插件配置发起 HTTP 请求。
 * <p>
 * 配置来源优先级：{@link #configure(Map)} 注入值 > 环境变量 > 代码默认值。
 * 本地单独开发时可以直接设置 DEMO_PLUGIN_API_KEY / DEMO_PLUGIN_BASE_URL，
 * 上传到宿主后由管理员在“插件管理 > 配置”中填写，值加密存储且不会进入工具参数。
 */
public class HttpRequestTool implements PluginTool {

    private static final String API_KEY_ENV = "DEMO_PLUGIN_API_KEY";
    private static final String BASE_URL_ENV = "DEMO_PLUGIN_BASE_URL";
    private static final String DEFAULT_BASE_URL = "https://httpbin.org";
    private static final int DEFAULT_TIMEOUT_SECONDS = 15;
    private static final int DEFAULT_MAX_RESPONSE_CHARS = 4000;

    /**
     * worker 常驻后复用同一个 client，连接池与 TLS 会话才能跨调用生效。
     * 连接超时固定 10s（原来按配置取 min(timeout,10)，总时长仍由请求级 timeout 兜住）。
     */
    private static final HttpClient HTTP = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(10))
            .followRedirects(HttpClient.Redirect.NORMAL)
            .build();

    private String baseUrl = DEFAULT_BASE_URL;
    private String apiKey;
    private String authHeader = "Authorization";
    private String authScheme = "Bearer";
    private int timeoutSeconds = DEFAULT_TIMEOUT_SECONDS;
    private int maxResponseChars = DEFAULT_MAX_RESPONSE_CHARS;

    @Override
    public void configure(Map<String, Object> config) {
        Map<String, Object> values = config == null ? Map.of() : config;

        String configuredBaseUrl = text(values.get("baseUrl"));
        this.baseUrl = configuredBaseUrl != null ? configuredBaseUrl : env(BASE_URL_ENV, DEFAULT_BASE_URL);

        String configuredKey = text(values.get("apiKey"));
        this.apiKey = configuredKey != null ? configuredKey : text(System.getenv(API_KEY_ENV));

        String header = text(values.get("authHeader"));
        if (header != null) {
            this.authHeader = header;
        }
        if (values.get("authScheme") instanceof String scheme) {
            this.authScheme = scheme.trim();
        }
        this.timeoutSeconds = intValue(values.get("timeoutSeconds"), DEFAULT_TIMEOUT_SECONDS);
        this.maxResponseChars = intValue(values.get("maxResponseChars"), DEFAULT_MAX_RESPONSE_CHARS);
    }

    @Override
    public Object execute(Map<String, Object> args) throws Exception {
        requireConfigured();

        String path = text(args.get("path"));
        if (path == null) {
            throw new IllegalArgumentException("path 不能为空");
        }
        String method = text(args.get("method"));
        method = method == null ? "GET" : method.toUpperCase(Locale.ROOT);
        URI uri = buildUri(path, args.get("query"));

        HttpRequest.Builder builder = HttpRequest.newBuilder(uri)
                .timeout(Duration.ofSeconds(timeoutSeconds))
                .header("Accept", "application/json")
                .header("User-Agent", "xj-rule-plugin-template/1.0.0")
                .header(authHeader, authScheme.isEmpty() ? apiKey : authScheme + " " + apiKey);

        if (args.get("headers") instanceof Map<?, ?> extraHeaders) {
            for (Map.Entry<?, ?> entry : extraHeaders.entrySet()) {
                String name = text(entry.getKey());
                String value = text(entry.getValue());
                if (name != null && value != null) {
                    builder.header(name, value);
                }
            }
        }

        String body = text(args.get("body"));
        if (body != null) {
            builder.header("Content-Type", "application/json");
            builder.method(method, HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8));
        } else {
            builder.method(method, HttpRequest.BodyPublishers.noBody());
        }

        long startedAt = System.nanoTime();
        HttpResponse<String> response = HTTP.send(builder.build(),
                HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        long elapsedMs = (System.nanoTime() - startedAt) / 1_000_000;

        String responseBody = response.body() == null ? "" : response.body();
        boolean truncated = responseBody.length() > maxResponseChars;
        if (truncated) {
            responseBody = responseBody.substring(0, maxResponseChars)
                    + "\n... (已截断，总长度: " + response.body().length() + ")";
        }

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("status", response.statusCode());
        result.put("elapsedMs", elapsedMs);
        result.put("request", method + " " + uri);
        result.put("truncated", truncated);
        result.put("body", responseBody);
        return result;
    }

    private void requireConfigured() {
        if (apiKey == null || apiKey.isBlank()) {
            throw new IllegalStateException("未配置 API Key：请在插件管理 > 配置中填写 apiKey，"
                    + "或为后端进程设置环境变量 " + API_KEY_ENV);
        }
        if (baseUrl == null || baseUrl.isBlank()) {
            throw new IllegalStateException("未配置接口地址 baseUrl：请在插件管理 > 配置中填写");
        }
    }

    private URI buildUri(String path, Object queryArgs) {
        String normalizedPath = path.startsWith("/") ? path : "/" + path;
        String root = baseUrl.endsWith("/") ? baseUrl.substring(0, baseUrl.length() - 1) : baseUrl;
        StringBuilder url = new StringBuilder(root).append(normalizedPath);
        if (queryArgs instanceof Map<?, ?> query && !query.isEmpty()) {
            StringJoiner joiner = new StringJoiner("&");
            for (Map.Entry<?, ?> entry : query.entrySet()) {
                if (entry.getKey() == null) {
                    continue;
                }
                String value = entry.getValue() == null ? "" : String.valueOf(entry.getValue());
                joiner.add(encode(String.valueOf(entry.getKey())) + "=" + encode(value));
            }
            url.append(url.indexOf("?") >= 0 ? "&" : "?").append(joiner);
        }
        return URI.create(url.toString());
    }

    private static String encode(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8);
    }

    private static String text(Object value) {
        if (value == null) {
            return null;
        }
        String text = String.valueOf(value).trim();
        return text.isEmpty() ? null : text;
    }

    private static String env(String name, String fallback) {
        String value = text(System.getenv(name));
        return value != null ? value : fallback;
    }

    private static int intValue(Object value, int fallback) {
        if (value instanceof Number number) {
            return number.intValue();
        }
        if (value != null) {
            try {
                return Integer.parseInt(value.toString().trim());
            } catch (NumberFormatException ignored) {
                // 回退默认值
            }
        }
        return fallback;
    }
}
