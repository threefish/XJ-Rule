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

import cn.xjbpm.rule.plugin.api.PluginTool;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 文生图工具 - 调用硅基流动（SiliconFlow）图像生成接口，把文字描述转换成图片。
 * <p>
 * 接口: POST https://api.siliconflow.cn/v1/images/generations
 * 返回: {"images":[{"url":"..."}],"timings":{"inference":0.1},"seed":0}
 * <p>
 * 图片以远程 URL 形式返回，不返回 base64，避免撑爆模型上下文。
 * <p>
 * 宿主编译插件时只会送进 {@code className} 对应的那一个源文件，
 * 因此 JSON 读写以内嵌类形式放在本文件中，不拆成辅助类。
 */
public class GenerateImageTool implements PluginTool {

    /**
     * SiliconFlow API Key 从插件配置（插件管理 > 配置 > apiKey）读取，
     * 未配置时回退到环境变量 SILICONFLOW_API_KEY，方便脱离宿主本地调试。
     */
    private static final String API_KEY_ENV = "SILICONFLOW_API_KEY";
    private static final String DEFAULT_API_URL = "https://api.siliconflow.cn/v1/images/generations";

    /**
     * 固定使用 Kolors：该模型在 SiliconFlow 免费，且实测端到端仅约 4 秒（Qwen-Image 要 20-27 秒）。
     * 故意不开放为工具参数，避免 LLM 自行选择到计费模型。换模型改这一行并重新打包上传。
     */
    private static final String MODEL = "Kwai-Kolors/Kolors";

    /** Kolors 支持的尺寸，写死便于在不合法时直接给出可用列表。换模型需同步调整。 */
    private static final List<String> SUPPORTED_IMAGE_SIZES =
            List.of("1024x1024", "960x1280", "768x1024", "720x1440", "720x1280");

    /** 文生图是慢接口，官方模型实测十几秒到几十秒，留出足够余量。 */
    private static final Duration REQUEST_TIMEOUT = Duration.ofSeconds(120);
    private static final Duration CONNECT_TIMEOUT = Duration.ofSeconds(15);

    /** worker 常驻后复用同一个 client，连接池与 TLS 会话才能跨调用生效 */
    private static final HttpClient HTTP = HttpClient.newBuilder()
            .connectTimeout(CONNECT_TIMEOUT)
            .followRedirects(HttpClient.Redirect.NORMAL)
            .build();

    private static final long MIN_SEED = -1L;
    private static final long MAX_SEED = 9_999_999_999L;
    private static final int MAX_BODY_IN_ERROR = 500;

    private String apiKey;
    private String apiUrl = DEFAULT_API_URL;

    /**
     * 宿主在每次执行前注入插件配置。优先级：配置 > 环境变量 > 代码默认值。
     * 本地单独调试时可以传空 Map，直接依赖环境变量。
     */
    @Override
    public void configure(Map<String, Object> config) {
        Map<String, Object> values = config == null ? Map.of() : config;
        String configuredKey = text(values.get("apiKey"));
        this.apiKey = configuredKey != null ? configuredKey : text(System.getenv(API_KEY_ENV));
        String configuredUrl = text(values.get("baseUrl"));
        this.apiUrl = configuredUrl != null ? configuredUrl : DEFAULT_API_URL;
    }

