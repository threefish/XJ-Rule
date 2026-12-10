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

package cn.xjbpm.rule.plugin.search360;

import cn.xjbpm.rule.plugin.api.PluginTool;
import java.net.URI;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 360 搜索工具 - 通过 HTTP 请求获取 360 搜索结果页面并解析为结构化数据。
 * <p>
 * 360 搜索（so.com）无需 API Key，直接调用，适合国内环境使用。
 * 自动过滤广告和推广内容，仅返回自然搜索结果。
 */
public class Search360Tool implements PluginTool {

    private static final Pattern LI_RES_LIST = Pattern.compile(
            "<li\\s+class=\"res-list([^\"]*)\"([^>]*)>([\\s\\S]*?)</li>", Pattern.CASE_INSENSITIVE);
    private static final Pattern H3_TITLE = Pattern.compile(
            "<h3[^>]*>([\\s\\S]*?)</h3>", Pattern.CASE_INSENSITIVE);
    private static final Pattern LINK_IN_H3 = Pattern.compile(
            "<a\\s+([^>]*)>([\\s\\S]*?)</a>", Pattern.CASE_INSENSITIVE);
    private static final Pattern ATTR_DATA_MDURL = Pattern.compile(
            "data-mdurl=\"([^\"]+)\"", Pattern.CASE_INSENSITIVE);
    private static final Pattern ATTR_HREF = Pattern.compile(
            "href=\"([^\"]+)\"", Pattern.CASE_INSENSITIVE);
    private static final Pattern SUMMARY_SPAN = Pattern.compile(
            "data-result-summary[^>]*>([\\s\\S]*?)</span>", Pattern.CASE_INSENSITIVE);
    private static final Pattern DESC_P = Pattern.compile(
            "<p\\s+class=\"res-desc\">([\\s\\S]*?)</p>", Pattern.CASE_INSENSITIVE);
    private static final Pattern ALL_TAGS = Pattern.compile("<[^>]+>");
    private static final Pattern WHITESPACE = Pattern.compile("\\s+");

    /** worker 常驻后复用同一个 client，连接池与 TLS 会话才能跨调用生效 */
    private static final HttpClient HTTP = HttpClient.newHttpClient();

    @Override
    public Object execute(Map<String, Object> args) throws Exception {
        String query = (String) args.get("query");
        if (query == null || query.trim().isEmpty()) {
            throw new IllegalArgumentException("query 参数不能为空");
        }

        int count = args.containsKey("count") ? ((Number) args.get("count")).intValue() : 5;
        String encoded = URLEncoder.encode(query.trim(), "UTF-8");

        HttpRequest request = HttpRequest.newBuilder()
                .uri(URI.create("https://www.so.com/s?q=" + encoded + "&pn=" + count))
                .timeout(java.time.Duration.ofSeconds(10))
                .header("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36")
                .header("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8")
                .header("Accept-Language", "zh-CN,zh;q=0.9,en;q=0.8")
                .GET()
                .build();

        HttpResponse<String> response = HTTP.send(request, HttpResponse.BodyHandlers.ofString());

        if (response.statusCode() != 200) {
            return Map.of(
                    "error", "搜索请求失败",
                    "statusCode", response.statusCode(),
                    "bodyLength", response.body().length()
            );
        }

        List<Map<String, String>> results = parseResults(response.body(), count);

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("query", query);
        result.put("count", results.size());
        result.put("results", results);
        return result;
    }

    private List<Map<String, String>> parseResults(String html, int maxCount) {
        List<Map<String, String>> results = new ArrayList<>();
        Matcher liMatcher = LI_RES_LIST.matcher(html);

        while (liMatcher.find() && results.size() < maxCount) {
            String extraClasses = liMatcher.group(1);
            String attrs = liMatcher.group(2);
            String content = liMatcher.group(3);

            if (isAd(extraClasses, attrs, content)) {
                continue;
            }

            String title = extractTitle(content);
            String url = extractUrl(content);
            String summary = extractSummary(content);

            if (title == null || title.isEmpty() || url == null || url.isEmpty()) {
                continue;
            }

            Map<String, String> item = new LinkedHashMap<>();
            item.put("title", title);
            item.put("url", url);
            if (summary != null && !summary.isEmpty()) {
                item.put("summary", summary);
            }
            results.add(item);
        }

        return results;
    }

