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

package cn.xjbpm.rule.plugin.jenkins;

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
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.security.cert.X509Certificate;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Jenkins 构建触发（写操作，支持多实例）。
 * <p>
 * 只有实例列表第四列为 true 且调用方传 confirm=true 时才会发请求；
 * 参数按 Job 定义校验，密码/文件/凭据类参数一律拒绝。
 */
public class TriggerTool implements PluginTool {

    private static final String USER_AGENT = "XJ-Rule-JenkinsPlugin/1.0";
    private static final int MAX_JSON_CHARS = 2 * 1024 * 1024;
    private static final int MAX_INSTANCES = 10;

    private static final String JOB_DETAIL_TREE = "name,fullName,buildable,inQueue,"
            + "property[parameterDefinitions[name,_class,type,defaultParameterValue[value],choices]]";

    private static final Pattern INSTANCE_NAME = Pattern.compile("^[A-Za-z0-9_-]{1,32}$");
    private static final Pattern QUEUE_ITEM = Pattern.compile("/queue/item/(\\d{1,19})(?:[/?#]|$)");
    private static final Pattern JSESSIONID = Pattern.compile("JSESSIONID=([^;,\\s]+)", Pattern.CASE_INSENSITIVE);
    private static final Pattern HTML_TITLE = Pattern.compile("(?is)<title[^>]*>(.*?)</title>");
    private static final Pattern CONTROL = Pattern.compile("[\\x00-\\x1F\\x7F]");

    private static final char[] HEX = "0123456789ABCDEF".toCharArray();

    private static final SSLContext TRUST_ALL = trustAllContext();
    private static final HostnameVerifier TRUST_ALL_HOSTS = (host, session) -> true;

    private Map<String, Instance> instances = new LinkedHashMap<>();
    private String defaultInstance;
    private boolean insecureSkipTlsVerify;
    private int requestTimeoutSeconds = 10;
    private String configError;

    @Override
    public void configure(Map<String, Object> config) {
        Map<String, Object> values = config == null ? Map.of() : config;
        this.defaultInstance = text(values.get("defaultInstance"));
        this.insecureSkipTlsVerify = booleanValue(values.get("insecureSkipTlsVerify"), false);
        this.requestTimeoutSeconds = clamp(intValue(values.get("requestTimeoutSeconds"), 10), 3, 20);
        try {
            this.instances = parseInstances(values.get("instances"));
            this.configError = null;
        } catch (RuntimeException e) {
            this.instances = new LinkedHashMap<>();
            this.configError = e.getMessage();
        }
    }

    @Override
    public Object execute(Map<String, Object> args) throws Exception {
        Map<String, Object> values = args == null ? Map.of() : args;
        if (configError != null) {
            throw new IllegalStateException(configError);
        }
        Instance instance = requireInstance(values);
        if (!instance.allowTrigger) {
            throw new IllegalStateException("实例 " + instance.name + " 已关闭构建触发（实例列表第四列为 false）："
                    + "如需开启，请管理员在插件管理 > 配置 > 实例列表中把该实例第四列改为 true");
        }
        if (!booleanValue(values.get("confirm"), false)) {
            throw new IllegalArgumentException("缺少确认：请先用 plugin_jenkins_query action=job_detail 核对 Job 与参数，"
                    + "向用户说明将要触发的实例、Job 与参数并取得明确同意后，再传 confirm=true");
        }
        String job = requireJob(values);
        String jobPath = jobPath(job);
        Deadline deadline = new Deadline(20);
        Http http = new Http(instance);

        Map<String, Object> detail = json(http.get(jobPath + "/api/json?tree=" + JOB_DETAIL_TREE, deadline),
                "读取 Job 定义");
        String fullName = textOr(detail.get("fullName"), job);
        if (!booleanValue(detail.get("buildable"), true)) {
            throw new IllegalStateException("Job " + fullName + " 不可构建（buildable=false）："
                    + "它可能是文件夹或多分支父节点，请在 jobs 结果中选择 type=job 的具体 Job");
        }
        if (booleanValue(detail.get("inQueue"), false)) {
            throw new IllegalStateException("Job " + fullName + " 已在构建队列中（inQueue=true），为避免重复发布已拒绝。"
                    + "请先用 plugin_jenkins_query action=queue job=" + fullName + " 查看排队项");
        }

        List<ParameterDefinition> definitions = parameterDefinitions(detail);
        List<String> omittedSensitive = new ArrayList<>();
        List<String> omittedNoDefault = new ArrayList<>();
        List<String> unvalidated = new ArrayList<>();
        List<FormField> fields = validateParameters(definitions, values.get("parameters"),
                omittedSensitive, omittedNoDefault, unvalidated);

        String path = jobPath + (definitions.isEmpty() ? "/build" : "/buildWithParameters");
        String body = formBody(fields);
        Crumb crumb = http.crumb(deadline);
        HttpResponse response = http.postForm(path, body, crumb, deadline);
        if (response.status == 403 && mentionsCrumb(response.body)) {
            crumb = http.crumb(deadline);
            response = http.postForm(path, body, crumb, deadline);
        }
        if (response.status == 403) {
            throw new IllegalStateException("无权限（403）：触发 " + fullName + " 失败。"
                    + "请确认该用户对 Job 有 Build 权限；若 Jenkins 启用了 CSRF，"
                    + "还可能是反向代理剥离了 Set-Cookie 或重写了 context path（crumb 与 JSESSIONID 必须成对回放）。"
                    + "详情：" + apiMessage(response));
        }
        check(response, "触发构建");

        String queueId = queueId(response.location);
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("success", true);
        result.put("action", "trigger");
        result.put("instance", instance.name);
        result.put("job", fullName);
        result.put("httpStatus", response.status);
        result.put("buildMode", definitions.isEmpty() ? "build" : "buildWithParameters");
        result.put("parametersUsed", usedMap(fields));
        if (!omittedSensitive.isEmpty()) {
            result.put("omittedSensitiveParameters", omittedSensitive);
        }
        if (!omittedNoDefault.isEmpty()) {
            result.put("omittedNoDefaultParameters", omittedNoDefault);
        }
        if (!unvalidated.isEmpty()) {
            result.put("unvalidatedParameters", unvalidated);
        }
        if (queueId != null) {
            result.put("queueId", queueId);
            result.put("message", "构建已进入队列（queueId=" + queueId + "）");
            result.put("verifyHint", "用 plugin_jenkins_query action=queue queueId=" + queueId
                    + " 核对状态；进入构建后返回的 buildNumber 即构建号，等待条件写 "
                    + "{\"path\":\"$.buildNumber\",\"op\":\"exists\"}。不要立即重复触发");
        } else {
            result.put("message", "触发请求已被接受（HTTP " + response.status + "），但 Jenkins 未返回 /queue/item/<id>");
            result.put("verifyHint", "用 plugin_jenkins_query action=builds job=" + fullName
                    + " 或 action=queue job=" + fullName + " 核对是否产生新构建；不要立即重复触发");
        }
        return result;
    }

