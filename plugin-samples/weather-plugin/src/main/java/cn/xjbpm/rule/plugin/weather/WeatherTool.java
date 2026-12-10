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

package cn.xjbpm.rule.plugin.weather;

import cn.xjbpm.rule.plugin.api.PluginTool;

import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpConnectTimeoutException;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 天气查询插件：Open-Meteo 地理编码 + 实时天气 + 逐日预报 + 可选空气质量。
 * 仅依赖 JDK，无 API Key。
 */
public class WeatherTool implements PluginTool {

    private static final String GEO_URL = "https://geocoding-api.open-meteo.com/v1/search";
    private static final String FORECAST_URL = "https://api.open-meteo.com/v1/forecast";
    private static final String AIR_URL = "https://air-quality-api.open-meteo.com/v1/air-quality";
    private static final String USER_AGENT = "XJ-Rule-WeatherPlugin/1.0";

    /** 宿主插件超时为 30s，整体预算压到 24s，给类加载与结果序列化留余量 */
    private static final long CALL_BUDGET_MILLIS = 24_000L;

    /** 单次 HTTP 请求上限（含连接与读取） */
    private static final long REQUEST_TIMEOUT_MILLIS = 8_000L;

    /** 连接抖动时重试一次，境外接口一次超时不应直接失败 */
    private static final int MAX_ATTEMPTS = 2;

    private static final long RETRY_BACKOFF_MILLIS = 300L;

    /** 剩余时间太少时放弃可选的空气质量查询，避免整体超时 */
    private static final long MIN_AIR_QUALITY_MILLIS = 4_000L;

    private static final Pattern COORDINATES = Pattern.compile(
            "^\\s*(-?\\d{1,3}(?:\\.\\d+)?)\\s*[,，]\\s*(-?\\d{1,3}(?:\\.\\d+)?)\\s*$");

    /** worker 常驻后复用同一个 client，连接池与 TLS 会话才能跨调用生效 */
    private static final HttpClient HTTP = HttpClient.newBuilder()
            .connectTimeout(Duration.ofMillis(REQUEST_TIMEOUT_MILLIS))
            .followRedirects(HttpClient.Redirect.NORMAL)
            .build();

    @Override
    public Object execute(Map<String, Object> args) throws Exception {
        long deadline = System.nanoTime() + Duration.ofMillis(CALL_BUDGET_MILLIS).toNanos();
        boolean english = isEnglish(args.get("language"));
        int days = clamp(intValue(args.get("days"), 3), 1, 16);
        Location location = resolveLocation(args, english, deadline);
        boolean includeAir = booleanValue(args.get("include_air_quality"));

        Map<String, Object> forecastRoot = asMap(Json.parse(
                getJson("天气预报", buildForecastUrl(location, days), deadline)));

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("success", true);
        result.put("location", location.toMap());
        result.put("timezone", forecastRoot.get("timezone"));
        result.put("utcOffsetSeconds", forecastRoot.get("utc_offset_seconds"));
        result.put("current", buildCurrent(asMap(forecastRoot.get("current")), english));
        result.put("daily", buildDaily(asMap(forecastRoot.get("daily")), english));
        result.put("units", buildUnits(forecastRoot));
        if (includeAir) {
            result.put("airQuality", fetchAirQuality(location, english, deadline));
        }
        result.put("source", "Open-Meteo");
        result.put("generatedAt", OffsetDateTime.now().toString());
        return result;
    }

    private String buildForecastUrl(Location location, int days) {
        return FORECAST_URL
                + "?latitude=" + location.latitude() + "&longitude=" + location.longitude()
                + "&current=temperature_2m,relative_humidity_2m,apparent_temperature,is_day,precipitation,"
                + "weather_code,cloud_cover,pressure_msl,wind_speed_10m,wind_direction_10m,wind_gusts_10m"
                + "&daily=weather_code,temperature_2m_max,temperature_2m_min,apparent_temperature_max,"
                + "apparent_temperature_min,precipitation_sum,precipitation_probability_max,wind_speed_10m_max,"
                + "wind_direction_10m_dominant,sunrise,sunset,uv_index_max"
                + "&timezone=auto&forecast_days=" + days;
    }

