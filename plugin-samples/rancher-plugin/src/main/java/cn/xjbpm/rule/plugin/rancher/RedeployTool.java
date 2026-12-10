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

package cn.xjbpm.rule.plugin.rancher;

import cn.xjbpm.rule.plugin.api.PluginTool;

import javax.net.ssl.HostnameVerifier;
import javax.net.ssl.HttpsURLConnection;
import javax.net.ssl.SSLContext;
import javax.net.ssl.TrustManager;
import javax.net.ssl.X509TrustManager;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.io.Reader;
import java.net.HttpURLConnection;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.security.cert.X509Certificate;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.regex.Pattern;

/**
 * Rancher 工作负载重新部署（写操作）。
 * <p>
 * allowRedeploy 默认关闭；关闭时不发任何网络请求。参数与查询工具保持一致，便于 LLM 串联调用。
 */
public class RedeployTool implements PluginTool {

    private static final String USER_AGENT = "XJ-Rule-RancherPlugin/1.0";
    private static final int MAX_RESPONSE_CHARS = 64 * 1024;

    private static final Pattern PROJECT_ID = Pattern.compile(
            "^[A-Za-z0-9][A-Za-z0-9_.-]{0,99}:[A-Za-z0-9][A-Za-z0-9_.-]{0,99}$");
    private static final Pattern WORKLOAD_ID = Pattern.compile(
            "^(deployment|statefulset|daemonset|replicaset|replicationcontroller|job|cronjob)"
                    + ":[a-z0-9][a-z0-9.-]{0,62}:[a-z0-9][a-z0-9.-]{0,252}$");

    private static final char[] HEX = "0123456789ABCDEF".toCharArray();
    private static final SSLContext TRUST_ALL = trustAllContext();
    private static final HostnameVerifier TRUST_ALL_HOSTS = (host, session) -> true;

    private String serverUrl;
    private String token;
    private String defaultProjectId;
    private boolean insecureSkipTlsVerify = true;
    private boolean allowRedeploy;
    private int requestTimeoutSeconds = 10;

    @Override
    public void configure(Map<String, Object> config) {
        Map<String, Object> values = config == null ? Map.of() : config;
        this.serverUrl = text(values.get("serverUrl"));
        this.token = text(values.get("token"));
        this.defaultProjectId = text(values.get("defaultProjectId"));
        this.insecureSkipTlsVerify = booleanValue(values.get("insecureSkipTlsVerify"), true);
        this.allowRedeploy = booleanValue(values.get("allowRedeploy"), false);
        this.requestTimeoutSeconds = clamp(intValue(values.get("requestTimeoutSeconds"), 10), 5, 20);
    }

    @Override
    public Object execute(Map<String, Object> args) throws Exception {
        Map<String, Object> values = args == null ? Map.of() : args;
        if (!allowRedeploy) {
            throw new IllegalStateException("重新部署已禁用：请在插件管理 > 配置中开启 allowRedeploy 后重试");
        }
        String projectId = text(values.get("projectId"));
        if (projectId == null) {
            projectId = defaultProjectId;
        }
        if (projectId == null) {
            throw new IllegalArgumentException("缺少 projectId，且插件未配置 defaultProjectId");
        }
        projectId = projectId.trim();
        if (!PROJECT_ID.matcher(projectId).matches() || projectId.contains("..")) {
            throw new IllegalArgumentException("projectId 格式不正确，应为 local:p-xxxxx");
        }
        String workloadId = text(values.get("workloadId"));
        if (workloadId == null) {
            throw new IllegalArgumentException("缺少 workloadId（格式 type:namespace:name，来自 query action=workloads 的 id）");
        }
        workloadId = workloadId.trim();
        if (!WORKLOAD_ID.matcher(workloadId).matches() || workloadId.contains("..")) {
            throw new IllegalArgumentException("workloadId 不合法，应为 type:namespace:name，例如 deployment:default:my-app");
        }

        String url = "/v3/project/" + path(projectId) + "/workloads/" + path(workloadId) + "?action=redeploy";
        int timeoutSeconds = Math.max(1, Math.min(requestTimeoutSeconds, 6));
        PostResponse response = http().post(url, "{}", timeoutSeconds);

        if (response.status >= 200 && response.status < 300) {
            Map<String, Object> result = new LinkedHashMap<>();
            result.put("success", true);
            result.put("action", "redeploy");
            result.put("httpStatus", response.status);
            result.put("projectId", projectId);
            result.put("workloadId", workloadId);
            result.put("message", "重新部署请求已提交（Rancher 会给工作负载写入 cattle.io/timestamp 注解并触发滚动更新）");
            result.put("verifyHint", "滚动更新需要时间，请稍后用 plugin_rancher_query action=pods 核对新 Pod；不要立即重复调用");
            return result;
        }

        String detail = apiMessage(response.body);
        if (response.status == 401) {
            throw new IllegalStateException("认证失败（401）：Token 无效或已过期，请更新插件配置中的 token");
        }
        if (response.status == 403) {
            throw new IllegalStateException("无权限（403）：Token 对 " + workloadId + " 没有 update 权限，或项目不可见");
        }
        if (response.status == 404) {
            throw new IllegalStateException("重新部署失败（404）：workloadId 可能不存在，或 Token 无 update 权限（无权限时 Rancher 也可能返回 404）。"
                    + "请先用 query action=workloads 确认 id 与 canRedeploy。");
        }
        if (response.status == 429) {
            throw new IllegalStateException("Rancher 限流（429），请稍后重试");
        }
        if (response.status >= 300 && response.status < 400) {
            throw new IllegalStateException("Rancher 返回重定向（HTTP " + response.status + "），插件拒绝跟随。请检查 serverUrl 是否正确");
        }
        throw new IllegalStateException("重新部署失败（HTTP " + response.status + "）：" + detail);
    }