    // ---------------------------------------------------------------- parameters

    private static List<ParameterDefinition> parameterDefinitions(Map<String, Object> detail) {
        List<ParameterDefinition> definitions = new ArrayList<>();
        for (Object rawProperty : asList(detail.get("property"))) {
            Map<String, Object> property = asMap(rawProperty);
            for (Object rawDefinition : asList(property.get("parameterDefinitions"))) {
                Map<String, Object> definition = asMap(rawDefinition);
                String name = text(definition.get("name"));
                if (name == null) {
                    continue;
                }
                definitions.add(new ParameterDefinition(name, parameterType(definition),
                        choices(definition), defaultValue(definition), isSensitiveType(definition),
                        isDynamicValue(definition)));
                if (definitions.size() > 100) {
                    throw new IllegalArgumentException("Job 参数超过 100 个，本插件不支持");
                }
            }
        }
        return definitions;
    }

    private static List<FormField> validateParameters(List<ParameterDefinition> definitions, Object rawParameters,
                                                      List<String> omittedSensitive, List<String> omittedNoDefault,
                                                      List<String> unvalidated) {
        Map<String, String> supplied = suppliedParameters(rawParameters);
        if (definitions.isEmpty()) {
            if (!supplied.isEmpty()) {
                throw new IllegalArgumentException("该 Job 没有构建参数，但请求里带了 parameters（"
                        + String.join("、", supplied.keySet()) + "）；请去掉 parameters 后重试");
            }
            return List.of();
        }
        Map<String, ParameterDefinition> byName = new LinkedHashMap<>();
        for (ParameterDefinition definition : definitions) {
            byName.put(definition.name, definition);
        }
        for (String name : supplied.keySet()) {
            ParameterDefinition definition = byName.get(name);
            if (definition == null) {
                throw new IllegalArgumentException("Job 未定义参数 " + name + "。可用参数：" + namesOf(definitions));
            }
            if (definition.sensitive) {
                throw new IllegalArgumentException("参数 " + name + " 为密码/文件/凭据类，不得经对话传递");
            }
        }
        List<FormField> fields = new ArrayList<>();
        for (ParameterDefinition definition : definitions) {
            if (definition.sensitive) {
                omittedSensitive.add(definition.name);
                continue;
            }
            String value = supplied.get(definition.name);
            if (value == null) {
                value = computedDefault(definition);
            }
            if (value == null) {
                omittedNoDefault.add(definition.name);
                continue;
            }
            fields.add(new FormField(definition.name, normalize(definition, value, unvalidated)));
        }
        return fields;
    }

    private static Map<String, String> suppliedParameters(Object rawParameters) {
        Map<String, String> supplied = new LinkedHashMap<>();
        Object source = rawParameters;
        if (source instanceof String text) {
            if (text.isBlank()) {
                return supplied;
            }
            try {
                source = Json.parse(text);
            } catch (RuntimeException e) {
                throw new IllegalArgumentException("parameters 必须是 [{name, value}] 数组");
            }
        }
        if (source == null) {
            return supplied;
        }
        if (!(source instanceof List<?> items)) {
            throw new IllegalArgumentException("parameters 必须是 [{name, value}] 数组");
        }
        for (Object raw : items) {
            if (!(raw instanceof Map<?, ?>)) {
                throw new IllegalArgumentException("parameters 每一项必须是 {name, value} 对象");
            }
            Map<String, Object> item = asMap(raw);
            String name = text(item.get("name"));
            if (name == null) {
                throw new IllegalArgumentException("parameters 中存在缺少 name 的项");
            }
            Object value = item.get("value");
            if (value == null) {
                throw new IllegalArgumentException("参数 " + name + " 缺少 value；想使用默认值时请省略该参数");
            }
            if (value instanceof Map<?, ?> || value instanceof Iterable<?>) {
                throw new IllegalArgumentException("参数 " + name + " 的 value 必须是字符串（布尔传 \"true\"/\"false\"）");
            }
            if (supplied.put(name, String.valueOf(value)) != null) {
                throw new IllegalArgumentException("参数 " + name + " 重复");
            }
        }
        return supplied;
    }