    private Map<String, Object> buildCurrent(Map<String, Object> current, boolean english) {
        int code = intValue(current.get("weather_code"), -1);
        double windDirection = doubleValue(current.get("wind_direction_10m"), 0);
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("time", current.get("time"));
        result.put("temperature", current.get("temperature_2m"));
        result.put("apparentTemperature", current.get("apparent_temperature"));
        result.put("humidity", current.get("relative_humidity_2m"));
        result.put("precipitation", current.get("precipitation"));
        result.put("cloudCover", current.get("cloud_cover"));
        result.put("pressure", current.get("pressure_msl"));
        result.put("windSpeed", current.get("wind_speed_10m"));
        result.put("windGusts", current.get("wind_gusts_10m"));
        result.put("windDirection", current.get("wind_direction_10m"));
        result.put("windDirectionText", compassText(windDirection, english));
        result.put("isDay", booleanValue(current.get("is_day")));
        result.put("weatherCode", code);
        result.put("weather", weatherText(code, english));
        return result;
    }

    private List<Map<String, Object>> buildDaily(Map<String, Object> daily, boolean english) {
        List<Object> dates = asList(daily.get("time"));
        List<Object> codes = asList(daily.get("weather_code"));
        List<Object> maxTemps = asList(daily.get("temperature_2m_max"));
        List<Object> minTemps = asList(daily.get("temperature_2m_min"));
        List<Object> maxApparent = asList(daily.get("apparent_temperature_max"));
        List<Object> minApparent = asList(daily.get("apparent_temperature_min"));
        List<Object> precipitation = asList(daily.get("precipitation_sum"));
        List<Object> probability = asList(daily.get("precipitation_probability_max"));
        List<Object> windSpeed = asList(daily.get("wind_speed_10m_max"));
        List<Object> windDirection = asList(daily.get("wind_direction_10m_dominant"));
        List<Object> sunrise = asList(daily.get("sunrise"));
        List<Object> sunset = asList(daily.get("sunset"));
        List<Object> uvIndex = asList(daily.get("uv_index_max"));

        List<Map<String, Object>> result = new ArrayList<>();
        for (int i = 0; i < dates.size(); i++) {
            int code = intValue(at(codes, i), -1);
            Map<String, Object> day = new LinkedHashMap<>();
            day.put("date", at(dates, i));
            day.put("weatherCode", code);
            day.put("weather", weatherText(code, english));
            day.put("temperatureMax", at(maxTemps, i));
            day.put("temperatureMin", at(minTemps, i));
            day.put("apparentTemperatureMax", at(maxApparent, i));
            day.put("apparentTemperatureMin", at(minApparent, i));
            day.put("precipitationSum", at(precipitation, i));
            day.put("precipitationProbability", at(probability, i));
            day.put("windSpeedMax", at(windSpeed, i));
            day.put("windDirectionDominant", at(windDirection, i));
            day.put("sunrise", at(sunrise, i));
            day.put("sunset", at(sunset, i));
            day.put("uvIndexMax", at(uvIndex, i));
            result.add(day);
        }
        return result;
    }

    private Map<String, Object> buildUnits(Map<String, Object> forecastRoot) {
        Map<String, Object> currentUnits = asMap(forecastRoot.get("current_units"));
        Map<String, Object> units = new LinkedHashMap<>();
        units.put("temperature", currentUnits.get("temperature_2m"));
        units.put("humidity", currentUnits.get("relative_humidity_2m"));
        units.put("precipitation", currentUnits.get("precipitation"));
        units.put("windSpeed", currentUnits.get("wind_speed_10m"));
        units.put("pressure", currentUnits.get("pressure_msl"));
        return units;
    }

