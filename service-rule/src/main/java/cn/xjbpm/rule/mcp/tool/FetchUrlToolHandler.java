/**
 * Copyright 2025 threefish.
 * <p>
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at:
 * <p>
 * http://www.apache.org/licenses/LICENSE-2.0
 * <p>
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package cn.xjbpm.rule.mcp.tool;

import cn.xjbpm.rule.common.utils.LogMaskUtils;
import cn.xjbpm.rule.common.utils.http.HttpCallResult;
import cn.xjbpm.rule.common.utils.http.HttpCallUtil;
import cn.xjbpm.rule.common.utils.http.TimeoutOptions;
import cn.xjbpm.rule.mcp.converter.McpResponseConverter;
import cn.xjbpm.rule.service.UserContext;
import cn.xjbpm.rule.service.WebPageCacheService;
import com.vladsch.flexmark.html2md.converter.FlexmarkHtmlConverter;
import io.modelcontextprotocol.server.McpSyncServerExchange;
import io.modelcontextprotocol.spec.McpSchema;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;
import org.jsoup.nodes.Node;
import org.jsoup.nodes.Comment;
import org.springframework.http.HttpMethod;

import java.net.URI;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * FetchUrlToolHandler服务
 * <p>
 * 抓取网页并转换为 Markdown，全文写入本地网页缓存（{@link WebPageCacheService}），
 * 工具返回值仅包含元数据、标题大纲与开头片段，Agent 可通过 read_cached_page
 * 按 cacheId 分页读取全文，以降低上下文占用。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
@Slf4j
@RequiredArgsConstructor
public class FetchUrlToolHandler {

    /**
     * 默认返回的开头片段长度（字符）
     */
    private static final int DEFAULT_PREVIEW_LENGTH = 2000;
    private static final int MAX_OUTLINE_ITEMS = 50;
    private static final int MAX_REDIRECTS = 5;
    /** 网页正文上限：超过后拒绝抓取，避免不可信站点用超大响应打满堆或磁盘 */
    private static final int MAX_RESPONSE_BYTES = 5 * 1024 * 1024;
    private static final Set<Integer> REDIRECT_STATUS = Set.of(301, 302, 303, 307, 308);

    /**
     * 允许调用方覆盖的请求头；Host / Cookie / Authorization 等一律不接受
     */
    private static final Map<String, String> ALLOWED_CUSTOM_HEADERS = Map.of(
            "accept", "Accept",
            "accept-language", "Accept-Language",
            "user-agent", "User-Agent");

    private final WebPageCacheService cacheService;

    public McpSchema.CallToolResult fetchUrl(McpSyncServerExchange exchange, Map<String, Object> args) {
        try {
            String url = McpResponseConverter.getStringParam(args, "url");
            if (url == null || url.isBlank()) {
                return McpResponseConverter.error("缺少必填参数 url");
            }

            String extractMode = McpResponseConverter.getStringParam(args, "extractMode");
            if (extractMode == null || extractMode.isBlank()) extractMode = "markdown";
            extractMode = extractMode.toLowerCase();
            if (!Set.of("markdown", "text", "html").contains(extractMode)) {
                return McpResponseConverter.error("不支持的 extractMode: " + extractMode + "（可选 markdown/text/html）");
            }
            int previewLength = McpResponseConverter.getIntParam(args, "maxLength", DEFAULT_PREVIEW_LENGTH);
            boolean forceRefresh = McpResponseConverter.getBoolParam(args, "forceRefresh", false);

            log.info("fetch_url: url={}, extractMode={}, forceRefresh={}", LogMaskUtils.maskUrl(url), extractMode, forceRefresh);

            // 1. 解析自定义请求头（白名单）并计算归属用户的 cacheId
            Map<String, String> baseHeaders = new LinkedHashMap<>();
            baseHeaders.put("User-Agent", "Mozilla/5.0 (compatible; RuleEngine/1.0)");
            baseHeaders.put("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8");
            baseHeaders.put("Accept-Language", "zh-CN,zh;q=0.9,en;q=0.8");

            Map<String, String> customHeaders = new LinkedHashMap<>();
            Object rawHeaders = args.get("headers");
            if (rawHeaders instanceof Map<?, ?> headerMap) {
                for (var entry : headerMap.entrySet()) {
                    if (entry.getKey() == null || entry.getValue() == null) {
                        continue;
                    }
                    String name = entry.getKey().toString().trim();
                    String value = entry.getValue().toString();
                    String canonical = ALLOWED_CUSTOM_HEADERS.get(name.toLowerCase(Locale.ROOT));
                    if (canonical == null) {
                        return McpResponseConverter.error("不允许自定义请求头: " + name
                                + "（仅支持 Accept / Accept-Language / User-Agent）");
                    }
                    if (value.indexOf('\r') >= 0 || value.indexOf('\n') >= 0) {
                        return McpResponseConverter.error("请求头包含非法字符: " + name);
                    }
                    customHeaders.put(canonical, value);
                }
            }

            String owner = UserContext.stamp();
            String cacheId = cacheService.cacheIdFor(url, owner, customHeaders);
            if (!forceRefresh) {
                WebPageCacheService.CacheEntry fresh = cacheService.findFresh(cacheId);
                if (fresh != null) {
                    String cachedContent = cacheService.readContent(fresh);
                    if (cachedContent != null) {
                        log.info("fetch_url 命中缓存: cacheId={}, url={}", cacheId, LogMaskUtils.maskUrl(url));
                        return McpResponseConverter.success(
                                buildResponse(fresh, cachedContent, extractMode, previewLength, true, null));
                    }
                }
            }

            // 2. 抓取（含重定向跟踪）
            Map<String, String> requestHeaders = new HashMap<>(baseHeaders);
            requestHeaders.putAll(customHeaders);
            String currentOrigin = origin(url);

            String currentUrl = url;
            List<String> redirectChain = new ArrayList<>();
            HttpCallResult result = null;

            for (int hop = 0; hop <= MAX_REDIRECTS; hop++) {
                result = HttpCallUtil.executeBounded(HttpMethod.GET, currentUrl, null, requestHeaders,
                        null, TimeoutOptions.SLOW, MAX_RESPONSE_BYTES);

                if (!REDIRECT_STATUS.contains(result.getStatusCode())) {
                    break;
                }

                String location = extractHeader(result, "location");
                if (location == null || location.isBlank()) {
                    return McpResponseConverter.error("重定向响应缺少 Location 头");
                }

                String nextUrl = resolveRedirect(currentUrl, location);
                if (nextUrl == null) {
                    return McpResponseConverter.error("无效的重定向地址: " + location);
                }

                redirectChain.add(currentUrl);
                log.info("fetch_url 重定向 [{}]: {} -> {}", hop + 1, LogMaskUtils.maskUrl(currentUrl), LogMaskUtils.maskUrl(nextUrl));
                String nextOrigin = origin(nextUrl);
                if (currentOrigin == null || !currentOrigin.equals(nextOrigin)) {
                    // 跨源跳转只保留默认头，避免调用方提供的头被带到其他主机
                    requestHeaders = new HashMap<>(baseHeaders);
                }
                currentOrigin = nextOrigin;
                currentUrl = nextUrl;
            }

            if (REDIRECT_STATUS.contains(result.getStatusCode())) {
                return McpResponseConverter.error("重定向次数超过上限 (" + MAX_REDIRECTS + ")");
            }

            if (!result.is2xx()) {
                return McpResponseConverter.error("HTTP 请求失败，状态码: " + result.getStatusCode());
            }

            String body = result.getBody() != null ? result.getBody() : "";
            String contentType = String.valueOf(result.getHeaders().getOrDefault("contentType", ""));
            boolean isHtml = contentType.contains("html") || body.stripLeading().startsWith("<");

            // 3. 按模式转换内容
            String content;
            String title = null;
            if (isHtml) {
                Document doc = Jsoup.parse(body, currentUrl);
                title = doc.title();
                if ("markdown".equals(extractMode)) {
                    content = convertToMarkdown(doc);
                } else if ("text".equals(extractMode)) {
                    content = extractTextFromHtml(doc);
                } else {
                    content = body;
                }
            } else {
                content = body;
            }

            // 4. 写入缓存（缓存失败不影响返回）
            WebPageCacheService.CacheEntry entry = cacheService.save(
                    url, owner, customHeaders, title, result.getStatusCode(), contentType, content);
            if (entry == null) {
                // 缓存写入失败时退化为直接返回截断内容
                Map<String, Object> response = new LinkedHashMap<>();
                response.put("url", currentUrl);
                response.put("originalUrl", url);
                response.put("statusCode", result.getStatusCode());
                response.put("contentType", contentType);
                response.put("extractMode", extractMode);
                response.put("cached", false);
                response.put("cacheWarning", "缓存写入失败，仅返回截断内容");
                response.put("content", McpResponseConverter.truncate(content, previewLength));
                response.put("contentLength", content.length());
                return McpResponseConverter.success(response);
            }

            return McpResponseConverter.success(
                    buildResponse(entry, content, extractMode, previewLength, false, redirectChain));

        } catch (SecurityException e) {
            return McpResponseConverter.error(e.getMessage());
        } catch (Exception e) {
            log.error("fetch_url 异常: url={}", LogMaskUtils.maskUrl(String.valueOf(args.get("url"))), e);
            return McpResponseConverter.error(e);
        }
    }

    /**
     * 组装瘦身响应：元数据 + 大纲 + 开头片段，全文留在缓存中由 read_cached_page 按需读取
     */
    private Map<String, Object> buildResponse(WebPageCacheService.CacheEntry entry, String content,
                                              String extractMode, int previewLength, boolean cached,
                                              List<String> redirectChain) {
        Map<String, Object> response = new LinkedHashMap<>();
        response.put("url", entry.url());
        response.put("title", entry.title());
        response.put("statusCode", entry.statusCode());
        response.put("contentType", entry.contentType());
        response.put("extractMode", extractMode);
        response.put("cacheId", entry.cacheId());
        response.put("cachePath", entry.path().toString());
        response.put("cached", cached);
        response.put("fetchedAt", DateTimeFormatter.ISO_INSTANT.format(entry.fetchedAt()));
        response.put("contentLength", content.length());
        if ("markdown".equals(extractMode)) {
            List<String> outline = WebPageCacheService.extractOutline(content, MAX_OUTLINE_ITEMS);
            response.put("outline", outline);
        }
        boolean truncated = content.length() > previewLength;
        response.put("content", McpResponseConverter.truncate(content, previewLength));
        response.put("truncated", truncated);
        if (truncated) {
            response.put("hint", "内容已截断，全文共 " + content.length() + " 字符。"
                    + "如需更多内容，使用 read_cached_page 工具传入 cacheId=\"" + entry.cacheId()
                    + "\"，可用 offset/maxLength 分页读取，或用 heading 参数读取指定章节。");
        }
        if (redirectChain != null && !redirectChain.isEmpty()) {
            response.put("redirects", redirectChain.size());
            response.put("redirectChain", redirectChain);
        }
        return response;
    }

    /**
     * HTML → Markdown：先移除样板噪音节点，优先取 article/main 正文，再转换
     */
    private String convertToMarkdown(Document doc) {
        doc.select("script, style, noscript, iframe, svg, nav, footer, header, aside, form").remove();
        removeComments(doc);
        Element root = doc.selectFirst("article");
        if (root == null) {
            root = doc.selectFirst("main");
        }
        if (root == null) {
            root = doc.body() != null ? doc.body() : doc;
        }
        String markdown = FlexmarkHtmlConverter.builder().build().convert(root.html());
        return markdown.replaceAll("\n{3,}", "\n\n").strip();
    }

    private void removeComments(Node node) {
        List<Node> children = new ArrayList<>(node.childNodes());
        for (Node child : children) {
            if (child instanceof Comment) {
                child.remove();
            } else {
                removeComments(child);
            }
        }
    }

    private String extractTextFromHtml(Document doc) {
        doc.select("script, style, noscript, iframe, svg").remove();
        String text = doc.body() != null ? doc.body().text() : doc.text();
        return text.replaceAll("\\s+", " ").strip();
    }

    private String extractHeader(HttpCallResult result, String headerName) {
        for (var entry : result.getHeaders().entrySet()) {
            if (entry.getKey() != null && entry.getKey().equalsIgnoreCase(headerName)) {
                return entry.getValue() != null ? entry.getValue().toString() : null;
            }
        }
        return null;
    }

    private String resolveRedirect(String currentUrl, String location) {
        try {
            if (location.startsWith("http://") || location.startsWith("https://")) {
                return location;
            }
            URI base = URI.create(currentUrl);
            URI resolved = base.resolve(location);
            String scheme = resolved.getScheme();
            if (scheme == null || (!scheme.equals("http") && !scheme.equals("https"))) {
                return null;
            }
            return resolved.toString();
        } catch (Exception e) {
            return null;
        }
    }

    private String origin(String url) {
        try {
            URI uri = URI.create(url);
            String scheme = uri.getScheme();
            String host = uri.getHost();
            if (scheme == null || host == null) {
                return null;
            }
            int port = uri.getPort();
            if (port < 0) {
                port = "https".equalsIgnoreCase(scheme) ? 443 : 80;
            }
            return (scheme + "://" + host + ":" + port).toLowerCase(Locale.ROOT);
        } catch (Exception e) {
            return null;
        }
    }
}