    private static String computedDefault(ParameterDefinition definition) {
        String configured = definition.defaultValue;
        if (definition.dynamic && (configured == null || configured.isBlank())) {
            return null;
        }
        if (configured != null && (definition.choices.isEmpty() || definition.choices.contains(configured))) {
            return configured;
        }
        if (!definition.choices.isEmpty()) {
            return definition.choices.get(0);
        }
        String type = definition.type.toLowerCase(Locale.ROOT);
        if (type.contains("boolean")) {
            return "false";
        }
        if (type.contains("string") || type.contains("text")) {
            return "";
        }
        return null;
    }

    private static String normalize(ParameterDefinition definition, String value, List<String> unvalidated) {
        String type = definition.type.toLowerCase(Locale.ROOT);
        if (type.contains("boolean")) {
            String normalized = value.trim().toLowerCase(Locale.ROOT);
            if (!normalized.equals("true") && !normalized.equals("false")) {
                throw new IllegalArgumentException("参数 " + definition.name
                        + " 是布尔类型，value 只能是 \"true\" 或 \"false\"");
            }
            return normalized;
        }
        if (!definition.choices.isEmpty()) {
            if (!definition.choices.contains(value)) {
                throw new IllegalArgumentException("参数 " + definition.name + " 的值 \"" + truncate(value, 80)
                        + "\" 不在可选列表中：" + String.join("、", definition.choices));
            }
            return value;
        }
        if (value.length() > 2000) {
            throw new IllegalArgumentException("参数 " + definition.name + " 的 value 超过 2000 字符");
        }
        if (!type.contains("string") && !type.contains("text") && !unvalidated.contains(definition.name)) {
            unvalidated.add(definition.name);
        }
        return value;
    }

    private static String namesOf(List<ParameterDefinition> definitions) {
        List<String> names = new ArrayList<>();
        for (ParameterDefinition definition : definitions) {
            names.add(definition.name + "(" + definition.type + ")");
        }
        return names.isEmpty() ? "（无参数）" : String.join("、", names);
    }

    private static String parameterType(Map<String, Object> definition) {
        String raw = text(definition.get("_class"));
        if (raw == null) {
            raw = text(definition.get("type"));
        }
        if (raw == null) {
            return "unknown";
        }
        int dot = raw.lastIndexOf('.');
        return dot >= 0 ? raw.substring(dot + 1) : raw;
    }

    private static boolean isSensitiveType(Map<String, Object> definition) {
        String haystack = (parameterType(definition) + " " + Objects.toString(definition.get("_class"), "")
                + " " + Objects.toString(definition.get("type"), "")).toLowerCase(Locale.ROOT);
        return haystack.contains("passwordparameter") || haystack.contains("fileparameter")
                || haystack.contains("credentials") || haystack.contains("runparameter")
                || haystack.contains("patchparameter");
    }

    private static boolean isDynamicValue(Map<String, Object> definition) {
        String className = text(definition.get("_class"));
        if (className == null) {
            return false;
        }
        String lower = className.toLowerCase(Locale.ROOT);
        return lower.contains("gitparameter") || lower.contains("listgitbranches");
    }

    private static List<String> choices(Map<String, Object> definition) {
        List<String> result = new ArrayList<>();
        for (Object raw : asList(definition.get("choices"))) {
            String value = raw == null ? null : String.valueOf(raw);
            if (value != null && !value.isEmpty() && result.size() < 100) {
                result.add(value);
            }
        }
        return result;
    }

    private static String defaultValue(Map<String, Object> definition) {
        Map<String, Object> defaultValue = asMap(definition.get("defaultParameterValue"));
        Object value = defaultValue.get("value");
        return value == null ? null : String.valueOf(value);
    }

    private static String formBody(List<FormField> fields) {
        StringBuilder builder = new StringBuilder();
        for (FormField field : fields) {
            if (!builder.isEmpty()) {
                builder.append('&');
            }
            builder.append(URLEncoder.encode(field.name, StandardCharsets.UTF_8));
            builder.append('=');
            builder.append(URLEncoder.encode(field.value, StandardCharsets.UTF_8));
        }
        return builder.toString();
    }

    private static Map<String, String> usedMap(List<FormField> fields) {
        Map<String, String> used = new LinkedHashMap<>();
        for (FormField field : fields) {
            used.put(field.name, field.value);
        }
        return used;
    }

    private static String queueId(String location) {
        if (location == null) {
            return null;
        }
        Matcher matcher = QUEUE_ITEM.matcher(location);
        return matcher.find() ? matcher.group(1) : null;
    }

    private static boolean mentionsCrumb(String body) {
        return body != null && body.toLowerCase(Locale.ROOT).contains("crumb");
    }