    private Map<String, Object> fetchAirQuality(Location location, boolean english, long deadline) throws Exception {
        if (remainingMillis(deadline) < MIN_AIR_QUALITY_MILLIS) {
            Map<String, Object> skipped = new LinkedHashMap<>();
            skipped.put("error", "剩余调用时间不足，本次未查询空气质量");
            return skipped;
        }
        String url = AIR_URL + "?latitude=" + location.latitude() + "&longitude=" + location.longitude()
                + "&current=pm10,pm2_5,carbon_monoxide,nitrogen_dioxide,sulphur_dioxide,ozone,us_aqi,european_aqi"
                + "&timezone=auto";
        Map<String, Object> root = asMap(Json.parse(getJson("空气质量", url, deadline)));
        Map<String, Object> current = asMap(root.get("current"));
        Map<String, Object> units = asMap(root.get("current_units"));

        int usAqi = intValue(current.get("us_aqi"), -1);
        Map<String, Object> air = new LinkedHashMap<>();
        air.put("time", current.get("time"));
        air.put("pm10", current.get("pm10"));
        air.put("pm25", current.get("pm2_5"));
        air.put("carbonMonoxide", current.get("carbon_monoxide"));
        air.put("nitrogenDioxide", current.get("nitrogen_dioxide"));
        air.put("sulphurDioxide", current.get("sulphur_dioxide"));
        air.put("ozone", current.get("ozone"));
        air.put("usAqi", current.get("us_aqi"));
        air.put("usAqiLevel", aqiLevel(usAqi, english));
        air.put("europeanAqi", current.get("european_aqi"));
        air.put("units", units);
        return air;
    }

    private Location resolveLocation(Map<String, Object> args, boolean english, long deadline) throws Exception {
        Double latitude = nullableDouble(args.get("latitude"));
        Double longitude = nullableDouble(args.get("longitude"));
        String rawLocation = text(args.get("location"));

        if (latitude != null && longitude != null) {
            validateCoordinates(latitude, longitude);
            String name = rawLocation != null ? rawLocation
                    : String.format(Locale.ROOT, "%.4f,%.4f", latitude, longitude);
            return new Location(name, null, null, null, latitude, longitude);
        }

        if (rawLocation == null) {
            throw new IllegalArgumentException("请提供 location（城市名或“纬度,经度”），或同时提供 latitude 和 longitude");
        }

        Matcher matcher = COORDINATES.matcher(rawLocation);
        if (matcher.matches()) {
            double lat = Double.parseDouble(matcher.group(1));
            double lon = Double.parseDouble(matcher.group(2));
            validateCoordinates(lat, lon);
            return new Location(rawLocation.trim(), null, null, null, lat, lon);
        }

        String url = GEO_URL + "?name=" + URLEncoder.encode(rawLocation, StandardCharsets.UTF_8)
                + "&count=1&language=" + (english ? "en" : "zh") + "&format=json";
        Map<String, Object> root = asMap(Json.parse(getJson("地理编码", url, deadline)));
        List<Object> results = asList(root.get("results"));
        if (results.isEmpty()) {
            throw new IllegalArgumentException("未找到地点：" + rawLocation
                    + "。可尝试更完整的名称（如“北京市”“Tokyo”），或直接传 latitude/longitude");
        }
        Map<String, Object> first = asMap(results.get(0));
        return new Location(
                text(first.get("name")),
                text(first.get("country")),
                text(first.get("admin1")),
                text(first.get("timezone")),
                doubleValue(first.get("latitude"), 0),
                doubleValue(first.get("longitude"), 0));
    }

    private void validateCoordinates(double latitude, double longitude) {
        if (latitude < -90 || latitude > 90) {
            throw new IllegalArgumentException("latitude 必须在 -90 到 90 之间");
        }
        if (longitude < -180 || longitude > 180) {
            throw new IllegalArgumentException("longitude 必须在 -180 到 180 之间");
        }
    }

