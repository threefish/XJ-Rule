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

package cn.xjbpm.rule.plugin.amap;

import cn.xjbpm.rule.plugin.api.PluginTool;

import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 高德 POI 搜索：关键字搜索（城市内）与周边搜索（指定坐标+半径）。
 */
public class SearchPoiTool implements PluginTool {

    private static final String BASE = "https://restapi.amap.com/v3";
    private static final String USER_AGENT = "XJ-Rule-AmapPlugin/1.0";
    private static final int MAX_PAGE_SIZE = 25;

    /** worker 常驻后复用同一个 client，连接池与 TLS 会话才能跨调用生效 */
    private static final HttpClient HTTP = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(8))
            .followRedirects(HttpClient.Redirect.NORMAL)
            .build();

    private String apiKey;
    private String defaultCity;

    @Override
    public void configure(Map<String, Object> config) {
        Map<String, Object> values = config == null ? Map.of() : config;
        this.apiKey = text(values.get("apiKey"));
        this.defaultCity = text(values.get("defaultCity"));
    }

    @Override
    public Object execute(Map<String, Object> args) throws Exception {
        if (apiKey == null) {
            throw new IllegalStateException("未配置高德 Web 服务 Key：请在插件管理 > 配置中填写 apiKey");
        }
        String keywords = text(args.get("keywords"));
        if (keywords == null) {
            throw new IllegalArgumentException("keywords 不能为空，例如「咖啡馆」「充电桩」");
        }
        String city = firstNonNull(text(args.get("city")), defaultCity);
        String location = text(args.get("location"));
        int page = clamp(intValue(args.get("page"), 1), 1, 100);
        int pageSize = clamp(intValue(args.get("page_size"), 10), 1, MAX_PAGE_SIZE);
        String types = text(args.get("types"));

        StringBuilder url = new StringBuilder(BASE);
        String mode;
        if (location != null) {
            mode = "around";
            int radius = clamp(intValue(args.get("radius"), 3000), 1, 50000);
            url.append("/place/around?output=json")
                    .append("&location=").append(normalizeLocation(location))
                    .append("&keywords=").append(encode(keywords))
                    .append("&radius=").append(radius)
                    .append("&sortrule=distance");
            appendIfPresent(url, "city", city);
        } else {
            mode = "text";
            url.append("/place/text?output=json")
                    .append("&keywords=").append(encode(keywords))
                    .append("&citylimit=true");
            appendIfPresent(url, "city", city);
        }
        appendIfPresent(url, "types", types);
        url.append("&offset=").append(pageSize).append("&page=").append(page);

        Map<String, Object> root = request(url.toString());
        List<Map<String, Object>> results = new ArrayList<>();
        for (Object raw : asList(root.get("pois"))) {
            Map<String, Object> poi = asMap(raw);
            Map<String, Object> item = new LinkedHashMap<>();
            put(item, "id", text(poi.get("id")));
            put(item, "name", text(poi.get("name")));
            put(item, "type", text(poi.get("type")));
            put(item, "address", text(poi.get("address")));
            put(item, "location", locationMap(text(poi.get("location"))));
            Object distance = num(poi.get("distance"));
            if (distance != null) {
                item.put("distanceMeters", distance);
            }
            put(item, "tel", text(poi.get("tel")));
            put(item, "province", text(poi.get("pname")));
            put(item, "city", text(poi.get("cityname")));
            put(item, "district", text(poi.get("adname")));
            put(item, "businessArea", text(poi.get("business_area")));
            put(item, "tags", text(poi.get("tag")));
            results.add(item);
        }

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("success", true);
        result.put("mode", mode);
        result.put("keywords", keywords);
        put(result, "city", city);
        result.put("page", page);
        result.put("pageSize", pageSize);
        result.put("count", results.size());
        Number total = num(root.get("count"));
        if (total != null) {
            result.put("total", total);
            result.put("hasMore", total.longValue() > (long) page * pageSize);
        }
        result.put("results", results);
        result.put("coordinateSystem", "GCJ-02");
        result.put("source", "高德地图 Web 服务");
        return result;
    }

    // ------------------------------------------------------------------ HTTP

    private Map<String, Object> request(String pathWithQuery) throws IOException, InterruptedException {
        String url = pathWithQuery + "&key=" + encode(apiKey);
        HttpRequest request = HttpRequest.newBuilder(URI.create(url))
                .timeout(Duration.ofSeconds(12))
                .header("User-Agent", USER_AGENT)
                .header("Accept", "application/json")
                .GET()
                .build();
        HttpResponse<String> response = HTTP.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        if (response.statusCode() != 200) {
            throw new IOException("高德接口返回 HTTP " + response.statusCode());
        }
        Map<String, Object> root = asMap(Json.parse(response.body()));
        if (!"1".equals(String.valueOf(root.get("status")))) {
            String info = firstNonNull(text(root.get("info")), "未知错误");
            String infocode = firstNonNull(text(root.get("infocode")), "-");
            throw new IOException("高德接口返回错误：" + info + "（infocode " + infocode + "）" + hint(infocode));
        }
        return root;
    }

    private static String hint(String infocode) {
        return switch (infocode) {
            case "10001" -> "。apiKey 无效，请检查插件配置中的高德 Key";
            case "10003", "10044" -> "。今日调用量已达上限，请明天再试或提升配额";
            case "10009" -> "。Key 与绑定的服务平台不匹配，请在高德控制台创建「Web服务」类型的 Key";
            case "10021", "10019" -> "。并发或 QPS 超限，请稍后重试";
            case "10010" -> "。IP 访问受限，请检查 Key 的 IP 白名单";
            default -> "";
        };
    }

    // ---------------------------------------------------------------- 小工具

    private static String normalizeLocation(String location) {
        String[] parts = location.replace("，", ",").split(",");
        if (parts.length != 2) {
            throw new IllegalArgumentException("location 格式应为 \"经度,纬度\"，例如 116.481488,39.990464");
        }
        double longitude = parseDouble(parts[0].trim(), "经度");
        double latitude = parseDouble(parts[1].trim(), "纬度");
        if (longitude < -180 || longitude > 180 || latitude < -90 || latitude > 90) {
            throw new IllegalArgumentException("location 超出范围：经度 -180~180，纬度 -90~90");
        }
        return String.format(Locale.ROOT, "%.6f,%.6f", longitude, latitude);
    }

    private static double parseDouble(String value, String label) {
        try {
            return Double.parseDouble(value);
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException(label + "不是有效数字：" + value);
        }
    }

    private static Map<String, Object> locationMap(String location) {
        if (location == null) {
            return null;
        }
        String[] parts = location.split(",");
        if (parts.length != 2) {
            return null;
        }
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("longitude", parseDouble(parts[0].trim(), "经度"));
        result.put("latitude", parseDouble(parts[1].trim(), "纬度"));
        return result;
    }

    private static Number num(Object value) {
        if (value instanceof Number number) {
            return number;
        }
        if (value == null) {
            return null;
        }
        String text = String.valueOf(value).trim();
        if (text.isEmpty()) {
            return null;
        }
        try {
            return text.contains(".") ? Double.parseDouble(text) : Long.parseLong(text);
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static void appendIfPresent(StringBuilder url, String name, String value) {
        if (value != null && !value.isBlank()) {
            url.append('&').append(name).append('=').append(encode(value));
        }
    }

    private static String encode(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8);
    }

    private static void put(Map<String, Object> target, String key, Object value) {
        if (value == null) {
            return;
        }
        target.put(key, value);
    }

    private static String firstNonNull(String... values) {
        for (String value : values) {
            if (value != null && !value.isBlank()) {
                return value;
            }
        }
        return null;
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

    /** 高德在没有值时返回空数组 [] 而不是 null，这里统一归一化为 null */
    private static String text(Object value) {
        if (value == null) {
            return null;
        }
        if (value instanceof List<?> list) {
            if (list.isEmpty()) {
                return null;
            }
            List<String> values = new ArrayList<>();
            for (Object item : list) {
                String text = item == null ? null : String.valueOf(item).trim();
                if (text != null && !text.isEmpty()) {
                    values.add(text);
                }
            }
            return values.isEmpty() ? null : String.join(",", values);
        }
        String result = String.valueOf(value).trim();
        return result.isEmpty() ? null : result;
    }

    private static Map<String, Object> asMap(Object value) {
        if (value instanceof Map<?, ?> map) {
            Map<String, Object> result = new LinkedHashMap<>();
            map.forEach((key, item) -> result.put(String.valueOf(key), item));
            return result;
        }
        return new LinkedHashMap<>();
    }

    private static List<Object> asList(Object value) {
        if (value instanceof List<?> list) {
            return new ArrayList<>(list);
        }
        return new ArrayList<>();
    }

    /** 极简 JSON 解析器：插件只编译当前源码文件，不能依赖宿主或第三方库。 */
    private static final class Json {

        private final String source;
        private int index;

        private Json(String source) {
            this.source = source;
        }

        static Object parse(String text) {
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