    private static String jsessionCookie(List<String> setCookies) {
        if (setCookies == null) {
            return null;
        }
        for (String header : setCookies) {
            if (header == null) {
                continue;
            }
            Matcher matcher = JSESSIONID.matcher(header);
            if (matcher.find()) {
                return "JSESSIONID=" + matcher.group(1);
            }
        }
        return null;
    }

    private static String requireJob(Map<String, Object> args) {
        String job = text(args.get("job"));
        if (job == null) {
            throw new IllegalArgumentException("缺少 job（fullName，如 team/backend/app）");
        }
        return job;
    }

    // ---------------------------------------------------------------- instance config

    private Instance requireInstance(Map<String, Object> args) {
        String requested = text(args.get("instance"));
        Instance instance;
        if (requested != null) {
            instance = instances.get(requested);
            if (instance == null) {
                throw new IllegalArgumentException("未知实例：" + requested + "。可用实例：" + names());
            }
        } else if (defaultInstance != null) {
            instance = instances.get(defaultInstance);
            if (instance == null) {
                throw new IllegalArgumentException("defaultInstance 配置为 " + defaultInstance
                        + "，但实例列表中没有它。可用实例：" + names());
            }
        } else if (instances.size() == 1) {
            instance = instances.values().iterator().next();
        } else if (instances.isEmpty()) {
            throw new IllegalStateException(configError != null ? configError : "未配置 Jenkins 实例");
        } else {
            throw new IllegalArgumentException("存在多个 Jenkins 实例，请用 instance 指定：" + names());
        }
        if (instance.token == null) {
            throw new IllegalStateException("实例 " + instance.name + " 未配置 API Token：请在插件管理 > 配置 > 实例表格的 "
                    + "API Token 列补上");
        }
        return instance;
    }

    private String names() {
        return instances.isEmpty() ? "（无）" : String.join("、", instances.keySet());
    }

    private static Map<String, Instance> parseInstances(Object raw) {
        if (!(raw instanceof List<?> rows) || rows.isEmpty()) {
            throw new IllegalArgumentException("未配置 Jenkins 实例：请在插件管理 > 配置 > 实例表格中至少添加一个实例");
        }
        Map<String, Instance> result = new LinkedHashMap<>();
        int index = 0;
        for (Object element : rows) {
            index++;
            if (!(element instanceof Map<?, ?> row)) {
                throw new IllegalArgumentException("实例配置第 " + index + " 行格式错误");
            }
            String name = text(row.get("name"));
            if (name == null) {
                throw new IllegalArgumentException("实例配置第 " + index + " 行：名称不能为空");
            }
            if (!INSTANCE_NAME.matcher(name).matches()) {
                throw new IllegalArgumentException("实例 " + name + "：名称只能用字母、数字、下划线、短横线（1-32 位）");
            }
            if (result.containsKey(name)) {
                throw new IllegalArgumentException("实例 " + name + " 重复");
            }
            String baseUrl = normalizeBaseUrl(text(row.get("url")), name);
            String username = text(row.get("username"));
            if (username == null) {
                throw new IllegalArgumentException("实例 " + name + "：用户名不能为空");
            }
            if (username.contains(":")) {
                throw new IllegalArgumentException("实例 " + name + "：用户名不能包含冒号");
            }
            String token = text(row.get("token"));
            boolean allowTrigger = booleanValue(row.get("allowTrigger"), false);
            result.put(name, new Instance(name, baseUrl, username, token, allowTrigger));
            if (result.size() > MAX_INSTANCES) {
                throw new IllegalArgumentException("实例数量超过上限 " + MAX_INSTANCES + " 个");
            }
        }
        return result;
    }

    private static String normalizeBaseUrl(String raw, String instanceName) {
        String prefix = "实例 " + instanceName + "：";
        String value = raw == null ? "" : raw.trim();
        if (value.isEmpty()) {
            throw new IllegalArgumentException(prefix + "地址不能为空");
        }
        int jobIndex = value.indexOf("/job/");
        int viewIndex = value.indexOf("/view/");
        int cut = -1;
        if (jobIndex >= 0) {
            cut = jobIndex;
        }
        if (viewIndex >= 0 && (cut < 0 || viewIndex < cut)) {
            cut = viewIndex;
        }
        if (cut >= 0) {
            value = value.substring(0, cut);
        }
        while (value.endsWith("/")) {
            value = value.substring(0, value.length() - 1);
        }
        URI uri;
        try {
            uri = URI.create(value);
        } catch (RuntimeException e) {
            throw new IllegalArgumentException(prefix + "地址不是合法 URL");
        }
        String scheme = uri.getScheme();
        if (scheme == null || uri.getHost() == null
                || !(scheme.equalsIgnoreCase("http") || scheme.equalsIgnoreCase("https"))) {
            throw new IllegalArgumentException(prefix + "地址必须是 http(s)，例如 https://jenkins.example.com");
        }
        if (uri.getUserInfo() != null) {
            throw new IllegalArgumentException(prefix + "地址不要包含用户名密码");
        }
        if (uri.getQuery() != null || uri.getFragment() != null) {
            throw new IllegalArgumentException(prefix + "地址不要包含 ? 或 #");
        }
        String path = uri.getRawPath() == null ? "" : uri.getRawPath();
        if (path.contains("..")) {
            throw new IllegalArgumentException(prefix + "地址路径不能包含 ..");
        }
        return scheme.toLowerCase(Locale.ROOT) + "://" + uri.getRawAuthority() + path;
    }