    private boolean isAd(String extraClasses, String attrs, String content) {
        if (extraClasses != null) {
            String lower = extraClasses.toLowerCase();
            if (lower.contains("medi") || lower.contains("spread") || lower.contains("ad ")) {
                return true;
            }
        }
        if (content.contains("广告</span>") || content.contains("广告</a>") || content.contains("广告</div>")) {
            return true;
        }
        if (attrs.contains("data-result-type=\"ad\"") || attrs.contains("data-result-type=\"medi\"")) {
            return true;
        }
        return false;
    }

    private String extractTitle(String content) {
        Matcher h3Matcher = H3_TITLE.matcher(content);
        if (!h3Matcher.find()) {
            return null;
        }
        String h3Content = h3Matcher.group(1);

        Matcher linkMatcher = LINK_IN_H3.matcher(h3Content);
        if (linkMatcher.find()) {
            return cleanText(linkMatcher.group(2));
        }

        return cleanText(h3Content);
    }

    private String extractUrl(String content) {
        Matcher h3Matcher = H3_TITLE.matcher(content);
        if (!h3Matcher.find()) {
            return null;
        }
        String h3Content = h3Matcher.group(1);

        Matcher linkMatcher = LINK_IN_H3.matcher(h3Content);
        if (!linkMatcher.find()) {
            return null;
        }
        String linkAttrs = linkMatcher.group(1);

        Matcher mdurlMatcher = ATTR_DATA_MDURL.matcher(linkAttrs);
        if (mdurlMatcher.find()) {
            return decodeHtmlEntities(mdurlMatcher.group(1));
        }

        Matcher hrefMatcher = ATTR_HREF.matcher(linkAttrs);
        if (hrefMatcher.find()) {
            String href = decodeHtmlEntities(hrefMatcher.group(1));
            if (href.contains("so.com/link")) {
                return extractRedirectTarget(href);
            }
            return href;
        }

        return null;
    }

    private String extractRedirectTarget(String redirectUrl) {
        try {
            int qIdx = redirectUrl.indexOf('?');
            if (qIdx < 0) {
                return redirectUrl;
            }
            String queryString = redirectUrl.substring(qIdx + 1);
            for (String param : queryString.split("&")) {
                int eqIdx = param.indexOf('=');
                if (eqIdx > 0) {
                    String key = param.substring(0, eqIdx);
                    if ("url".equals(key) || "m".equals(key)) {
                        return URLDecoder.decode(param.substring(eqIdx + 1), "UTF-8");
                    }
                }
            }
        } catch (Exception ignored) {
        }
        return redirectUrl;
    }

    private String extractSummary(String content) {
        Matcher summaryMatcher = SUMMARY_SPAN.matcher(content);
        if (summaryMatcher.find()) {
            return cleanText(summaryMatcher.group(1));
        }

        Matcher descMatcher = DESC_P.matcher(content);
        if (descMatcher.find()) {
            String desc = descMatcher.group(1);
            Matcher innerSummary = SUMMARY_SPAN.matcher(desc);
            if (innerSummary.find()) {
                return cleanText(innerSummary.group(1));
            }
            return cleanText(desc);
        }

        return null;
    }

    private String cleanText(String html) {
        if (html == null || html.isEmpty()) {
            return "";
        }
        String text = ALL_TAGS.matcher(html).replaceAll(" ");
        text = decodeHtmlEntities(text);
        text = WHITESPACE.matcher(text.trim()).replaceAll(" ");
        return text;
    }

    private String decodeHtmlEntities(String text) {
        if (text == null) {
            return "";
        }
        return text
                .replace("&amp;", "&")
                .replace("&lt;", "<")
                .replace("&gt;", ">")
                .replace("&quot;", "\"")
                .replace("&#39;", "'")
                .replace("&nbsp;", " ")
                .replace("&#x27;", "'")
                .replace("&#x2F;", "/");
    }
}
