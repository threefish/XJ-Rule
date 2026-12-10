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
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.Charset;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 股票行情插件：腾讯行情接口，支持 A 股、港股、美股与指数，无需 API Key。
 */
public class StockQuoteTool implements PluginTool {

    private static final String QUOTE_URL = "https://qt.gtimg.cn/q=";
    private static final String USER_AGENT = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) XJ-Rule-FxPlugin/1.0";
    private static final int MAX_SYMBOLS = 20;
    private static final Charset GBK = Charset.forName("GBK");

    /** worker 常驻后复用同一个 client，连接池与 TLS 会话才能跨调用生效 */
    private static final HttpClient HTTP = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(8))
            .followRedirects(HttpClient.Redirect.NORMAL)
            .build();

    @Override
    public Object execute(Map<String, Object> args) throws Exception {
        List<String> symbols = parseSymbols(args.get("symbols"));
        String body = new String(getBytes(QUOTE_URL + String.join(",", symbols)), GBK);
        Map<String, String> payloads = parsePayloads(body);

        List<Map<String, Object>> quotes = new ArrayList<>();
        List<Map<String, Object>> failed = new ArrayList<>();
        for (String symbol : symbols) {
            String payload = payloads.get(symbol.toLowerCase(Locale.ROOT));
            Map<String, Object> quote = payload == null ? null : parseQuote(symbol, payload);
            if (quote == null) {
                Map<String, Object> error = new LinkedHashMap<>();
                error.put("symbol", symbol);
                error.put("reason", "代码不存在、已退市或数据源未返回");
                failed.add(error);
            } else {
                quotes.add(quote);
            }
        }

        if (quotes.isEmpty()) {
            StringBuilder detail = new StringBuilder();
            for (Map<String, Object> error : failed) {
                if (!detail.isEmpty()) {
                    detail.append("，");
                }
                detail.append(error.get("symbol"));
            }
            throw new IllegalArgumentException("未获取到行情：" + detail
                    + "。A 股用 6 位数字（600519）、港股 5 位（00700）、美股字母（AAPL）");
        }

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("success", true);
        result.put("count", quotes.size());
        result.put("quotes", quotes);
        if (!failed.isEmpty()) {
            result.put("failed", failed);
        }
        result.put("source", "qt.gtimg.cn (腾讯行情)");
        result.put("note", "行情可能有延迟；A 股成交量单位为股（已由手换算），成交额已换算为元");
        return result;
    }

    private Map<String, String> parsePayloads(String body) {
        Map<String, String> result = new LinkedHashMap<>();
        for (String line : body.split("\\r?\\n")) {
            String text = line.trim();
            if (!text.startsWith("v_")) {
                continue;
            }
            int start = text.indexOf("=\"");
            int end = text.lastIndexOf('"');
            if (start < 0 || end <= start + 2) {
                continue;
            }
            String key = text.substring(2, start);
            result.put(key.toLowerCase(Locale.ROOT), text.substring(start + 2, end));
        }
        return result;
    }

    private Map<String, Object> parseQuote(String symbol, String payload) {
        String[] fields = payload.split("~", -1);
        if (fields.length < 35 || fields[1] == null || fields[1].isBlank()) {
            return null;
        }
        boolean aShare = symbol.startsWith("sh") || symbol.startsWith("sz") || symbol.startsWith("bj");
        boolean hongKong = symbol.startsWith("hk");
        String market = symbol.startsWith("sh") ? "SH"
                : symbol.startsWith("sz") ? "SZ"
                : symbol.startsWith("bj") ? "BJ"
                : hongKong ? "HK" : "US";
        String currency = aShare ? "CNY" : hongKong ? "HKD" : "USD";

        double price = number(fields, 3);
        double previousClose = number(fields, 4);
        double open = number(fields, 5);
        double high = number(fields, 33);
        double low = number(fields, 34);
        double change = number(fields, 31);
        double changePercent = number(fields, 32);
        String quoteTime = fields.length > 30 ? fields[30].trim() : null;

        double volumeRaw = number(fields, 36);
        if (volumeRaw <= 0) {
            volumeRaw = number(fields, 6);
        }
        double volume = aShare ? volumeRaw * 100 : volumeRaw;

        double amount = number(fields, 37);
        if (aShare) {
            amount = amount * 10000;
        }

        Map<String, Object> quote = new LinkedHashMap<>();
        quote.put("symbol", symbol);
        quote.put("name", fields[1].trim());
        quote.put("code", fields[2].trim());
        quote.put("market", market);
        quote.put("currency", currency);
        quote.put("price", price);
        quote.put("change", change);
        quote.put("changePercent", changePercent);
        quote.put("open", open);
        quote.put("previousClose", previousClose);
        quote.put("high", high);
        quote.put("low", low);
        quote.put("volume", volume);
        if (aShare) {
            quote.put("volumeLots", volumeRaw);
        }
        quote.put("amount", amount);
        if (quoteTime != null && !quoteTime.isBlank()) {
            quote.put("quoteTime", quoteTime);
        }

        double turnoverRate = number(fields, 38);
        if (turnoverRate > 0) {
            quote.put("turnoverRate", turnoverRate);
        }
        double pe = number(fields, 39);
        if (pe > 0) {
            quote.put("pe", pe);
        }
        double amplitude = number(fields, 43);
        if (amplitude > 0) {
            quote.put("amplitude", amplitude);
        }
        double marketCap = number(fields, 45);
        if (marketCap > 0) {
            quote.put("marketCap", Math.round(marketCap * 100_000_000));
        }
        double pb = number(fields, 46);
        if (pb > 0) {
            quote.put("pb", pb);
        }
        return quote;
    }

    private List<String> parseSymbols(Object value) {
        List<String> raw = new ArrayList<>();
        if (value instanceof List<?> list) {
            for (Object item : list) {
                String text = text(item);
                if (text != null) {
                    raw.add(text);
                }
            }
        } else if (value != null) {
            for (String item : String.valueOf(value).split("[,，;\\s]+")) {
                if (!item.isBlank()) {
                    raw.add(item.trim());
                }
            }
        }
        if (raw.isEmpty()) {
            throw new IllegalArgumentException("symbols 不能为空，例如：600519,00700,AAPL");
        }

        LinkedHashSet<String> result = new LinkedHashSet<>();
        for (String item : raw) {
            result.add(normalizeSymbol(item));
        }
        if (result.size() > MAX_SYMBOLS) {
            throw new IllegalArgumentException("一次最多查询 " + MAX_SYMBOLS + " 只股票");
        }
        return new ArrayList<>(result);
    }

    private static String normalizeSymbol(String raw) {
        String value = raw.trim();
        int dot = value.lastIndexOf('.');
        if (dot > 0) {
            String code = value.substring(0, dot).trim();
            String suffix = value.substring(dot + 1).trim().toUpperCase(Locale.ROOT);
            switch (suffix) {
                case "SH", "SS" -> {
                    return "sh" + sixDigits(code, raw);
                }
                case "SZ" -> {
                    return "sz" + sixDigits(code, raw);
                }
                case "BJ" -> {
                    return "bj" + sixDigits(code, raw);
                }
                case "HK" -> {
                    return "hk" + hkDigits(code, raw);
                }
                case "US" -> {
                    return "us" + usCode(code, raw);
                }
                default -> {
                    if (code.matches("\\d+")) {
                        throw new IllegalArgumentException("未识别的市场后缀：" + raw
                                + "。支持 .SH/.SS、.SZ、.BJ、.HK、.US");
                    }
                    if (suffix.length() == 1) {
                        return "us" + value.toUpperCase(Locale.ROOT);
                    }
                    return "us" + usCode(code, raw);
                }
            }
        }

        String lower = value.toLowerCase(Locale.ROOT);
        if (lower.matches("(sh|sz|bj)\\d{6}")) {
            return lower;
        }
        if (lower.matches("hk\\d{1,5}")) {
            return "hk" + pad(lower.substring(2), 5);
        }
        if (lower.matches("us[a-z0-9.\\-]+")) {
            return "us" + value.substring(2).toUpperCase(Locale.ROOT);
        }
        if (value.matches("\\d{6}")) {
            return marketByDigits(value, raw) + value;
        }
        if (value.matches("\\d{1,5}")) {
            return "hk" + pad(value, 5);
        }
        if (value.toUpperCase(Locale.ROOT).matches("[A-Z][A-Z0-9.\\-]{0,14}")) {
            return "us" + value.toUpperCase(Locale.ROOT);
        }
        throw new IllegalArgumentException("股票代码无法识别：" + raw
                + "。A 股用 6 位数字，港股 5 位，美股字母，或使用 600519.SH / 0700.HK / AAPL.US");
    }

    private static String marketByDigits(String code, String raw) {
        if (code.length() != 6) {
            throw new IllegalArgumentException("A 股代码必须是 6 位数字：" + raw);
        }
        char first = code.charAt(0);
        return switch (first) {
            case '6', '9', '5' -> "sh";
            case '0', '3', '1', '2' -> "sz";
            case '4', '8' -> "bj";
            default -> throw new IllegalArgumentException("无法判断 A 股市场：" + raw);
        };
    }

    private static String sixDigits(String code, String raw) {
        String digits = code.trim();
        if (!digits.matches("\\d{6}")) {
            throw new IllegalArgumentException("A 股代码必须是 6 位数字：" + raw);
        }
        return digits;
    }

    private static String hkDigits(String code, String raw) {
        String digits = code.trim();
        if (!digits.matches("\\d{1,5}")) {
            throw new IllegalArgumentException("港股代码必须是 1-5 位数字：" + raw);
        }
        return pad(digits, 5);
    }

    private static String usCode(String code, String raw) {
        String value = code.trim().toUpperCase(Locale.ROOT);
        if (!value.matches("[A-Z][A-Z0-9.\\-]{0,14}")) {
            throw new IllegalArgumentException("美股代码格式无效：" + raw);
        }
        return value;
    }

    private static String pad(String value, int length) {
        return "0".repeat(Math.max(0, length - value.length())) + value;
    }

    private static double number(String[] fields, int index) {
        if (index >= fields.length) {
            return 0;
        }
        String value = fields[index] == null ? "" : fields[index].trim();
        if (value.isEmpty()) {
            return 0;
        }
        try {
            return Double.parseDouble(value);
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    private byte[] getBytes(String url) throws IOException, InterruptedException {
        HttpRequest request = HttpRequest.newBuilder(URI.create(url))
                .timeout(Duration.ofSeconds(12))
                .header("User-Agent", USER_AGENT)
                .header("Referer", "https://gu.qq.com/")
                .GET()
                .build();
        HttpResponse<byte[]> response = HTTP.send(request, HttpResponse.BodyHandlers.ofByteArray());
        if (response.statusCode() != 200) {
            throw new IOException("行情服务返回 HTTP " + response.statusCode());
        }
        return response.body();
    }

    private static String text(Object value) {
        if (value == null) {
            return null;
        }
        String result = String.valueOf(value).trim();
        return result.isEmpty() ? null : result;
    }
}