    // ---------------------------------------------------------------- paths

    private static String jobPath(String fullName) {
        String value = fullName == null ? "" : fullName.trim();
        if (value.isEmpty()) {
            throw new IllegalArgumentException("缺少 job（fullName，如 team/backend/app）");
        }
        String lowered = value.toLowerCase(Locale.ROOT);
        if (lowered.contains("://") || lowered.startsWith("http:") || lowered.startsWith("https:")) {
            throw new IllegalArgumentException("job 请传 fullName（如 team/backend/app），不要传完整 URL");
        }
        if (value.startsWith("/") || value.endsWith("/") || value.contains("//")) {
            throw new IllegalArgumentException("job 格式不正确：不要以 / 开头或结尾，也不要包含 //");
        }
        if (value.length() > 800) {
            throw new IllegalArgumentException("job 名称过长");
        }
        String[] segments = value.split("/", -1);
        if (segments.length > 8) {
            throw new IllegalArgumentException("job 层级过深（最多 8 层）");
        }
        StringBuilder builder = new StringBuilder();
        for (String segment : segments) {
            builder.append("/job/").append(encodeSegment(segment, "job"));
        }
        return builder.toString();
    }

    private static String encodeSegment(String raw, String label) {
        String value = raw == null ? "" : raw.trim();
        if (value.isEmpty() || value.equals(".") || value.equals("..")) {
            throw new IllegalArgumentException(label + " 名称不合法：" + raw);
        }
        if (value.length() > 200) {
            throw new IllegalArgumentException(label + " 名称过长：" + truncate(raw, 40));
        }
        if (CONTROL.matcher(value).find() || value.indexOf('\\') >= 0 || value.indexOf('?') >= 0
                || value.indexOf('#') >= 0 || value.indexOf('%') >= 0 || value.indexOf('|') >= 0) {
            throw new IllegalArgumentException(label + " 名称包含非法字符：" + truncate(raw, 60));
        }
        StringBuilder builder = new StringBuilder();
        for (byte rawByte : value.getBytes(StandardCharsets.UTF_8)) {
            int current = rawByte & 0xff;
            if ((current >= 'a' && current <= 'z') || (current >= 'A' && current <= 'Z')
                    || (current >= '0' && current <= '9') || current == '-' || current == '_'
                    || current == '.' || current == '~') {
                builder.append((char) current);
            } else {
                builder.append('%').append(HEX[current >> 4]).append(HEX[current & 0x0f]);
            }
        }
        return builder.toString();
    }

    // ---------------------------------------------------------------- http

    private final class Http {

        private final Instance instance;

        private Http(Instance instance) {
            this.instance = instance;
        }

        private HttpResponse get(String pathAndQuery, Deadline deadline) {
            return send("GET", pathAndQuery, null, Map.of(), deadline);
        }

        private HttpResponse postForm(String pathAndQuery, String body, Crumb crumb, Deadline deadline) {
            Map<String, String> headers = new LinkedHashMap<>();
            headers.put("Content-Type", "application/x-www-form-urlencoded; charset=UTF-8");
            if (crumb != null) {
                headers.put(crumb.field, crumb.value);
                if (crumb.cookie != null) {
                    headers.put("Cookie", crumb.cookie);
                }
            }
            return send("POST", pathAndQuery, body, headers, deadline);
        }

        private Crumb crumb(Deadline deadline) {
            HttpResponse response = send("GET", "/crumbIssuer/api/json", null,
                    Map.of("Accept", "application/json"), deadline);
            if (isRedirect(response.status) || response.status == 401) {
                check(response, "获取 CSRF crumb");
                return null;
            }
            if (response.status < 200 || response.status >= 300) {
                return null;
            }
            Map<String, Object> root;
            try {
                root = asMap(Json.parse(response.body));
            } catch (RuntimeException e) {
                return null;
            }
            String value = text(root.get("crumb"));
            if (value == null) {
                return null;
            }
            return new Crumb(textOr(root.get("crumbRequestField"), "Jenkins-Crumb"), value,
                    jsessionCookie(response.setCookies));
        }

