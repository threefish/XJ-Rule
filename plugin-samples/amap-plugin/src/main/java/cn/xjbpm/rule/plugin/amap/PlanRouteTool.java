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
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * 高德路径规划：驾车 / 步行 / 骑行 / 公交，返回距离、耗时、收费与主要路段。
 */
public class PlanRouteTool implements PluginTool {

    private static final String BASE = "https://restapi.amap.com/v3";
    private static final String USER_AGENT = "XJ-Rule-AmapPlugin/1.0";
    private static final Set<String> MODES = Set.of("driving", "walking", "bicycling", "transit");

    /** worker 常驻后复用同一个 client，连接池与 TLS 会话才能跨调用生效 */
    private static final HttpClient HTTP = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(8))
            .followRedirects(HttpClient.Redirect.NORMAL)
            .build();

    private String apiKey;

    @Override
    public void configure(Map<String, Object> config) {
        Map<String, Object> values = config == null ? Map.of() : config;
        this.apiKey = text(values.get("apiKey"));
    }

    @Override
    public Object execute(Map<String, Object> args) throws Exception {
        if (apiKey == null) {
            throw new IllegalStateException("未配置高德 Web 服务 Key：请在插件管理 > 配置中填写 apiKey");
        }
        String mode = firstNonNull(text(args.get("mode")), "driving").toLowerCase(Locale.ROOT);
        if (!MODES.contains(mode)) {
            throw new IllegalArgumentException("mode 只支持 driving / walking / bicycling / transit");
        }
        String origin = normalizeLocation(required(args, "origin"));
        String destination = normalizeLocation(required(args, "destination"));
        boolean includeSteps = booleanValue(args.get("include_steps"));
        Integer strategy = nullableInt(args.get("strategy"));
        String city = text(args.get("city"));

        if ("transit".equals(mode) && city == null) {
            throw new IllegalArgumentException("transit 模式需要 city 参数（城市中文名或 citycode），"
                    + "例如 city=北京");
        }

        StringBuilder url = new StringBuilder(BASE).append(switch (mode) {
            case "driving" -> "/direction/driving";
            case "walking" -> "/direction/walking";
            case "bicycling" -> "/direction/bicycling";
            default -> "/direction/transit/integrated";
        }).append("?output=json")
                .append("&origin=").append(origin)
                .append("&destination=").append(destination);
        if ("transit".equals(mode)) {
            url.append("&city=").append(encode(city));
            url.append("&nightflag=0");
        } else {
            url.append("&extensions=base");
        }
        if (strategy != null) {
            url.append("&strategy=").append(strategy);
        }

        Map<String, Object> root = request(url.toString());
        Map<String, Object> route = asMap(root.get("route"));
        List<Map<String, Object>> options = "transit".equals(mode)
                ? transitOptions(route)
                : pathOptions(route, mode, includeSteps);
        if (options.isEmpty()) {
            throw new IllegalArgumentException("未找到 " + mode + " 路线，请检查起终点坐标或城市是否正确");
        }

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("success", true);
        result.put("mode", mode);
        result.put("origin", origin);
        result.put("destination", destination);
        put(result, "city", city);
        result.put("best", options.get(0));
        result.put("options", options);
        result.put("coordinateSystem", "GCJ-02");
        result.put("source", "高德地图 Web 服务");
        return result;
    }

    private List<Map<String, Object>> pathOptions(Map<String, Object> route, String mode, boolean includeSteps) {
        List<Map<String, Object>> options = new ArrayList<>();
        List<Object> paths = asList(route.get("paths"));
        for (int i = 0; i < paths.size() && options.size() < 3; i++) {
            Map<String, Object> path = asMap(paths.get(i));
            Map<String, Object> option = new LinkedHashMap<>();
            long distance = numLong(path.get("distance"));
            long duration = numLong(path.get("duration"));
            option.put("distanceMeters", distance);
            option.put("durationSeconds", duration);
            option.put("durationText", formatDuration(duration));
            put(option, "strategy", text(path.get("strategy")));
            if ("driving".equals(mode)) {
                put(option, "tolls", num(path.get("tolls")));
                put(option, "taxiCost", num(route.get("taxi_cost")));
                put(option, "trafficLights", num(path.get("traffic_lights")));
            }
            List<Object> steps = asList(path.get("steps"));
            Set<String> roads = new LinkedHashSet<>();
            List<Map<String, Object>> stepDetails = new ArrayList<>();
            for (Object raw : steps) {
                Map<String, Object> step = asMap(raw);
                String road = text(step.get("road"));
                if (road != null && roads.size() < 12) {
                    roads.add(road);
                }
                if (includeSteps && stepDetails.size() < 20) {
                    Map<String, Object> detail = new LinkedHashMap<>();
                    put(detail, "instruction", truncate(text(step.get("instruction")), 100));
                    put(detail, "road", road);
                    put(detail, "distanceMeters", num(step.get("distance")));
                    put(detail, "durationSeconds", num(step.get("duration")));
                    stepDetails.add(detail);
                }
            }
            if (!roads.isEmpty()) {
                option.put("roads", new ArrayList<>(roads));
            }
            if (includeSteps) {
                option.put("steps", stepDetails);
            }
            option.put("stepCount", steps.size());
            options.add(option);
        }
        return options;
    }

    private List<Map<String, Object>> transitOptions(Map<String, Object> route) {
        List<Map<String, Object>> options = new ArrayList<>();
        List<Object> transits = asList(route.get("transits"));
        for (int i = 0; i < transits.size() && options.size() < 3; i++) {
            Map<String, Object> transit = asMap(transits.get(i));
            long duration = numLong(transit.get("duration"));
            Map<String, Object> option = new LinkedHashMap<>();
            option.put("durationSeconds", duration);
            option.put("durationText", formatDuration(duration));
            put(option, "cost", num(transit.get("cost")));
            long walking = numLong(transit.get("walking_distance"));
            option.put("walkingDistanceMeters", walking);
            put(option, "nightFlag", num(transit.get("nightflag")));
            option.put("segments", transitSegments(transit));
            options.add(option);
        }
        return options;
    }

    private List<String> transitSegments(Map<String, Object> transit) {
        List<String> segments = new ArrayList<>();
        for (Object raw : asList(transit.get("segments"))) {
            Map<String, Object> segment = asMap(raw);
            Map<String, Object> walking = asMap(segment.get("walking"));
            if (!walking.isEmpty()) {
                segments.add("步行 " + numLong(walking.get("distance")) + " 米");
                continue;
            }
            Map<String, Object> bus = asMap(segment.get("bus"));
            List<Object> buslines = asList(bus.get("buslines"));
            if (!buslines.isEmpty()) {
                Map<String, Object> line = asMap(buslines.get(0));
                String name = firstNonNull(text(line.get("name")), "公交");
                Map<String, Object> departure = asMap(line.get("departure_stop"));
                Map<String, Object> arrival = asMap(line.get("arrival_stop"));
                segments.add(name
                        + (departure.isEmpty() ? "" : " " + text(departure.get("name")))
                        + (arrival.isEmpty() ? "" : " → " + text(arrival.get("name"))));
                continue;
            }
            Map<String, Object> railway = asMap(segment.get("railway"));
            if (!railway.isEmpty()) {
                String name = firstNonNull(text(railway.get("name")), "铁路");
                String trip = text(railway.get("trip"));
                segments.add(trip == null ? "铁路 " + name : "铁路 " + name + " " + trip);
                continue;
            }
            Map<String, Object> taxi = asMap(segment.get("taxi"));
            if (!taxi.isEmpty()) {
                segments.add("打车 " + numLong(taxi.get("distance")) + " 米");
            }
        }
        return segments;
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

    private static String required(Map<String, Object> args, String name) {
        String value = text(args.get(name));
        if (value == null) {
            throw new IllegalArgumentException(name + " 不能为空，格式为 \"经度,纬度\"");
        }
        return value;
    }

    private static String normalizeLocation(String location) {
        String[] parts = location.replace("，", ",").split(",");
        if (parts.length != 2) {
            throw new IllegalArgumentException("坐标格式应为 \"经度,纬度\"，例如 116.481488,39.990464");
        }
        double longitude = parseDouble(parts[0].trim(), "经度");
        double latitude = parseDouble(parts[1].trim(), "纬度");
        if (longitude < -180 || longitude > 180 || latitude < -90 || latitude > 90) {
            throw new IllegalArgumentException("坐标超出范围：经度 -180~180，纬度 -90~90");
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

    private static String formatDuration(long seconds) {
        if (seconds <= 0) {
            return "0分钟";
        }
        long hours = seconds / 3600;
        long minutes = (seconds % 3600) / 60;
        if (hours > 0) {
            return minutes > 0 ? hours + "小时" + minutes + "分钟" : hours + "小时";
        }
        if (minutes > 0) {
            return minutes + "分钟";
        }
        return seconds + "秒";
    }

    private static String truncate(String value, int maxChars) {
        if (value == null || value.length() <= maxChars) {
            return value;
        }
        return value.substring(0, maxChars).trim() + "…";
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

    private static long numLong(Object value) {
        Number number = num(value);
        return number == null ? 0L : number.longValue();
    }

    private static Integer nullableInt(Object value) {
        Number number = num(value);
        return number == null ? null : number.intValue();
    }

    private static boolean booleanValue(Object value) {
        if (value instanceof Boolean bool) {
            return bool;
        }
        return value != null && Boolean.parseBoolean(String.valueOf(value));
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
