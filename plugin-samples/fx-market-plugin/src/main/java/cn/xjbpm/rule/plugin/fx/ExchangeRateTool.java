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

package cn.xjbpm.rule.plugin.fx;

import cn.xjbpm.rule.plugin.api.PluginTool;

import java.io.IOException;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 汇率查询插件：open.er-api.com 为主，frankfurter.dev（欧洲央行）兜底，无需 API Key。
 */
public class ExchangeRateTool implements PluginTool {

    private static final String PRIMARY_URL = "https://open.er-api.com/v6/latest/";
    private static final String FALLBACK_URL = "https://api.frankfurter.dev/v1/latest";
    private static final String USER_AGENT = "XJ-Rule-FxPlugin/1.0";

    /** worker 常驻后复用同一个 client，连接池与 TLS 会话才能跨调用生效 */
    private static final HttpClient HTTP = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(8))
            .followRedirects(HttpClient.Redirect.NORMAL)
            .build();

    @Override
    public Object execute(Map<String, Object> args) throws Exception {
        String base = normalizeCurrency(text(args.get("base")), "USD");
        List<String> symbols = parseSymbols(args.get("symbols"));
        double amount = doubleValue(args.get("amount"), 1);
        if (!Double.isFinite(amount) || amount <= 0) {
            throw new IllegalArgumentException("amount 必须是大于 0 的数字");
        }

        RateData data;
        try {
            data = fetchPrimary(base);
        } catch (Exception primaryError) {
            try {
                data = fetchFallback(base, symbols);
            } catch (Exception fallbackError) {
                throw new IOException("汇率服务暂不可用。主接口：" + message(primaryError)
                        + "；备用接口：" + message(fallbackError));
            }
        }
        data.rates.putIfAbsent(base, 1.0);

        Map<String, Object> rates = new LinkedHashMap<>();
        Map<String, Object> converted = new LinkedHashMap<>();
        List<String> missing = new ArrayList<>();
        if (symbols.isEmpty()) {
            data.rates.forEach((code, rate) -> {
                rates.put(code, rate);
                converted.put(code, round(amount * rate));
            });
        } else {
            for (String symbol : symbols) {
                Double rate = data.rates.get(symbol);
                if (rate == null) {
                    missing.add(symbol);
                    continue;
                }
                rates.put(symbol, rate);
                converted.put(symbol, round(amount * rate));
            }
        }
        if (rates.isEmpty()) {
            throw new IllegalArgumentException("未找到汇率：" + base + " -> " + String.join(",", symbols));
        }

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("success", true);
        result.put("base", base);
        result.put("amount", amount);
        result.put("provider", data.provider);
        if (data.date != null) {
            result.put("date", data.date);
        }
        if (data.updatedAt != null) {
            result.put("updatedAt", data.updatedAt);
        }
        result.put("rates", rates);
        result.put("converted", converted);
        if (!missing.isEmpty()) {
            result.put("missing", missing);
        }
        return result;
    }

    private RateData fetchPrimary(String base) throws Exception {
        Map<String, Object> root = asMap(Json.parse(getJson(PRIMARY_URL + base)));
        if (!"success".equalsIgnoreCase(text(root.get("result")))) {
            throw new IOException("主接口返回失败：" + text(root.get("error-type")));
        }
        Map<String, Double> rates = numericRates(asMap(root.get("rates")));
        if (rates.isEmpty()) {
            throw new IOException("主接口未返回汇率数据");
        }
        String updatedAt = text(root.get("time_last_update_utc"));
        String date = null;
        if (root.get("time_last_update_unix") instanceof Number unix) {
            date = Instant.ofEpochSecond(unix.longValue()).atZone(ZoneOffset.UTC).toLocalDate().toString();
        }
        return new RateData("open.er-api.com", date, updatedAt, rates);
    }

    private RateData fetchFallback(String base, List<String> symbols) throws Exception {
        StringBuilder url = new StringBuilder(FALLBACK_URL).append("?base=").append(base);
        if (!symbols.isEmpty()) {
            url.append("&symbols=").append(String.join(",", symbols));
        }
        Map<String, Object> root = asMap(Json.parse(getJson(url.toString())));
        Map<String, Double> rates = numericRates(asMap(root.get("rates")));
        if (rates.isEmpty()) {
            throw new IOException("备用接口未返回汇率数据");
        }
        String date = text(root.get("date"));
        return new RateData("frankfurter.dev (ECB)", date, date, rates);
    }

    private static Map<String, Double> numericRates(Map<String, Object> raw) {
        Map<String, Double> result = new LinkedHashMap<>();
        raw.forEach((code, value) -> {
            if (code != null && value instanceof Number number) {
                result.put(code.toUpperCase(Locale.ROOT), number.doubleValue());
            }
        });
        return result;
    }

    private static List<String> parseSymbols(Object value) {
        LinkedHashSet<String> result = new LinkedHashSet<>();
        if (value instanceof List<?> list) {
            for (Object item : list) {
                addSymbol(result, item);
            }
        } else if (value != null) {
            for (String item : String.valueOf(value).split("[,，;\\s]+")) {
                addSymbol(result, item);
            }
        }
        if (result.size() > 60) {
            throw new IllegalArgumentException("symbols 最多支持 60 个币种");
        }
        return new ArrayList<>(result);
    }

    private static void addSymbol(LinkedHashSet<String> target, Object value) {
        String raw = text(value);
        if (raw != null) {
            target.add(normalizeCurrency(raw, null));
        }
    }

    private static String normalizeCurrency(String raw, String fallback) {
        if (raw == null) {
            return fallback;
        }
        String code = raw.trim().toUpperCase(Locale.ROOT);
        if (code.isEmpty()) {
            return fallback;
        }
        if ("RMB".equals(code)) {
            code = "CNY";
        }
        if (!code.matches("[A-Z]{3}")) {
            throw new IllegalArgumentException("币种代码无效：" + raw + "（需要 ISO 4217 三字母代码，如 USD、CNY）");
        }
        return code;
    }

    private static double round(double value) {
        return BigDecimal.valueOf(value).setScale(6, RoundingMode.HALF_UP).stripTrailingZeros().doubleValue();
    }

    private String getJson(String url) throws IOException, InterruptedException {
        HttpRequest request = HttpRequest.newBuilder(URI.create(url))
                .timeout(Duration.ofSeconds(12))
                .header("User-Agent", USER_AGENT)
                .header("Accept", "application/json")
                .GET()
                .build();
        HttpResponse<String> response = HTTP.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        if (response.statusCode() != 200) {
            throw new IOException("HTTP " + response.statusCode() + ": " + truncate(response.body(), 200));
        }
        return response.body();
    }

    private static String message(Exception error) {
        return error.getMessage() == null ? error.getClass().getSimpleName() : error.getMessage();
    }

    private static String truncate(String value, int max) {
        if (value == null) {
            return "";
        }
        return value.length() <= max ? value : value.substring(0, max) + "...";
    }

    private static Map<String, Object> asMap(Object value) {
        if (value instanceof Map<?, ?> map) {
            Map<String, Object> result = new LinkedHashMap<>();
            map.forEach((key, item) -> result.put(String.valueOf(key), item));
            return result;
        }
        return new LinkedHashMap<>();
    }

    private static String text(Object value) {
        if (value == null) {
            return null;
        }
        String result = String.valueOf(value).trim();
        return result.isEmpty() ? null : result;
    }

    private static double doubleValue(Object value, double fallback) {
        if (value instanceof Number number) {
            return number.doubleValue();
        }
        try {
            return value == null ? fallback : Double.parseDouble(String.valueOf(value));
        } catch (NumberFormatException e) {
            return fallback;
        }
    }

    private record RateData(String provider, String date, String updatedAt, Map<String, Double> rates) {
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