        private HttpResponse send(String method, String pathAndQuery, String body,
                                  Map<String, String> headers, Deadline deadline) {
            HttpURLConnection connection = null;
            try {
                URI uri = buildUri(instance.baseUrl, pathAndQuery);
                connection = (HttpURLConnection) uri.toURL().openConnection();
                if (connection instanceof HttpsURLConnection https && insecureSkipTlsVerify && TRUST_ALL != null) {
                    https.setSSLSocketFactory(TRUST_ALL.getSocketFactory());
                    https.setHostnameVerifier(TRUST_ALL_HOSTS);
                }
                int timeoutSeconds = Math.max(1, Math.min(requestTimeoutSeconds, deadline.remainingSeconds()));
                connection.setRequestMethod(method);
                connection.setInstanceFollowRedirects(false);
                connection.setConnectTimeout(timeoutSeconds * 1000);
                connection.setReadTimeout(timeoutSeconds * 1000);
                connection.setRequestProperty("Authorization", instance.authorization());
                connection.setRequestProperty("Accept", "application/json");
                connection.setRequestProperty("Accept-Encoding", "identity");
                connection.setRequestProperty("User-Agent", USER_AGENT);
                headers.forEach(connection::setRequestProperty);
                if (body != null) {
                    byte[] payload = body.getBytes(StandardCharsets.UTF_8);
                    connection.setDoOutput(true);
                    connection.setFixedLengthStreamingMode(payload.length);
                    try (OutputStream output = connection.getOutputStream()) {
                        output.write(payload);
                    }
                }
                int status = connection.getResponseCode();
                InputStream stream = status >= 400 ? connection.getErrorStream() : connection.getInputStream();
                StringBuilder text = new StringBuilder();
                boolean truncated = false;
                if (stream != null) {
                    try (InputStream input = stream; Reader reader = new InputStreamReader(input, StandardCharsets.UTF_8)) {
                        char[] buffer = new char[8192];
                        int total = 0;
                        int read;
                        while ((read = reader.read(buffer)) > 0) {
                            if (total + read > MAX_JSON_CHARS) {
                                text.append(buffer, 0, Math.max(0, MAX_JSON_CHARS - total));
                                truncated = true;
                                break;
                            }
                            text.append(buffer, 0, read);
                            total += read;
                        }
                    }
                }
                return new HttpResponse(status, text.toString(), connection.getContentType(),
                        connection.getHeaderField("Location"), connection.getHeaderField("X-Error"),
                        setCookies(connection), truncated);
            } catch (IOException e) {
                throw new ApiException(0, "连接 Jenkins 实例 " + instance.name + " 失败：" + safeMessage(e));
            } finally {
                if (connection != null) {
                    connection.disconnect();
                }
            }
        }

        private List<String> setCookies(HttpURLConnection connection) {
            List<String> cookies = new ArrayList<>();
            for (Map.Entry<String, List<String>> entry : connection.getHeaderFields().entrySet()) {
                if (entry.getKey() != null && entry.getKey().equalsIgnoreCase("Set-Cookie") && entry.getValue() != null) {
                    cookies.addAll(entry.getValue());
                }
            }
            return cookies;
        }

        private String safeMessage(Exception e) {
            String message = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
            return redact(message).replace('\n', ' ').replace('\r', ' ');
        }
    }

    // ---------------------------------------------------------------- errors

    private void check(HttpResponse response, String what) {
        int status = response.status;
        if (status >= 200 && status < 300) {
            return;
        }
        if (isRedirect(status)) {
            String target = response.location == null ? "" : response.location;
            if (target.toLowerCase(Locale.ROOT).contains("/login")
                    || target.toLowerCase(Locale.ROOT).contains("/securityrealm")) {
                throw new ApiException(status, "认证失败：Jenkins 将请求重定向到登录页。请检查用户名/API Token，"
                        + "或反向代理是否要求额外登录（" + what + "）");
            }
            throw new ApiException(status, "Jenkins 返回重定向（HTTP " + status + "）"
                    + (target.isEmpty() ? "" : "到 " + truncateLine(redact(target), 200))
                    + "，插件拒绝跟随。请检查实例地址是否包含正确的 context path");
        }
        String detail = apiMessage(response);
        switch (status) {
            case 400 -> throw new ApiException(400, "Jenkins 拒绝了请求（400）：" + detail);
            case 401 -> throw new ApiException(401, "认证失败（401）：用户名或 API Token 错误/已过期。"
                    + "注意 Token 必须是在 Jenkins 用户设置里生成的 API Token，不是登录密码");
            case 403 -> throw new ApiException(403, "无权限（403）：" + what
                    + "。当前用户可能缺少 Job/Build 权限；文件夹需要逐级授权");
            case 404 -> throw new ApiException(404, "未找到（404）：" + what
                    + "。Jenkins 对无读权限的资源也返回 404，请确认 Job 名称正确且有权限");
            case 429 -> throw new ApiException(429, "Jenkins 限流（429），请稍后重试");
            default -> {
                if (status >= 500) {
                    throw new ApiException(status, "Jenkins 服务端错误（HTTP " + status + "）：" + detail
                            + "。可稍后重试或检查 Jenkins 实例状态");
                }
                throw new ApiException(status, "Jenkins 请求失败（HTTP " + status + "）：" + detail);
            }
        }
    }

    private Map<String, Object> json(HttpResponse response, String what) {
        check(response, what);
        String body = response.body;
        if (body == null || body.isBlank()) {
            throw new ApiException(response.status, what + "：Jenkins 返回了空响应");
        }
        if (isHtml(response.contentType, body)) {
            throw new ApiException(0, what + "：Jenkins 返回了 HTML 页面"
                    + (htmlTitle(body).isEmpty() ? "" : "（" + htmlTitle(body) + "）")
                    + "，可能是登录页、反向代理错误或权限被重定向。请检查实例地址与登录状态");
        }
        try {
            return asMap(Json.parse(body));
        } catch (RuntimeException e) {
            throw new ApiException(0, what + "：响应不是合法 JSON（"
                    + truncateLine(redact(body), 200) + "）");
        }
    }