    /**
     * 单次请求失败（超时/连接异常）重试一次，并在错误里带上失败接口，便于判断是哪一段链路不通。
     * 总耗时受 deadline 约束，不会因为重试突破宿主 30s 超时。
     */
    private String getJson(String label, String url, long deadline) throws IOException, InterruptedException {
        String host = endpoint(url);
        IOException failure = null;
        String reason = null;
        boolean retried = false;
        for (int attempt = 1; attempt <= MAX_ATTEMPTS; attempt++) {
            long remaining = remainingMillis(deadline);
            if (remaining < 1_000) {
                break;
            }
            if (attempt > 1) {
                retried = true;
                Thread.sleep(Math.min(RETRY_BACKOFF_MILLIS, remainingMillis(deadline)));
            }
            HttpRequest request = HttpRequest.newBuilder(URI.create(url))
                    .timeout(Duration.ofMillis(Math.min(REQUEST_TIMEOUT_MILLIS, remaining)))
                    .header("User-Agent", USER_AGENT)
                    .header("Accept", "application/json")
                    .GET()
                    .build();
            HttpResponse<String> response;
            try {
                response = HTTP.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw e;
            } catch (IOException e) {
                failure = e;
                reason = timeoutText(e);
                continue;
            }
            if (response.statusCode() != 200) {
                throw new IOException(label + "返回 HTTP " + response.statusCode() + "（" + host + "）: "
                        + truncate(response.body(), 300));
            }
            return response.body();
        }
        String detail = reason != null ? reason : "剩余调用时间不足";
        throw new IOException(label + "失败（" + host + "）：" + detail + (retried ? "，已重试 1 次" : ""), failure);
    }

    private static long remainingMillis(long deadline) {
        return (deadline - System.nanoTime()) / 1_000_000L;
    }

    private static String endpoint(String url) {
        try {
            String host = URI.create(url).getHost();
            return host == null ? url : host;
        } catch (IllegalArgumentException e) {
            return url;
        }
    }

    private static String timeoutText(Throwable e) {
        if (e instanceof HttpConnectTimeoutException) {
            return "连接超时";
        }
        if (e instanceof HttpTimeoutException) {
            return "请求超时";
        }
        String message = e.getMessage();
        return message == null || message.isBlank() ? e.getClass().getSimpleName() : message;
    }

    private static String weatherText(int code, boolean english) {
        String zh;
        String en;
        switch (code) {
            case 0 -> { zh = "晴"; en = "Clear sky"; }
            case 1 -> { zh = "大部晴朗"; en = "Mainly clear"; }
            case 2 -> { zh = "多云"; en = "Partly cloudy"; }
            case 3 -> { zh = "阴"; en = "Overcast"; }
            case 45 -> { zh = "雾"; en = "Fog"; }
            case 48 -> { zh = "雾凇"; en = "Depositing rime fog"; }
            case 51 -> { zh = "小毛毛雨"; en = "Light drizzle"; }
            case 53 -> { zh = "毛毛雨"; en = "Moderate drizzle"; }
            case 55 -> { zh = "密毛毛雨"; en = "Dense drizzle"; }
            case 56 -> { zh = "轻度冻毛毛雨"; en = "Light freezing drizzle"; }
            case 57 -> { zh = "强冻毛毛雨"; en = "Dense freezing drizzle"; }
            case 61 -> { zh = "小雨"; en = "Slight rain"; }
            case 63 -> { zh = "中雨"; en = "Moderate rain"; }
            case 65 -> { zh = "大雨"; en = "Heavy rain"; }
            case 66 -> { zh = "轻度冻雨"; en = "Light freezing rain"; }
            case 67 -> { zh = "强冻雨"; en = "Heavy freezing rain"; }
            case 71 -> { zh = "小雪"; en = "Slight snow"; }
            case 73 -> { zh = "中雪"; en = "Moderate snow"; }
            case 75 -> { zh = "大雪"; en = "Heavy snow"; }
            case 77 -> { zh = "米雪"; en = "Snow grains"; }
            case 80 -> { zh = "小阵雨"; en = "Slight rain showers"; }
            case 81 -> { zh = "阵雨"; en = "Moderate rain showers"; }
            case 82 -> { zh = "强阵雨"; en = "Violent rain showers"; }
            case 85 -> { zh = "小阵雪"; en = "Slight snow showers"; }
            case 86 -> { zh = "强阵雪"; en = "Heavy snow showers"; }
            case 95 -> { zh = "雷阵雨"; en = "Thunderstorm"; }
            case 96 -> { zh = "雷阵雨伴小冰雹"; en = "Thunderstorm with slight hail"; }
            case 99 -> { zh = "雷阵雨伴大冰雹"; en = "Thunderstorm with heavy hail"; }
            default -> { zh = "未知"; en = "Unknown"; }
        }
        return english ? en : zh;
    }

