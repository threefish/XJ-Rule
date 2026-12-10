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
 * 高德地理编码：地址 ↔ 经纬度（正地理编码 / 逆地理编码）。
 * <p>
 * 高德坐标体系为 GCJ-02，与 GPS 的 WGS-84 存在偏移，直接混用会有数百米误差。
 */
public class GeocodeTool implements PluginTool {

    private static final String BASE = "https://restapi.amap.com/v3";
    private static final String USER_AGENT = "XJ-Rule-AmapPlugin/1.0";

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
        String address = text(args.get("address"));
        String location = text(args.get("location"));
        if ((address == null) == (location == null)) {
            throw new IllegalArgumentException("address 与 location 必须且只能提供一个："
                    + "address 用于地址转坐标，location（格式 \"经度,纬度\"）用于坐标转地址");
        }
        if (location != null) {
            return reverse(location, clamp(intValue(args.get("radius"), 1000), 0, 3000));
        }
        String city = firstNonNull(text(args.get("city")), defaultCity);
        return forward(address, city);
    }

    private Object forward(String address, String city) throws Exception {
        StringBuilder url = new StringBuilder(BASE).append("/geocode/geo?output=json")
                .append("&address=").append(encode(address));
        appendIfPresent(url, "city", city);
        Map<String, Object> root = request(url.toString());

        List<Map<String, Object>> results = new ArrayList<>();
        for (Object raw : asList(root.get("geocodes"))) {
            Map<String, Object> geocode = asMap(raw);
            Map<String, Object> item = new LinkedHashMap<>();
            put(item, "formattedAddress", text(geocode.get("formatted_address")));
            put(item, "level", text(geocode.get("level")));
            put(item, "province", text(geocode.get("province")));
            put(item, "city", text(geocode.get("city")));
            put(item, "district", text(geocode.get("district")));
            put(item, "township", text(geocode.get("township")));
            put(item, "adcode", text(geocode.get("adcode")));
            put(item, "citycode", text(geocode.get("citycode")));
            put(item, "location", locationMap(text(geocode.get("location"))));
            results.add(item);
        }
        if (results.isEmpty()) {
            throw new IllegalArgumentException("未找到地址：" + address + "。可尝试更完整的地址，或补充 city 参数");
        }
        return response("forward", address, results);
    }

    private Object reverse(String location, int radius) throws Exception {
        String normalized = normalizeLocation(location);
        StringBuilder url = new StringBuilder(BASE).append("/geocode/regeo?output=json")
                .append("&location=").append(normalized)
                .append("&extensions=base");
        if (radius > 0) {
            url.append("&radius=").append(radius);
        }
        Map<String, Object> root = request(url.toString());
        Map<String, Object> regeocode = asMap(root.get("regeocode"));
        String formatted = text(regeocode.get("formatted_address"));
        if (formatted == null) {
            throw new IllegalArgumentException("未找到坐标对应的地址：" + location);
        }

        Map<String, Object> component = asMap(regeocode.get("addressComponent"));
        Map<String, Object> item = new LinkedHashMap<>();
        item.put("formattedAddress", formatted);
        put(item, "province", text(component.get("province")));
        put(item, "city", text(component.get("city")));
        put(item, "district", text(component.get("district")));
        put(item, "township", text(component.get("township")));
        put(item, "adcode", text(component.get("adcode")));
        put(item, "citycode", text(component.get("citycode")));
        Map<String, Object> neighborhood = asMap(component.get("neighborhood"));
        put(item, "neighborhood", text(neighborhood.get("name")));
        Map<String, Object> streetNumber = asMap(component.get("streetNumber"));
        String street = text(streetNumber.get("street"));
        String number = text(streetNumber.get("number"));
        if (street != null) {
            item.put("street", number == null ? street : street + number);
        }
        List<Map<String, Object>> businessAreas = new ArrayList<>();
        for (Object raw : asList(component.get("businessAreas"))) {
            Map<String, Object> area = asMap(raw);
            Map<String, Object> value = new LinkedHashMap<>();
            put(value, "name", text(area.get("name")));
            put(value, "location", locationMap(text(area.get("location"))));
            if (!value.isEmpty()) {
                businessAreas.add(value);
            }
        }
        if (!businessAreas.isEmpty()) {
            item.put("businessAreas", businessAreas);
        }
        item.put("location", locationMap(normalized));

        return response("reverse", location, List.of(item));
    }

    private Map<String, Object> response(String mode, String query, List<Map<String, Object>> results) {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("success", true);
        result.put("mode", mode);
        result.put("query", query);
        result.put("count", results.size());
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