    private Http http() {
        String base = requireServerUrl();
        if (token == null) {
            throw new IllegalStateException("未配置 Rancher API Token：请在插件管理 > 配置中填写 token");
        }
        return new Http(base, token, insecureSkipTlsVerify);
    }

    private String requireServerUrl() {
        String raw = serverUrl;
        if (raw == null) {
            throw new IllegalStateException("未配置 Rancher 地址：请在插件管理 > 配置中填写 serverUrl");
        }
        while (raw.endsWith("/")) {
            raw = raw.substring(0, raw.length() - 1);
        }
        try {
            URI uri = URI.create(raw);
            String scheme = uri.getScheme();
            if (uri.getHost() == null
                    || !("http".equalsIgnoreCase(scheme) || "https".equalsIgnoreCase(scheme))) {
                throw new IllegalArgumentException();
            }
        } catch (IllegalArgumentException e) {
            throw new IllegalStateException("serverUrl 必须是 http(s) 地址，例如 https://rancher.example.com");
        }
        return raw;
    }

    private String apiMessage(String body) {
        if (body == null || body.isBlank()) {
            return "无响应内容";
        }
        String message = extractJsonString(body, "message");
        if (message == null) {
            message = extractJsonString(body, "error");
        }
        if (message == null) {
            message = body.strip();
        }
        return truncate(redact(message), 300);
    }

    private String redact(String message) {
        if (message == null) {
            return "";
        }
        return token != null && token.length() >= 4 ? message.replace(token, "***") : message;
    }

    private static String extractJsonString(String body, String key) {
        int keyIndex = body.indexOf("\"" + key + "\"");
        if (keyIndex < 0) {
            return null;
        }
        int colon = body.indexOf(':', keyIndex + key.length() + 2);
        if (colon < 0) {
            return null;
        }
        int quote = body.indexOf('"', colon + 1);
        if (quote < 0) {
            return null;
        }
        StringBuilder value = new StringBuilder();
        for (int index = quote + 1; index < body.length(); index++) {
            char current = body.charAt(index);
            if (current == '"') {
                return value.toString();
            }
            if (current != '\\') {
                value.append(current);
                continue;
            }
            index++;
            if (index >= body.length()) {
                break;
            }
            char escaped = body.charAt(index);
            switch (escaped) {
                case '"' -> value.append('"');
                case '\\' -> value.append('\\');
                case '/' -> value.append('/');
                case 'n' -> value.append('\n');
                case 'r' -> value.append('\r');
                case 't' -> value.append('\t');
                default -> value.append(escaped);
            }
        }
        return value.toString();
    }

    private static final class Http {

        private final String base;
        private final String token;
        private final boolean insecure;

        private Http(String base, String token, boolean insecure) {
            this.base = base;
            this.token = token;
            this.insecure = insecure;
        }