    @Override
    public Object execute(Map<String, Object> args) throws Exception {
        Map<String, Object> input = args == null ? Map.of() : args;
        String prompt = requireText(input, "prompt");

        Map<String, Object> body = new LinkedHashMap<>();
        body.put("model", MODEL);
        body.put("prompt", prompt);
        putIfPresent(body, "negative_prompt", optText(input, "negative_prompt", null));

        String imageSize = optText(input, "image_size", null);
        if (imageSize != null) {
            body.put("image_size", validateImageSize(imageSize));
        }
        Integer steps = optInt(input, "num_inference_steps", 1, 100);
        if (steps != null) {
            body.put("num_inference_steps", steps);
        }
        Double guidanceScale = optNumber(input, "guidance_scale", 0.0, 20.0);
        if (guidanceScale != null) {
            body.put("guidance_scale", guidanceScale);
        }
        Long seed = optLong(input, "seed", MIN_SEED, MAX_SEED);
        if (seed != null) {
            body.put("seed", seed);
        }

        String apiKey = resolveApiKey();
        String requestJson = Json.write(body);

        HttpRequest request = HttpRequest.newBuilder()
                .uri(URI.create(apiUrl))
                .timeout(REQUEST_TIMEOUT)
                .header("Authorization", "Bearer " + apiKey)
                .header("Content-Type", "application/json")
                .header("Accept", "application/json")
                .header("User-Agent", "xj-rule-plugin-siliconflow-image/1.0")
                .POST(HttpRequest.BodyPublishers.ofString(requestJson, StandardCharsets.UTF_8))
                .build();

        long start = System.currentTimeMillis();
        HttpResponse<String> response = HTTP.send(request,
                HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        long elapsedMillis = System.currentTimeMillis() - start;

        String raw = response.body() == null ? "" : response.body();
        Object parsed = tryParse(raw);
        int status = response.statusCode();

        if (status < 200 || status >= 300) {
            throw new IllegalStateException(buildHttpError(status, parsed, raw));
        }

        List<String> urls = extractImageUrls(parsed);
        if (urls.isEmpty()) {
            throw new IllegalStateException("接口未返回图片地址: " + abbreviate(raw));
        }

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("success", true);
        result.put("model", body.get("model"));
        result.put("prompt", prompt);
        result.put("imageUrl", urls.get(0));
        if (urls.size() > 1) {
            // SiliconFlow 的预签名 URL 约 2KB，只有一张时不重复输出，少占模型上下文
            result.put("imageUrls", urls);
        }
        Object responseSeed = field(parsed, "seed");
        if (responseSeed != null) {
            result.put("seed", responseSeed);
        }
        Object inference = nestedField(parsed, "timings", "inference");
        if (inference != null) {
            result.put("inferenceSeconds", inference);
        }
        result.put("elapsedMillis", elapsedMillis);
        return result;
    }

    private String resolveApiKey() {
        if (apiKey == null) {
            throw new IllegalStateException("未配置 SiliconFlow API Key：请在插件管理 > 配置中填写 apiKey，"
                    + "或为后端进程设置环境变量 " + API_KEY_ENV);
        }
        return apiKey;
    }

    /** 仅用于本地测试判断是否具备联网条件（配置未注入时只看环境变量）。 */
    static String configuredApiKey() {
        return text(System.getenv(API_KEY_ENV));
    }

    private static String text(Object value) {
        if (value == null) {
            return null;
        }
        String text = String.valueOf(value).trim();
        return text.isEmpty() ? null : text;
    }

    private String requireText(Map<String, Object> args, String key) {
        String value = optText(args, key, null);
        if (value == null) {
            throw new IllegalArgumentException(key + " 参数不能为空");
        }
        return value;
    }

    private String optText(Map<String, Object> args, String key, String fallback) {
        Object value = args.get(key);
        if (value == null) {
            return fallback;
        }
        String text = String.valueOf(value).trim();
        return text.isEmpty() ? fallback : text;
    }

    private void putIfPresent(Map<String, Object> body, String key, String value) {
        if (value != null) {
            body.put(key, value);
        }
    }

    private Integer optInt(Map<String, Object> args, String key, long min, long max) {
        Long value = optLong(args, key, min, max);
        return value == null ? null : value.intValue();
    }

    private Long optLong(Map<String, Object> args, String key, long min, long max) {
        Double value = optNumber(args, key, min, max);
        return value == null ? null : Math.round(value);
    }

    private Double optNumber(Map<String, Object> args, String key, double min, double max) {
        Object value = args.get(key);
        if (value == null) {
            return null;
        }
        double num;
        if (value instanceof Number n) {
            num = n.doubleValue();
        } else {
            String text = String.valueOf(value).trim();
            if (text.isEmpty()) {
                return null;
            }
            try {
                num = Double.parseDouble(text);
            } catch (NumberFormatException e) {
                throw new IllegalArgumentException(key + " 必须是数字，当前值: " + text);
            }
        }
        if (num < min || num > max) {
            throw new IllegalArgumentException(key + " 取值需在 " + min + " 到 " + max + " 之间，当前值: " + num);
        }
        return num;
    }

    private String validateImageSize(String imageSize) {
        String normalized = imageSize.toLowerCase().replace(" ", "");
        if (!SUPPORTED_IMAGE_SIZES.contains(normalized)) {
            throw new IllegalArgumentException("当前模型的 image_size 仅支持 "
                    + String.join("、", SUPPORTED_IMAGE_SIZES) + "，当前值: " + imageSize);
        }
        return normalized;
    }

    private Object tryParse(String raw) {
        if (raw == null || raw.trim().isEmpty()) {
            return null;
        }
        try {
            return Json.parse(raw);
        } catch (RuntimeException e) {
            return null;
        }
    }

    private String buildHttpError(int status, Object parsed, String raw) {
        StringBuilder message = new StringBuilder("SiliconFlow 文生图请求失败，HTTP ").append(status);
        Object serverMessage = parsed != null ? field(parsed, "message") : null;
        if (serverMessage == null && parsed != null) {
            serverMessage = nestedField(parsed, "error", "message");
        }
        Object code = parsed != null ? field(parsed, "code") : null;
        if (serverMessage != null) {
            message.append("，服务端提示: ").append(serverMessage);
        }
        if (code != null) {
            message.append("（code=").append(code).append("）");
        }
        switch (status) {
            case 400 -> message.append("：请求参数不合法，请检查 model 与 image_size 是否匹配该模型");
            case 401, 403 -> message.append("：API Key 无效或无权限，请核对密钥与计费类型");
            case 402 -> message.append("：SiliconFlow 账户余额不足，请充值后重试");
            case 429 -> message.append("：触发限流，请稍后重试");
            default -> {
                if (status >= 500) {
                    message.append("：SiliconFlow 服务异常，请稍后重试");
                }
            }
        }
        if (serverMessage == null) {
            message.append("，响应: ").append(abbreviate(raw));
        }
        return message.toString();
    }

    private List<String> extractImageUrls(Object parsed) {
        List<String> urls = new ArrayList<>();
        Object images = field(parsed, "images");
        if (images instanceof List<?> list) {
            for (Object item : list) {
                if (item instanceof Map<?, ?> map) {
                    Object url = map.get("url");
                    if (url instanceof String s && !s.trim().isEmpty()) {
                        urls.add(s.trim());
                    }
                } else if (item instanceof String s && !s.trim().isEmpty()) {
                    urls.add(s.trim());
                }
            }
        }
        if (urls.isEmpty()) {
            Object single = field(parsed, "image");
            if (single instanceof String s && !s.trim().isEmpty()) {
                urls.add(s.trim());
            }
        }
        return urls;
    }

    @SuppressWarnings("unchecked")
    private Object field(Object parsed, String key) {
        if (parsed instanceof Map<?, ?> map) {
            return ((Map<String, Object>) map).get(key);
        }
        return null;
    }

    private Object nestedField(Object parsed, String outerKey, String innerKey) {
        return field(field(parsed, outerKey), innerKey);
    }

    private String abbreviate(String text) {
        if (text == null) {
            return "";
        }
        String oneLine = text.replaceAll("\\s+", " ").trim();
        return oneLine.length() <= MAX_BODY_IN_ERROR
                ? oneLine
                : oneLine.substring(0, MAX_BODY_IN_ERROR) + "...";
    }

    /**
     * 极简 JSON 读写 - 只依赖 JDK，避免插件在宿主机编译期依赖第三方库。
     * <p>
     * write 支持 Map / Iterable / String / Number / Boolean / null；
     * parse 把对象解析为 LinkedHashMap、数组解析为 List、整数解析为 Long、小数解析为 Double。
     */
    static final class Json {

        private Json() {
        }

        static String write(Object value) {
            StringBuilder sb = new StringBuilder();
            appendValue(sb, value);
            return sb.toString();
        }

        static Object parse(String text) {
            Reader reader = new Reader(text);
            Object value = reader.readValue();
            reader.skipWhitespace();
            if (!reader.finished()) {
                throw new IllegalArgumentException("JSON 存在多余内容，位置 " + reader.position());
            }
            return value;
        }

        private static void appendValue(StringBuilder sb, Object value) {
            if (value == null) {
                sb.append("null");
            } else if (value instanceof String s) {
                appendString(sb, s);
            } else if (value instanceof Boolean b) {
                sb.append(b.booleanValue() ? "true" : "false");
            } else if (value instanceof Number n) {
                sb.append(n.toString());
            } else if (value instanceof Map<?, ?> map) {
                sb.append('{');
                boolean first = true;
                for (Map.Entry<?, ?> entry : map.entrySet()) {
                    if (!first) {
                        sb.append(',');
                    }
                    first = false;
                    appendString(sb, String.valueOf(entry.getKey()));
                    sb.append(':');
                    appendValue(sb, entry.getValue());
                }
                sb.append('}');
            } else if (value instanceof Iterable<?> items) {
                sb.append('[');
                boolean first = true;
                for (Object item : items) {
                    if (!first) {
                        sb.append(',');
                    }
                    first = false;
                    appendValue(sb, item);
                }
                sb.append(']');
            } else {
                appendString(sb, String.valueOf(value));
            }
        }

        private static void appendString(StringBuilder sb, String text) {
            sb.append('"');
            for (int i = 0; i < text.length(); i++) {
                char c = text.charAt(i);
                switch (c) {
                    case '"' -> sb.append("\\\"");
                    case '\\' -> sb.append("\\\\");
                    case '\n' -> sb.append("\\n");
                    case '\r' -> sb.append("\\r");
                    case '\t' -> sb.append("\\t");
                    case '\b' -> sb.append("\\b");
                    case '\f' -> sb.append("\\f");
                    default -> {
                        if (c < 0x20) {
                            sb.append(String.format("\\u%04x", (int) c));
                        } else {
                            sb.append(c);
                        }
                    }
                }
            }
            sb.append('"');
        }

        private static final class Reader {

            private final String text;
            private int pos;

            Reader(String text) {
                if (text == null) {
                    throw new IllegalArgumentException("JSON 内容不能为空");
                }
                this.text = text;
            }

            boolean finished() {
                return pos >= text.length();
            }

            int position() {
                return pos;
            }

            void skipWhitespace() {
                while (pos < text.length() && Character.isWhitespace(text.charAt(pos))) {
                    pos++;
                }
            }

            Object readValue() {
                skipWhitespace();
                if (finished()) {
                    throw error("JSON 内容意外结束");
                }
                char c = text.charAt(pos);
                return switch (c) {
                    case '{' -> readObject();
                    case '[' -> readArray();
                    case '"' -> readString();
                    case 't', 'f', 'n' -> readLiteral();
                    default -> readNumber();
                };
            }

            private Map<String, Object> readObject() {
                Map<String, Object> map = new LinkedHashMap<>();
                pos++;
                skipWhitespace();
                if (!finished() && text.charAt(pos) == '}') {
                    pos++;
                    return map;
                }
                while (true) {
                    skipWhitespace();
                    if (finished() || text.charAt(pos) != '"') {
                        throw error("对象的键必须是字符串");
                    }
                    String key = readString();
                    skipWhitespace();
                    expect(':');
                    map.put(key, readValue());
                    skipWhitespace();
                    if (finished()) {
                        throw error("对象缺少结束符 }");
                    }
                    char c = text.charAt(pos++);
                    if (c == ',') {
                        continue;
                    }
                    if (c == '}') {
                        return map;
                    }
                    throw error("对象结构非法，遇到字符 " + c);
                }
            }

            private List<Object> readArray() {
                List<Object> list = new ArrayList<>();
                pos++;
                skipWhitespace();
                if (!finished() && text.charAt(pos) == ']') {
                    pos++;
                    return list;
                }
                while (true) {
                    list.add(readValue());
                    skipWhitespace();
                    if (finished()) {
                        throw error("数组缺少结束符 ]");
                    }
                    char c = text.charAt(pos++);
                    if (c == ',') {
                        continue;
                    }
                    if (c == ']') {
                        return list;
                    }
                    throw error("数组结构非法，遇到字符 " + c);
                }
            }

            private String readString() {
                expect('"');
                StringBuilder sb = new StringBuilder();
                while (!finished()) {
                    char c = text.charAt(pos++);
                    if (c == '"') {
                        return sb.toString();
                    }
                    if (c != '\\') {
                        sb.append(c);
                        continue;
                    }
                    if (finished()) {
                        break;
                    }
                    char escape = text.charAt(pos++);
                    switch (escape) {
                        case 'n' -> sb.append('\n');
                        case 'r' -> sb.append('\r');
                        case 't' -> sb.append('\t');
                        case 'b' -> sb.append('\b');
                        case 'f' -> sb.append('\f');
                        case '"' -> sb.append('"');
                        case '\\' -> sb.append('\\');
                        case '/' -> sb.append('/');
                        case 'u' -> {
                            if (pos + 4 > text.length()) {
                                throw error("\\u 转义不完整");
                            }
                            sb.append((char) Integer.parseInt(text.substring(pos, pos + 4), 16));
                            pos += 4;
                        }
                        default -> throw error("未知转义 \\" + escape);
                    }
                }
                throw error("字符串缺少结束引号");
            }

            private Object readLiteral() {
                if (text.startsWith("true", pos)) {
                    pos += 4;
                    return Boolean.TRUE;
                }
                if (text.startsWith("false", pos)) {
                    pos += 5;
                    return Boolean.FALSE;
                }
                if (text.startsWith("null", pos)) {
                    pos += 4;
                    return null;
                }
                throw error("无法解析的值");
            }

            private Object readNumber() {
                int start = pos;
                while (pos < text.length() && "+-.eE0123456789".indexOf(text.charAt(pos)) >= 0) {
                    pos++;
                }
                String raw = text.substring(start, pos);
                if (raw.isEmpty()) {
                    throw error("无法解析的值，位置 " + start);
                }
                try {
                    if (raw.contains(".") || raw.contains("e") || raw.contains("E")) {
                        return Double.parseDouble(raw);
                    }
                    return Long.parseLong(raw);
                } catch (NumberFormatException e) {
                    throw error("数字格式非法: " + raw);
                }
            }

            private void expect(char expected) {
                if (finished()) {
                    throw error("缺少字符 " + expected);
                }
                char actual = text.charAt(pos);
                if (actual != expected) {
                    throw error("期望 " + expected + "，实际 " + actual + "，位置 " + pos);
                }
                pos++;
            }

            private IllegalArgumentException error(String detail) {
                return new IllegalArgumentException("JSON 解析失败: " + detail);
            }
        }
    }
}
