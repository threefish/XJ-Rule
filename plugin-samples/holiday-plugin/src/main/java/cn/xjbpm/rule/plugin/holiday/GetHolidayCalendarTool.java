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
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 节假日日历插件：按年返回放假安排与调休补班日。
 * <p>
 * 数据来自 holiday-cn（国务院办公厅公告整理），默认走 jsDelivr，失败时回退 GitHub Raw。
 */
public class GetHolidayCalendarTool implements PluginTool {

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
        LocalDate today = LocalDate.now(ZONE);
        int year = intValue(args.get("year"), today.getYear());
        if (year < 2007 || year > 2100) {
            throw new IllegalArgumentException("year 必须在 2007-2100 之间");
        }

        YearData data = loadYear(year);
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("success", true);
        result.put("year", year);
        result.put("timezone", ZONE.getId());
        result.put("source", SOURCE);

        if (data.days.isEmpty()) {
            result.put("published", false);
            result.put("holidays", List.of());
            result.put("message", year + " 年放假安排"
                    + (year > today.getYear() ? "尚未发布" : "未在数据源收录")
                    + "，国务院通常在上一年 11 月前后公布，届时再查询");
            return result;
        }

        List<Map<String, Object>> holidays = group(data);
        int restDays = 0;
        int makeupDays = 0;
        for (Map<String, Object> holiday : holidays) {
            restDays += (Integer) holiday.get("restDays");
            makeupDays += ((List<?>) holiday.get("makeupWorkdays")).size();
        }

        result.put("published", true);
        result.put("today", today.toString());
        result.put("totalRestDays", restDays);
        result.put("totalMakeupWorkdays", makeupDays);
        result.put("holidays", holidays);
        Map<String, Object> next = nextHoliday(holidays, today);
        if (next == null && year == today.getYear()) {
            // 当年的假期都已过去时，顺带给出下一年第一个假期；下一年未发布则忽略
            next = nextHolidayOf(year + 1, today);
        }
        if (next != null) {
            result.put("nextHoliday", next);
        }
        if (!data.papers.isEmpty()) {
            result.put("papers", data.papers);
        }
        result.put("generatedAt", Instant.now().toString());
        return result;
    }

    private List<Map<String, Object>> group(YearData data) {
        List<LocalDate> dates = new ArrayList<>(data.days.keySet());
        Collections.sort(dates);

        Map<String, List<LocalDate>> offDays = new LinkedHashMap<>();
        Map<String, List<LocalDate>> makeupDays = new LinkedHashMap<>();
        for (LocalDate date : dates) {
            DayInfo info = data.days.get(date);
            String name = info.name == null ? "未命名" : info.name;
            if (info.offDay) {
                offDays.computeIfAbsent(name, key -> new ArrayList<>()).add(date);
            } else {
                makeupDays.computeIfAbsent(name, key -> new ArrayList<>()).add(date);
            }
        }

        LinkedHashSet<String> names = new LinkedHashSet<>(offDays.keySet());
        names.addAll(makeupDays.keySet());

        List<Map<String, Object>> holidays = new ArrayList<>();
        for (String name : names) {
            List<LocalDate> off = offDays.getOrDefault(name, List.of());
            List<LocalDate> makeup = makeupDays.getOrDefault(name, List.of());
            List<LocalDate> all = new ArrayList<>(off);
            all.addAll(makeup);
            Collections.sort(all);
            if (all.isEmpty()) {
                continue;
            }
            Map<String, Object> holiday = new LinkedHashMap<>();
            holiday.put("name", name);
            holiday.put("startDate", all.get(0).toString());
            holiday.put("endDate", all.get(all.size() - 1).toString());
            holiday.put("restDays", off.size());
            holiday.put("offDays", off.stream().map(LocalDate::toString).toList());
            holiday.put("makeupWorkdays", makeup.stream().map(LocalDate::toString).toList());
            holidays.add(holiday);
        }
        holidays.sort((left, right) -> String.valueOf(left.get("startDate"))
                .compareTo(String.valueOf(right.get("startDate"))));
        return holidays;
    }

    private Map<String, Object> nextHoliday(List<Map<String, Object>> holidays, LocalDate today) {
        for (Map<String, Object> holiday : holidays) {
            LocalDate start = LocalDate.parse(String.valueOf(holiday.get("startDate")));
            LocalDate end = LocalDate.parse(String.valueOf(holiday.get("endDate")));
            if (end.isBefore(today)) {
                continue;
            }
            Map<String, Object> next = new LinkedHashMap<>();
            next.put("name", holiday.get("name"));
            next.put("startDate", holiday.get("startDate"));
            next.put("endDate", holiday.get("endDate"));
            next.put("ongoing", !today.isBefore(start) && !today.isAfter(end));
            next.put("daysUntil", Math.max(0, ChronoUnit.DAYS.between(today, start)));
            return next;
        }
        return null;
    }

    private Map<String, Object> nextHolidayOf(int year, LocalDate today) {
        try {
            YearData data = loadYear(year);
            if (data.days.isEmpty()) {
                return null;
            }
            Map<String, Object> next = nextHoliday(group(data), today);
            if (next != null) {
                next.put("year", year);
            }
            return next;
        } catch (Exception e) {
            // 只是附加信息，取不到不影响主结果
            return null;
        }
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
        List<String> papers = new ArrayList<>();
        for (Object paper : asList(root.get("papers"))) {
            String value = text(paper);
            if (value != null) {
                papers.add(value);
            }
        }
        return new YearData(days, papers, System.currentTimeMillis());
    }

    private record DayInfo(String name, boolean offDay) {
    }

    private static final class YearData {
        private final Map<LocalDate, DayInfo> days;
        private final List<String> papers;
        private final long loadedAt;

        private YearData(Map<LocalDate, DayInfo> days, List<String> papers, long loadedAt) {
            this.days = days;
            this.papers = papers;
            this.loadedAt = loadedAt;
        }

        private boolean expired() {
            return System.currentTimeMillis() - loadedAt > TTL_MILLIS;
        }
    }

    // ---------------------------------------------------------------- 小工具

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