    private String apiMessage(HttpResponse response) {
        String body = response.body == null ? "" : response.body;
        if (body.isBlank()) {
            return response.xError == null ? "无响应内容" : truncateLine(redact(response.xError), 300);
        }
        if (isHtml(response.contentType, body)) {
            String title = htmlTitle(body);
            return "HTML 页面" + (title.isEmpty() ? "" : "（" + title + "）") + "，可能是登录页或反向代理错误页";
        }
        try {
            Map<String, Object> root = asMap(Json.parse(body));
            String message = firstNonNull(text(root.get("message")), text(root.get("error")),
                    text(root.get("detail")));
            if (message != null) {
                return truncateLine(redact(message), 300);
            }
        } catch (RuntimeException ignored) {
            // 非 JSON 错误体按原文返回
        }
        String fallback = response.xError != null ? response.xError : body;
        return truncateLine(redact(fallback.strip()), 300);
    }

    private String redact(String message) {
        if (message == null || message.isEmpty()) {
            return "";
        }
        String result = message;
        for (Instance instance : instances.values()) {
            if (instance.token != null && instance.token.length() >= 4) {
                result = result.replace(instance.token, "***");
                result = result.replace(instance.authorization(), "Basic ***");
            }
        }
        return result;
    }

    // ---------------------------------------------------------------- helpers

    private static URI buildUri(String base, String pathAndQuery) {
        String path = pathAndQuery;
        String query = null;
        int index = pathAndQuery.indexOf('?');
        if (index >= 0) {
            path = pathAndQuery.substring(0, index);
            query = pathAndQuery.substring(index + 1);
        }
        String full = base + path;
        if (query != null) {
            full = full + "?" + encodeQuery(query);
        }
        return URI.create(full);
    }

    private static String encodeQuery(String query) {
        StringBuilder builder = new StringBuilder(query.length() + 16);
        for (int index = 0; index < query.length(); index++) {
            char current = query.charAt(index);
            if (current == '[' || current == ']' || current == '{' || current == '}' || current == ' '
                    || current == '"' || current == '<' || current == '>' || current == '|'
                    || current == '\\' || current == '^' || current == '`' || current == '%' || current == '#') {
                for (byte raw : String.valueOf(current).getBytes(StandardCharsets.UTF_8)) {
                    int value = raw & 0xff;
                    builder.append('%').append(HEX[value >> 4]).append(HEX[value & 0x0f]);
                }
            } else {
                builder.append(current);
            }
        }
        return builder.toString();
    }

    private static boolean isRedirect(int status) {
        return status == 301 || status == 302 || status == 303 || status == 307 || status == 308;
    }

    private static boolean isHtml(String contentType, String body) {
        if (contentType != null && contentType.toLowerCase(Locale.ROOT).contains("text/html")) {
            return true;
        }
        String trimmed = body == null ? "" : body.stripLeading();
        return trimmed.startsWith("<");
    }

    private static String htmlTitle(String body) {
        if (body == null) {
            return "";
        }
        Matcher matcher = HTML_TITLE.matcher(body);
        if (!matcher.find()) {
            return "";
        }
        String title = matcher.group(1).replaceAll("(?s)<[^>]*>", " ").replace("&nbsp;", " ");
        return truncateLine(title.replaceAll("\\s+", " ").strip(), 200);
    }

    private static String text(Object value) {
        if (value == null) {
            return null;
        }
        String text = String.valueOf(value).trim();
        return text.isEmpty() ? null : text;
    }

    private static String textOr(Object value, String fallback) {
        String text = text(value);
        return text == null ? fallback : text;
    }

    private static String firstNonNull(String... values) {
        for (String value : values) {
            if (value != null) {
                return value;
            }
        }
        return null;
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
        String text = String.valueOf(value).trim();
        if (text.isEmpty()) {
            return fallback;
        }
        return Boolean.parseBoolean(text);
    }

    private static int clamp(int value, int min, int max) {
        return Math.max(min, Math.min(max, value));
    }

    private static String truncate(String value, int max) {
        if (value == null) {
            return "";
        }
        return value.length() <= max ? value : value.substring(0, max) + "…";
    }