    private static String compassText(double degrees, boolean english) {
        String[] zh = {"北", "北东北", "东北", "东东北", "东", "东东南", "东南", "南东南",
                "南", "南西南", "西南", "西西南", "西", "西西北", "西北", "北西北"};
        String[] en = {"N", "NNE", "NE", "ENE", "E", "ESE", "SE", "SSE",
                "S", "SSW", "SW", "WSW", "W", "WNW", "NW", "NNW"};
        int index = (int) Math.round(((degrees % 360 + 360) % 360) / 22.5) % 16;
        return english ? en[index] : zh[index];
    }

    private static String aqiLevel(int aqi, boolean english) {
        if (aqi < 0) {
            return english ? "Unknown" : "未知";
        }
        if (aqi <= 50) {
            return english ? "Good" : "优";
        }
        if (aqi <= 100) {
            return english ? "Moderate" : "良";
        }
        if (aqi <= 150) {
            return english ? "Unhealthy for sensitive groups" : "轻度污染";
        }
        if (aqi <= 200) {
            return english ? "Unhealthy" : "中度污染";
        }
        if (aqi <= 300) {
            return english ? "Very unhealthy" : "重度污染";
        }
        return english ? "Hazardous" : "严重污染";
    }

    private static boolean isEnglish(Object value) {
        String language = text(value);
        return language != null && language.toLowerCase(Locale.ROOT).startsWith("en");
    }

    private static Object at(List<Object> list, int index) {
        return index < list.size() ? list.get(index) : null;
    }

    private static int clamp(int value, int min, int max) {
        return Math.max(min, Math.min(max, value));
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

    private static Double nullableDouble(Object value) {
        if (value instanceof Number number) {
            return number.doubleValue();
        }
        String text = text(value);
        if (text == null) {
            return null;
        }
        try {
            return Double.parseDouble(text);
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("数值格式无效：" + text);
        }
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
        // Open-Meteo 的 is_day 是 0/1 数值，Boolean.parseBoolean("1") 会得到 false
        if (value instanceof Number number) {
            return number.intValue() != 0;
        }
        String text = text(value);
        return text != null && ("true".equalsIgnoreCase(text) || "1".equals(text));
    }

    private record Location(String name, String country, String admin1, String timezone,
                            double latitude, double longitude) {

        Map<String, Object> toMap() {
            Map<String, Object> map = new LinkedHashMap<>();
            map.put("name", name);
            if (admin1 != null && !admin1.equals(name)) {
                map.put("admin1", admin1);
            }
            if (country != null) {
                map.put("country", country);
            }
            if (timezone != null) {
                map.put("timezone", timezone);
            }
            map.put("latitude", latitude);
            map.put("longitude", longitude);
            StringBuilder display = new StringBuilder(name == null ? "" : name);
            if (admin1 != null && !admin1.equals(name)) {
                display.append(" · ").append(admin1);
            }
            if (country != null && !country.equals(name) && !country.equals(admin1)) {
                display.append(" · ").append(country);
            }
            map.put("displayName", display.toString());
            return map;
        }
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
