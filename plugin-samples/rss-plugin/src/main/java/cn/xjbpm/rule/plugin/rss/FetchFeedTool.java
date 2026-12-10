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

package cn.xjbpm.rule.plugin.rss;

import cn.xjbpm.rule.plugin.api.PluginTool;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;
import org.xml.sax.SAXException;
import org.xml.sax.helpers.DefaultHandler;

import javax.xml.parsers.DocumentBuilder;
import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.parsers.ParserConfigurationException;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.Inet6Address;
import java.net.InetAddress;
import java.net.URI;
import java.net.UnknownHostException;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * RSS/Atom 订阅读取插件：抓取订阅源并归一化为结构化条目。
 * <p>
 * 仅依赖 JDK；XML 解析关闭 DTD 与外部实体，URL 做内网地址拦截。
 */
public class FetchFeedTool implements PluginTool {

    private static final String USER_AGENT = "XJ-Rule-RssPlugin/1.0";
    private static final int MAX_BODY_BYTES = 5 * 1024 * 1024;
    private static final int ERROR_BODY_BYTES = 4096;
    private static final int MAX_ITEMS_PARSED = 200;
    private static final ZoneId DEFAULT_ZONE = ZoneId.of("Asia/Shanghai");

    /** worker 常驻后复用同一个 client，连接池与 TLS 会话才能跨调用生效 */
    private static final HttpClient HTTP = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(8))
            .followRedirects(HttpClient.Redirect.NORMAL)
            .build();

    private static final Pattern ENTITY = Pattern.compile("&(#[xX]?[0-9a-fA-F]+|[a-zA-Z][a-zA-Z0-9]*);");
    private static final Pattern URL_LIKE = Pattern.compile("^https?://\\S+$");

    private static final Map<String, String> NAMED_ENTITIES = Map.ofEntries(
            Map.entry("amp", "&"), Map.entry("lt", "<"), Map.entry("gt", ">"),
            Map.entry("quot", "\""), Map.entry("apos", "'"), Map.entry("nbsp", " "),
            Map.entry("mdash", "—"), Map.entry("ndash", "–"), Map.entry("hellip", "…"),
            Map.entry("ldquo", "\u201C"), Map.entry("rdquo", "\u201D"),
            Map.entry("lsquo", "\u2018"), Map.entry("rsquo", "\u2019"),
            Map.entry("middot", "·"), Map.entry("bull", "•"), Map.entry("copy", "©"),
            Map.entry("reg", "®"), Map.entry("trade", "™"), Map.entry("times", "×"),
            Map.entry("divide", "÷"), Map.entry("laquo", "«"), Map.entry("raquo", "»"),
            Map.entry("deg", "°"), Map.entry("euro", "€"), Map.entry("pound", "£"),
            Map.entry("yen", "¥"), Map.entry("sect", "§"), Map.entry("para", "¶"),
            Map.entry("plusmn", "±"), Map.entry("frac12", "½"), Map.entry("emsp", " "),
            Map.entry("ensp", " "), Map.entry("thinsp", " "));

    private static final List<DateTimeFormatter> OFFSET_FORMATS = List.of(
            DateTimeFormatter.RFC_1123_DATE_TIME,
            DateTimeFormatter.ISO_OFFSET_DATE_TIME,
            DateTimeFormatter.ISO_ZONED_DATE_TIME);

    private static final List<DateTimeFormatter> LOCAL_DATE_TIME_FORMATS = List.of(
            DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss Z", Locale.ENGLISH),
            DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ssZ", Locale.ENGLISH),
            DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss", Locale.ENGLISH),
            DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss", Locale.ENGLISH));

    private static final List<DateTimeFormatter> LOCAL_DATE_FORMATS = List.of(
            DateTimeFormatter.ofPattern("yyyy-MM-dd", Locale.ENGLISH));

    @Override
    public Object execute(Map<String, Object> args) throws Exception {
        String rawUrl = text(args.get("url"));
        if (rawUrl == null) {
            throw new IllegalArgumentException("url 不能为空，请传入 RSS/Atom 订阅源地址");
        }
        URI uri = validateUrl(rawUrl);
        int limit = clamp(intValue(args.get("limit"), 10), 1, 50);
        boolean includeContent = booleanValue(args.get("include_content"));
        Integer sinceHours = nullableInt(args.get("since_hours"), 1, 24 * 30);

        byte[] body = fetch(uri);
        Document document = parse(body);
        Feed feed = extract(document, includeContent);

        List<Map<String, Object>> items = feed.items;
        if (sinceHours != null) {
            Instant since = Instant.now().minus(Duration.ofHours(sinceHours));
            items = items.stream()
                    .filter(item -> keptBySince(item, since))
                    .toList();
        }
        List<Map<String, Object>> limited = items.size() > limit ? items.subList(0, limit) : items;

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("success", true);
        result.put("feed", feed.toMeta());
        result.put("totalItems", feed.items.size());
        result.put("count", limited.size());
        result.put("items", limited);
        result.put("source", uri.toString());
        result.put("fetchedAt", Instant.now().toString());
        return result;
    }

    // ------------------------------------------------------------------ HTTP

    private URI validateUrl(String rawUrl) {
        URI uri;
        try {
            uri = URI.create(rawUrl.trim());
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("url 格式无效：" + rawUrl);
        }
        String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(Locale.ROOT);
        if (!scheme.equals("http") && !scheme.equals("https")) {
            throw new IllegalArgumentException("仅支持 http/https 订阅源地址");
        }
        if (uri.getHost() == null || uri.getHost().isBlank()) {
            throw new IllegalArgumentException("url 缺少主机名：" + rawUrl);
        }
        assertPublicHost(uri.getHost());
        return uri;
    }

    /** 订阅源 URL 通常由模型或用户给出，拦掉指向本机/内网的地址，避免被当成 SSRF 跳板 */
    private void assertPublicHost(String host) {
        InetAddress[] addresses;
        try {
            addresses = InetAddress.getAllByName(host);
        } catch (UnknownHostException e) {
            throw new IllegalArgumentException("无法解析域名：" + host);
        }
        for (InetAddress address : addresses) {
            if (!isPublicAddress(address)) {
                throw new IllegalArgumentException("出于安全考虑，拒绝访问内网/本机地址：" + host);
            }
        }
    }

    private boolean isPublicAddress(InetAddress address) {
        if (address.isAnyLocalAddress() || address.isLoopbackAddress()
                || address.isLinkLocalAddress() || address.isSiteLocalAddress()
                || address.isMulticastAddress()) {
            return false;
        }
        byte[] bytes = address.getAddress();
        if (address instanceof Inet6Address) {
            // fc00::/7 IPv6 唯一本地地址
            return (bytes[0] & 0xFE) != 0xFC;
        }
        int first = bytes[0] & 0xFF;
        int second = bytes[1] & 0xFF;
        if (first == 0) {
            return false;
        }
        // 100.64.0.0/10 运营商级 NAT
        return !(first == 100 && second >= 64 && second <= 127);
    }

    private byte[] fetch(URI uri) throws IOException, InterruptedException {
        HttpRequest request = HttpRequest.newBuilder(uri)
                .timeout(Duration.ofSeconds(15))
                .header("User-Agent", USER_AGENT)
                .header("Accept", "application/rss+xml, application/atom+xml, application/rdf+xml, "
                        + "application/xml;q=0.9, text/xml;q=0.9, */*;q=0.5")
                .GET()
                .build();
        HttpResponse<InputStream> response = HTTP.send(request, HttpResponse.BodyHandlers.ofInputStream());
        try (InputStream in = response.body()) {
            int status = response.statusCode();
            byte[] body = readBounded(in, status >= 200 && status < 300 ? MAX_BODY_BYTES : ERROR_BODY_BYTES);
            if (status < 200 || status >= 300) {
                throw new IOException("订阅源返回 HTTP " + status + "：" + preview(body));
            }
            return body;
        }
    }

    private byte[] readBounded(InputStream in, int limit) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buffer = new byte[8192];
        int total = 0;
        int len;
        while ((len = in.read(buffer)) != -1) {
            total += len;
            if (total > limit) {
                throw new IOException("订阅源内容超过上限 " + (limit / 1024 / 1024) + "MB，已中止读取");
            }
            out.write(buffer, 0, len);
        }
        return out.toByteArray();
    }

    // ------------------------------------------------------------------- XML

    private Document parse(byte[] body) throws IOException {
        try {
            DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
            factory.setNamespaceAware(true);
            factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
            factory.setFeature("http://xml.org/sax/features/external-general-entities", false);
            factory.setFeature("http://xml.org/sax/features/external-parameter-entities", false);
            factory.setFeature("http://apache.org/xml/features/nonvalidating/load-external-dtd", false);
            factory.setXIncludeAware(false);
            factory.setExpandEntityReferences(false);
            DocumentBuilder builder = factory.newDocumentBuilder();
            builder.setErrorHandler(new DefaultHandler());
            return builder.parse(new ByteArrayInputStream(body));
        } catch (ParserConfigurationException e) {
            throw new IOException("XML 解析器初始化失败：" + e.getMessage());
        } catch (SAXException e) {
            throw new IOException("返回内容不是合法的 RSS/Atom 订阅源：" + e.getMessage()
                    + "；开头片段：" + preview(body));
        }
    }

    private Feed extract(Document document, boolean includeContent) {
        Element root = document.getDocumentElement();
        String rootName = localName(root);
        Feed feed = new Feed();

        if ("feed".equalsIgnoreCase(rootName)) {
            feed.type = "atom";
            readAtomFeed(root, feed, includeContent);
        } else if ("rss".equalsIgnoreCase(rootName)) {
            feed.type = "rss";
            Element channel = firstChild(root, "channel");
            if (channel == null) {
                throw new IllegalArgumentException("RSS 订阅源缺少 <channel> 节点");
            }
            readRssChannel(channel, feed, includeContent);
        } else if ("rdf".equalsIgnoreCase(rootName)) {
            feed.type = "rdf";
            readRssChannel(firstChild(root, "channel"), feed, includeContent);
            for (Element item : children(root, "item")) {
                feed.items.add(readRssItem(item, includeContent));
            }
        } else {
            throw new IllegalArgumentException("不支持的订阅源格式：<" + rootName
                    + ">，仅支持 RSS 2.0 / Atom / RSS 1.0 (RDF)");
        }
        return feed;
    }

    private void readRssChannel(Element channel, Feed feed, boolean includeContent) {
        if (channel == null) {
            throw new IllegalArgumentException("订阅源缺少 <channel> 节点");
        }
        feed.title = cleanText(directText(channel, "title"), 300);
        feed.link = directText(channel, "link");
        feed.description = cleanBlock(directText(channel, "description"), 400);
        feed.language = directText(channel, "language");
        feed.updatedRaw = firstNonBlank(directText(channel, "lastBuildDate"), directText(channel, "pubDate"));
        feed.generator = directText(channel, "generator");
        for (Element item : children(channel, "item")) {
            feed.items.add(readRssItem(item, includeContent));
        }
    }

    private void readAtomFeed(Element root, Feed feed, boolean includeContent) {
        feed.title = cleanText(directText(root, "title"), 300);
        feed.link = firstNonBlank(atomLink(root), directText(root, "id"));
        feed.description = cleanBlock(firstNonBlank(directText(root, "subtitle"), directText(root, "tagline")), 400);
        feed.language = attr(root, "lang");
        feed.updatedRaw = firstNonBlank(directText(root, "updated"), directText(root, "modified"));
        feed.generator = directText(root, "generator");
        for (Element entry : children(root, "entry")) {
            feed.items.add(readAtomEntry(entry, includeContent));
        }
    }

    private Map<String, Object> readRssItem(Element item, boolean includeContent) {
        Map<String, Object> result = new LinkedHashMap<>();
        String link = directText(item, "link");
        String guid = directText(item, "guid");
        if (isBlank(link) && guid != null && URL_LIKE.matcher(guid.trim()).matches()) {
            link = guid.trim();
        }
        String description = directText(item, "description");
        String encoded = directText(item, "encoded");
        String publishedRaw = firstNonBlank(directText(item, "pubDate"), directText(item, "date"));

        put(result, "title", cleanText(directText(item, "title"), 300));
        put(result, "link", link);
        put(result, "publishedAt", toIso(publishedRaw));
        put(result, "publishedRaw", publishedRaw);
        put(result, "author", cleanText(firstNonBlank(directText(item, "creator"), directText(item, "author")), 120));
        put(result, "categories", categories(item));
        put(result, "summary", cleanBlock(description, 600));
        if (includeContent) {
            put(result, "content", cleanBlock(firstNonBlank(encoded, description), 4000));
        }
        Element enclosure = firstChild(item, "enclosure");
        if (enclosure != null) {
            put(result, "enclosureUrl", attr(enclosure, "url"));
        }
        return result;
    }

    private Map<String, Object> readAtomEntry(Element entry, boolean includeContent) {
        Map<String, Object> result = new LinkedHashMap<>();
        String publishedRaw = firstNonBlank(directText(entry, "published"),
                directText(entry, "updated"), directText(entry, "issued"), directText(entry, "modified"));
        Element author = firstChild(entry, "author");
        String authorName = author == null ? null : firstNonBlank(directText(author, "name"), textOf(author));

        put(result, "title", cleanText(directText(entry, "title"), 300));
        put(result, "link", firstNonBlank(atomLink(entry), directText(entry, "id")));
        put(result, "publishedAt", toIso(publishedRaw));
        put(result, "publishedRaw", publishedRaw);
        put(result, "author", cleanText(authorName, 120));
        put(result, "categories", atomCategories(entry));
        put(result, "summary", cleanBlock(firstNonBlank(directText(entry, "summary"), directText(entry, "content")), 600));
        if (includeContent) {
            put(result, "content", cleanBlock(firstNonBlank(directText(entry, "content"), directText(entry, "summary")), 4000));
        }
        return result;
    }

    // -------------------------------------------------------------- DOM 工具

    private static String atomLink(Element parent) {
        String fallback = null;
        for (Element link : children(parent, "link")) {
            String href = attr(link, "href");
            if (href == null) {
                continue;
            }
            String rel = attr(link, "rel");
            if (rel == null || rel.isBlank() || "alternate".equalsIgnoreCase(rel)) {
                return href;
            }
            if (fallback == null) {
                fallback = href;
            }
        }
        return fallback;
    }

    private static List<String> categories(Element item) {
        Set<String> values = new LinkedHashSet<>();
        for (Element category : children(item, "category")) {
            String value = cleanText(textOf(category), 60);
            if (value != null) {
                values.add(value);
            }
        }
        return new ArrayList<>(values);
    }

    private static List<String> atomCategories(Element entry) {
        Set<String> values = new LinkedHashSet<>();
        for (Element category : children(entry, "category")) {
            String value = attr(category, "term");
            if (value == null) {
                value = attr(category, "label");
            }
            if (value != null && !value.isBlank()) {
                values.add(value.trim());
            }
        }
        return new ArrayList<>(values);
    }

    private static String directText(Element parent, String name) {
        Element child = firstChild(parent, name);
        return child == null ? null : textOf(child);
    }

    private static Element firstChild(Element parent, String name) {
        if (parent == null) {
            return null;
        }
        for (Element child : children(parent, name)) {
            return child;
        }
        return null;
    }

    private static List<Element> children(Element parent, String name) {
        List<Element> result = new ArrayList<>();
        if (parent == null) {
            return result;
        }
        NodeList nodes = parent.getChildNodes();
        for (int i = 0; i < nodes.getLength(); i++) {
            Node node = nodes.item(i);
            if (node.getNodeType() == Node.ELEMENT_NODE && name.equals(localName(node))) {
                result.add((Element) node);
            }
        }
        return result;
    }

    private static String localName(Node node) {
        String local = node.getLocalName();
        if (local != null) {
            return local;
        }
        String name = node.getNodeName();
        int colon = name.indexOf(':');
        return colon >= 0 ? name.substring(colon + 1) : name;
    }

    private static String textOf(Node node) {
        if (node == null) {
            return null;
        }
        String value = node.getTextContent();
        if (value == null) {
            return null;
        }
        value = value.trim();
        return value.isEmpty() ? null : value;
    }

    private static String attr(Element element, String name) {
        if (element == null) {
            return null;
        }
        String value = element.getAttribute(name);
        if (value == null || value.isBlank()) {
            value = element.getAttribute("xml:" + name);
        }
        return value == null || value.isBlank() ? null : value.trim();
    }

    // ------------------------------------------------------------ 文本/时间

    /** 单行文本：去标签、解实体、压缩空白（标题、作者等） */
    private static String cleanText(String value, int maxChars) {
        if (value == null) {
            return null;
        }
        String text = stripTags(value).replaceAll("[^\\S\\n]+", " ").replaceAll("\\s*\\n\\s*", " ");
        return truncate(text.trim(), maxChars);
    }

    /** 段落文本：保留换行，适合摘要与正文 */
    private static String cleanBlock(String value, int maxChars) {
        if (value == null) {
            return null;
        }
        String text = value
                .replaceAll("(?is)<(script|style)[^>]*>.*?</\\1>", " ")
                .replaceAll("(?i)<br\\s*/?>", "\n")
                .replaceAll("(?i)</(p|div|li|h[1-6]|tr|blockquote|section|article)>", "\n")
                .replaceAll("(?s)<[^>]*>", " ");
        text = decodeEntities(text);
        text = text.replaceAll("[^\\S\\n]+", " ").replaceAll(" ?\\n ?", "\n").replaceAll("\\n{3,}", "\n\n");
        return truncate(text.trim(), maxChars);
    }

    private static String stripTags(String value) {
        return decodeEntities(value.replaceAll("(?s)<[^>]*>", ""));
    }

    private static String decodeEntities(String value) {
        Matcher matcher = ENTITY.matcher(value);
        StringBuilder result = new StringBuilder();
        int last = 0;
        while (matcher.find()) {
            result.append(value, last, matcher.start());
            String token = matcher.group(1);
            String replacement = null;
            if (token.startsWith("#")) {
                try {
                    int codePoint = token.startsWith("#x") || token.startsWith("#X")
                            ? Integer.parseInt(token.substring(2), 16)
                            : Integer.parseInt(token.substring(1));
                    if (Character.isValidCodePoint(codePoint)) {
                        replacement = new String(Character.toChars(codePoint));
                    }
                } catch (NumberFormatException ignored) {
                    replacement = null;
                }
            } else {
                replacement = NAMED_ENTITIES.get(token.toLowerCase(Locale.ROOT));
            }
            result.append(replacement != null ? replacement : matcher.group(0));
            last = matcher.end();
        }
        result.append(value.substring(last));
        return result.toString();
    }

    private static String toIso(String raw) {
        if (raw == null) {
            return null;
        }
        String value = raw.trim();
        try {
            return Instant.parse(value).toString();
        } catch (Exception ignored) {
            // 继续尝试带偏移量的格式
        }
        for (DateTimeFormatter formatter : OFFSET_FORMATS) {
            try {
                return OffsetDateTime.parse(value, formatter).toInstant().toString();
            } catch (Exception ignored) {
                // 尝试下一个格式
            }
        }
        for (DateTimeFormatter formatter : LOCAL_DATE_TIME_FORMATS) {
            try {
                return LocalDateTime.parse(value, formatter).atZone(DEFAULT_ZONE).toInstant().toString();
            } catch (Exception ignored) {
                // 尝试下一个格式
            }
        }
        for (DateTimeFormatter formatter : LOCAL_DATE_FORMATS) {
            try {
                return LocalDate.parse(value, formatter).atStartOfDay(DEFAULT_ZONE).toInstant().toString();
            } catch (Exception ignored) {
                // 尝试下一个格式
            }
        }
        try {
            return ZonedDateTime.parse(value).toInstant().toString();
        } catch (Exception ignored) {
            return null;
        }
    }

    private static boolean keptBySince(Map<String, Object> item, Instant since) {
        Object publishedAt = item.get("publishedAt");
        if (!(publishedAt instanceof String iso)) {
            return true;
        }
        try {
            return !Instant.parse(iso).isBefore(since);
        } catch (Exception e) {
            return true;
        }
    }

    // ---------------------------------------------------------------- 小工具

    private static void put(Map<String, Object> target, String key, Object value) {
        if (value == null) {
            return;
        }
        if (value instanceof String text && text.isBlank()) {
            return;
        }
        target.put(key, value);
    }

    private static String firstNonBlank(String... values) {
        for (String value : values) {
            if (value != null && !value.isBlank()) {
                return value;
            }
        }
        return null;
    }

    private static String truncate(String value, int maxChars) {
        if (value == null || maxChars <= 0 || value.length() <= maxChars) {
            return value;
        }
        return value.substring(0, maxChars).trim() + "…";
    }

    private static String preview(byte[] body) {
        String text = new String(body, 0, Math.min(body.length, 160), StandardCharsets.UTF_8);
        return text.replaceAll("\\s+", " ").trim();
    }

    private static String text(Object value) {
        if (value == null) {
            return null;
        }
        String result = String.valueOf(value).trim();
        return result.isEmpty() ? null : result;
    }

    private static boolean isBlank(String value) {
        return value == null || value.isBlank();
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

    private static Integer nullableInt(Object value, int min, int max) {
        if (value == null) {
            return null;
        }
        int parsed = intValue(value, -1);
        if (parsed < 0) {
            throw new IllegalArgumentException("since_hours 必须是正整数（" + min + "-" + max + "）");
        }
        return clamp(parsed, min, max);
    }

    private static boolean booleanValue(Object value) {
        if (value instanceof Boolean bool) {
            return bool;
        }
        return value != null && Boolean.parseBoolean(String.valueOf(value));
    }

    private static int clamp(int value, int min, int max) {
        return Math.max(min, Math.min(max, value));
    }

    private static final class Feed {
        private String type;
        private String title;
        private String link;
        private String description;
        private String language;
        private String updatedRaw;
        private String generator;
        private final List<Map<String, Object>> items = new ArrayList<>();

        private Map<String, Object> toMeta() {
            Map<String, Object> meta = new LinkedHashMap<>();
            put(meta, "type", type);
            put(meta, "title", title);
            put(meta, "link", link);
            put(meta, "description", description);
            put(meta, "language", language);
            put(meta, "updatedAt", toIso(updatedRaw));
            put(meta, "updatedRaw", updatedRaw);
            put(meta, "generator", generator);
            return meta;
        }
    }
}