    private static String truncateLine(String value, int max) {
        if (value == null) {
            return "";
        }
        String single = value.replace('\n', ' ').replace('\r', ' ').replaceAll("\\s+", " ").strip();
        return single.length() <= max ? single : single.substring(0, max) + "…";
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> asMap(Object value) {
        return value instanceof Map<?, ?> map ? (Map<String, Object>) map : Map.of();
    }

    @SuppressWarnings("unchecked")
    private static List<Object> asList(Object value) {
        return value instanceof List<?> list ? (List<Object>) list : List.of();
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

    private static final class Instance {
        final String name;
        final String baseUrl;
        final String username;
        final String token;
        final boolean allowTrigger;

        private Instance(String name, String baseUrl, String username, String token, boolean allowTrigger) {
            this.name = name;
            this.baseUrl = baseUrl;
            this.username = username;
            this.token = token;
            this.allowTrigger = allowTrigger;
        }

        private String authorization() {
            String raw = username + ":" + (token == null ? "" : token);
            return "Basic " + Base64.getEncoder().encodeToString(raw.getBytes(StandardCharsets.UTF_8));
        }
    }

    private static final class Deadline {
        private final long endNanos;

        private Deadline(int seconds) {
            this.endNanos = System.nanoTime() + seconds * 1_000_000_000L;
        }

        private int remainingSeconds() {
            long remainingMillis = (endNanos - System.nanoTime()) / 1_000_000L;
            return (int) Math.max(1L, remainingMillis / 1000L);
        }
    }

    private record ParameterDefinition(String name, String type, List<String> choices,
                                       String defaultValue, boolean sensitive, boolean dynamic) {
    }

    private record FormField(String name, String value) {
    }

    private record Crumb(String field, String value, String cookie) {
    }

    private record HttpResponse(int status, String body, String contentType, String location,
                                String xError, List<String> setCookies, boolean truncated) {
    }

    private static final class ApiException extends RuntimeException {
        private static final long serialVersionUID = 1L;
        final int status;

        private ApiException(int status, String message) {
            super(message);
            this.status = status;
        }
    }

    // ---------------------------------------------------------------- json

    private static final class Json {

        private final String source;
        private int index;

        private Json(String source) {
            this.source = source;
        }

        private static Object parse(String text) {
            Json parser = new Json(text);
            parser.skipWhitespace();
            Object value = parser.readValue();
            parser.skipWhitespace();
            if (parser.index < parser.source.length()) {
                throw parser.error("存在多余内容");
            }
            return value;
        }

        private Object readValue() {
            if (index >= source.length()) {
                throw error("意外结束");
            }
            return switch (source.charAt(index)) {
                case '{' -> readObject();
                case '[' -> readArray();
                case '"' -> readString();
                case 't' -> readLiteral("true", Boolean.TRUE);
                case 'f' -> readLiteral("false", Boolean.FALSE);
                case 'n' -> readLiteral("null", null);
                default -> readNumber();
            };
        }

        private Map<String, Object> readObject() {
            Map<String, Object> result = new LinkedHashMap<>();
            index++;
            skipWhitespace();
            if (peek() == '}') {
                index++;
                return result;
            }
            while (true) {
                skipWhitespace();
                String key = readString();
                skipWhitespace();
                if (peek() != ':') {
                    throw error("缺少 ':'");
                }
                index++;
                skipWhitespace();
                result.put(key, readValue());
                skipWhitespace();
                char next = next();
                if (next == '}') {
                    return result;
                }
                if (next != ',') {
                    throw error("缺少 ',' 或 '}'");
                }
            }
        }

        private List<Object> readArray() {
            List<Object> result = new ArrayList<>();
            index++;
            skipWhitespace();
            if (peek() == ']') {
                index++;
                return result;
            }
            while (true) {
                skipWhitespace();
                result.add(readValue());
                skipWhitespace();
                char next = next();
                if (next == ']') {
                    return result;
                }
                if (next != ',') {
                    throw error("缺少 ',' 或 ']'");
                }
            }
        }

        private String readString() {
            if (peek() != '"') {
                throw error("期望字符串");
            }
            index++;
            StringBuilder result = new StringBuilder();
            while (index < source.length()) {
                char current = source.charAt(index++);
                if (current == '"') {
                    return result.toString();
                }
                if (current != '\\') {
                    result.append(current);
                    continue;
                }
                if (index >= source.length()) {
                    throw error("转义不完整");
                }
                char escaped = source.charAt(index++);
                switch (escaped) {
                    case '"' -> result.append('"');
                    case '\\' -> result.append('\\');
                    case '/' -> result.append('/');
                    case 'b' -> result.append('\b');
                    case 'f' -> result.append('\f');
                    case 'n' -> result.append('\n');
                    case 'r' -> result.append('\r');
                    case 't' -> result.append('\t');
                    case 'u' -> {
                        if (index + 4 > source.length()) {
                            throw error("Unicode 转义不完整");
                        }
                        result.append((char) Integer.parseInt(source.substring(index, index + 4), 16));
                        index += 4;
                    }
                    default -> throw error("非法转义 \\" + escaped);
                }
            }
            throw error("字符串未闭合");
        }

        private Number readNumber() {
            int start = index;
            while (index < source.length()) {
                char current = source.charAt(index);
                if (current == '-' || current == '+' || current == '.' || current == 'e' || current == 'E'
                        || (current >= '0' && current <= '9')) {
                    index++;
                } else {
                    break;
                }
            }
            if (start == index) {
                throw error("非法值");
            }
            String raw = source.substring(start, index);
            if (raw.contains(".") || raw.contains("e") || raw.contains("E")) {
                return Double.parseDouble(raw);
            }
            try {
                return Long.parseLong(raw);
            } catch (NumberFormatException e) {
                return new java.math.BigInteger(raw);
            }
        }

        private Object readLiteral(String literal, Object value) {
            if (!source.startsWith(literal, index)) {
                throw error("非法值");
            }
            index += literal.length();
            return value;
        }

        private void skipWhitespace() {
            while (index < source.length() && Character.isWhitespace(source.charAt(index))) {
                index++;
            }
        }

        private char peek() {
            if (index >= source.length()) {
                throw error("意外结束");
            }
            return source.charAt(index);
        }

        private char next() {
            char value = peek();
            index++;
            return value;
        }

        private IllegalArgumentException error(String message) {
            return new IllegalArgumentException("JSON 解析失败（位置 " + index + "）：" + message);
        }
    }
}