        private PostResponse post(String pathAndQuery, String body, int timeoutSeconds) {
            HttpURLConnection connection = null;
            try {
                connection = (HttpURLConnection) URI.create(base + pathAndQuery).toURL().openConnection();
                if (connection instanceof HttpsURLConnection https && insecure && TRUST_ALL != null) {
                    https.setSSLSocketFactory(TRUST_ALL.getSocketFactory());
                    https.setHostnameVerifier(TRUST_ALL_HOSTS);
                }
                byte[] payload = body.getBytes(StandardCharsets.UTF_8);
                connection.setRequestMethod("POST");
                connection.setInstanceFollowRedirects(false);
                connection.setConnectTimeout(timeoutSeconds * 1000);
                connection.setReadTimeout(timeoutSeconds * 1000);
                connection.setDoOutput(true);
                connection.setFixedLengthStreamingMode(payload.length);
                connection.setRequestProperty("Authorization", "Bearer " + token);
                connection.setRequestProperty("Accept", "application/json");
                connection.setRequestProperty("Content-Type", "application/json");
                connection.setRequestProperty("Accept-Encoding", "identity");
                connection.setRequestProperty("User-Agent", USER_AGENT);
                try (OutputStream output = connection.getOutputStream()) {
                    output.write(payload);
                }

                int status = connection.getResponseCode();
                InputStream stream = status >= 400 ? connection.getErrorStream() : connection.getInputStream();
                StringBuilder responseBody = new StringBuilder();
                if (stream != null) {
                    try (InputStream input = stream; Reader reader = new InputStreamReader(input, StandardCharsets.UTF_8)) {
                        char[] buffer = new char[4096];
                        int total = 0;
                        int read;
                        while ((read = reader.read(buffer)) > 0) {
                            if (total + read > MAX_RESPONSE_CHARS) {
                                responseBody.append(buffer, 0, Math.max(0, MAX_RESPONSE_CHARS - total));
                                break;
                            }
                            responseBody.append(buffer, 0, read);
                            total += read;
                        }
                    }
                }
                return new PostResponse(status, responseBody.toString());
            } catch (IOException e) {
                String message = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
                throw new IllegalStateException("连接 Rancher 失败：" + message.replace(token, "***").replace('\n', ' '));
            } finally {
                if (connection != null) {
                    connection.disconnect();
                }
            }
        }
    }

    private record PostResponse(int status, String body) {
    }

    private static SSLContext trustAllContext() {
        try {
            TrustManager[] trustManagers = {new X509TrustManager() {
                @Override
                public void checkClientTrusted(X509Certificate[] chain, String authType) {
                }

                @Override
                public void checkServerTrusted(X509Certificate[] chain, String authType) {
                }

                @Override
                public X509Certificate[] getAcceptedIssuers() {
                    return new X509Certificate[0];
                }
            }};
            SSLContext context = SSLContext.getInstance("TLS");
            context.init(null, trustManagers, new SecureRandom());
            return context;
        } catch (Exception e) {
            return null;
        }
    }

    private static String path(String segment) {
        String value = Objects.requireNonNullElse(segment, "");
        StringBuilder encoded = new StringBuilder(value.length());
        for (byte raw : value.getBytes(StandardCharsets.UTF_8)) {
            int current = raw & 0xff;
            if ((current >= 'a' && current <= 'z') || (current >= 'A' && current <= 'Z')
                    || (current >= '0' && current <= '9') || current == '-' || current == '_'
                    || current == '.' || current == '~' || current == ':') {
                encoded.append((char) current);
            } else {
                encoded.append('%').append(HEX[current >> 4]).append(HEX[current & 0x0f]);
            }
        }
        return encoded.toString();
    }

    private static String truncate(String value, int max) {
        if (value == null) {
            return "";
        }
        return value.length() <= max ? value : value.substring(0, max) + "…";
    }

    private static String text(Object value) {
        if (value == null) {
            return null;
        }
        String text = String.valueOf(value).trim();
        return text.isEmpty() ? null : text;
    }

    private static int clamp(int value, int min, int max) {
        return Math.max(min, Math.min(max, value));
    }

    private static int intValue(Object value, int fallback) {
        if (value instanceof Number number) {
            return number.intValue();
        }
        try {
            return value == null ? fallback : (int) Double.parseDouble(String.valueOf(value));
        } catch (NumberFormatException e) {
            return fallback;
        }
    }

    private static boolean booleanValue(Object value, boolean fallback) {
        if (value instanceof Boolean bool) {
            return bool;
        }
        if (value == null) {
            return fallback;
        }
        return Boolean.parseBoolean(String.valueOf(value));
    }
}
