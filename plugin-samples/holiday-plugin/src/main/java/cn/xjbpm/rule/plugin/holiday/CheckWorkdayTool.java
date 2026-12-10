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

package cn.xjbpm.rule.plugin.holiday;

import cn.xjbpm.rule.plugin.api.PluginTool;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.DayOfWeek;
import java.time.Duration;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 工作日判断插件：基于 holiday-cn 的国务院放假安排数据判断某天是否上班。
 * <p>
 * 中国调休无法用普通周末规则推导，因此数据源不可用或该年份未发布时直接报错，不做猜测。
 */
public class CheckWorkdayTool implements PluginTool {

    private static final String DEFAULT_BASE = "https://cdn.jsdelivr.net/gh/NateScarlet/holiday-cn@master";
    private static final String FALLBACK_BASE = "https://raw.githubusercontent.com/NateScarlet/holiday-cn/master";
    private static final String SOURCE = "NateScarlet/holiday-cn（国务院办公厅放假安排）";
    private static final String USER_AGENT = "XJ-Rule-HolidayPlugin/1.0";
    private static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");
    private static final long TTL_MILLIS = Duration.ofHours(12).toMillis();

    /** worker 常驻后复用同一个 client，连接池与 TLS 会话才能跨调用生效 */
    private static final HttpClient HTTP = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(8))
            .followRedirects(HttpClient.Redirect.NORMAL)
            .build();

    private static final Map<String, YearData> CACHE = new ConcurrentHashMap<>();
    private static final Object LOAD_LOCK = new Object();

    private static volatile String dataBaseUrl = DEFAULT_BASE;

    @Override
    public void configure(Map<String, Object> config) {
        Map<String, Object> values = config == null ? Map.of() : config;
        String configured = text(values.get("dataBaseUrl"));
        dataBaseUrl = configured != null ? configured : DEFAULT_BASE;
    }

    @Override
    public Object execute(Map<String, Object> args) throws Exception {
        LocalDate start = parseDate(args.get("date"));
        int days = clamp(intValue(args.get("days"), 1), 1, 31);
        LocalDate end = start.plusDays(days - 1L);

        Set<Integer> years = new LinkedHashSet<>();
        for (LocalDate cursor = start; !cursor.isAfter(end); cursor = cursor.plusDays(1)) {
            years.add(cursor.getYear());
        }
        Map<Integer, YearData> byYear = new LinkedHashMap<>();
        for (int year : years) {
            YearData data = loadYear(year);
            if (data.days.isEmpty()) {
                throw new IllegalStateException(year + " 年放假安排"
                        + (year > LocalDate.now(ZONE).getYear() ? "尚未发布" : "未在数据源收录")
                        + "。没有官方调休数据时无法判断某天是否上班，请改用已发布年份的日期，或稍后重试（数据源：" + SOURCE + "）");
            }
            byYear.put(year, data);
        }

        List<Map<String, Object>> dayResults = new ArrayList<>();
        int workdays = 0;
        int restDays = 0;
        for (LocalDate cursor = start; !cursor.isAfter(end); cursor = cursor.plusDays(1)) {
            Map<String, Object> day = describe(cursor, byYear.get(cursor.getYear()));
            dayResults.add(day);
            if (Boolean.TRUE.equals(day.get("workday"))) {
                workdays++;
            } else {
                restDays++;
            }
        }

        Map<String, Object> summary = new LinkedHashMap<>();
        summary.put("workdays", workdays);
        summary.put("restDays", restDays);

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("success", true);
        result.put("start", start.toString());
        result.put("end", end.toString());
        result.put("today", LocalDate.now(ZONE).toString());
        result.put("timezone", ZONE.getId());
        result.put("days", dayResults);
        result.put("summary", summary);
        result.put("source", SOURCE);
        return result;
    }

    private Map<String, Object> describe(LocalDate date, YearData data) {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("date", date.toString());
        result.put("dayOfWeek", dayName(date.getDayOfWeek()));

        DayInfo info = data.days.get(date);
        if (info != null) {
            boolean workday = !info.offDay;
            result.put("workday", workday);
            result.put("type", workday ? "调休上班" : "法定节假日");
            result.put("name", info.name);
        } else {
            boolean weekend = date.getDayOfWeek() == DayOfWeek.SATURDAY
                    || date.getDayOfWeek() == DayOfWeek.SUNDAY;
            result.put("workday", !weekend);
            result.put("type", weekend ? "周末" : "工作日");
        }
        return result;
    }

    // ------------------------------------------------------------ 数据加载

    private YearData loadYear(int year) throws Exception {
        String base = dataBaseUrl;
        String cacheKey = base + "#" + year;
        YearData cached = CACHE.get(cacheKey);
        if (cached != null && !cached.expired()) {
            return cached;
        }
        synchronized (LOAD_LOCK) {
            cached = CACHE.get(cacheKey);
            if (cached != null && !cached.expired()) {
                return cached;
            }
            YearData fresh = fetchYear(base, year);
            CACHE.put(cacheKey, fresh);
            return fresh;
        }
    }

    private YearData fetchYear(String base, int year) throws Exception {
        Exception primary;
        try {
            return parseYear(fetchJson(base + "/" + year + ".json"));
        } catch (Exception e) {
            primary = e;
        }
        if (DEFAULT_BASE.equals(base)) {
            try {
                return parseYear(fetchJson(FALLBACK_BASE + "/" + year + ".json"));
            } catch (Exception fallback) {
                primary.addSuppressed(fallback);
            }
        }
        throw new IOException("节假日数据源不可用（" + base + "）：" + primary.getMessage(), primary);
    }

    private String fetchJson(String url) throws IOException, InterruptedException {
        HttpRequest request = HttpRequest.newBuilder(URI.create(url))
                .timeout(Duration.ofSeconds(12))
                .header("User-Agent", USER_AGENT)
                .header("Accept", "application/json")
                .GET()
                .build();
        HttpResponse<String> response = HTTP.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        if (response.statusCode() == 404) {
            throw new IOException("数据文件不存在（HTTP 404）：" + url);
        }
        if (response.statusCode() != 200) {
            throw new IOException("HTTP " + response.statusCode() + "：" + url);
        }
        return response.body();
    }

    private YearData parseYear(String body) {
        Map<String, Object> root = asMap(Json.parse(body));
        Map<LocalDate, DayInfo> days = new LinkedHashMap<>();
        for (Object raw : asList(root.get("days"))) {
            Map<String, Object> entry = asMap(raw);
            String dateText = text(entry.get("date"));
            if (dateText == null) {
                continue;
            }
            LocalDate date;
            try {
                date = LocalDate.parse(dateText);
            } catch (Exception e) {
                continue;
            }
            days.put(date, new DayInfo(text(entry.get("name")), booleanValue(entry.get("isOffDay"))));
        }
        return new YearData(days, System.currentTimeMillis());
    }

    private record DayInfo(String name, boolean offDay) {
    }

    private static final class YearData {
        private final Map<LocalDate, DayInfo> days;
        private final long loadedAt;

        private YearData(Map<LocalDate, DayInfo> days, long loadedAt) {
            this.days = days;
            this.loadedAt = loadedAt;
        }

        private boolean expired() {
            return System.currentTimeMillis() - loadedAt > TTL_MILLIS;
        }
    }

    // ---------------------------------------------------------------- 小工具

    private static LocalDate parseDate(Object value) {
        String raw = text(value);
        if (raw == null) {
            return LocalDate.now(ZONE);
        }
        try {
            return LocalDate.parse(raw.replace('/', '-').replace('.', '-'));
        } catch (Exception e) {
            throw new IllegalArgumentException("date 格式无效：" + raw + "，请使用 yyyy-MM-dd，例如 2026-10-01");
        }
    }

    private static String dayName(DayOfWeek dayOfWeek) {
        return switch (dayOfWeek) {
            case MONDAY -> "周一";
            case TUESDAY -> "周二";
            case WEDNESDAY -> "周三";
            case THURSDAY -> "周四";
            case FRIDAY -> "周五";
            case SATURDAY -> "周六";
            case SUNDAY -> "周日";
        };
    }

    private static int clamp(int value, int min, int max) {
        return Math.max(min, Math.min(max, value));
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

    private static String text(Object value) {
        if (value == null) {
            return null;
        }
        String result = String.valueOf(value).trim();
        return result.isEmpty() ? null : result;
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

    private static boolean booleanValue(Object value) {
        if (value instanceof Boolean bool) {
            return bool;
        }
        return value != null && Boolean.parseBoolean(String.valueOf(value));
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
