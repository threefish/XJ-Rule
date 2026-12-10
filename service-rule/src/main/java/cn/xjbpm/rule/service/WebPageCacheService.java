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

package cn.xjbpm.rule.service;

import cn.xjbpm.rule.common.utils.LogMaskUtils;
import cn.xjbpm.rule.properties.RuleProperties;
import cn.xjbpm.rule.properties.RuleServiceProperties;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import jakarta.annotation.PostConstruct;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.security.MessageDigest;
import java.time.Duration;
import java.time.Instant;
import java.time.YearMonth;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * 网页缓存服务
 * <p>
 * fetch_url 抓取的网页（Markdown 化后）落盘缓存，用于：
 * 1. 去重：TTL 内重复抓取同一 URL 直接读缓存，不发起 HTTP 请求；
 * 2. 上下文瘦身：全文只存磁盘，工具返回元数据 + 大纲 + 开头片段，
 *    Agent 需要细节时通过 read_cached_page 按 cacheId 分页读取。
 * <p>
 * 存储布局：{rule.attachmentPath}/webcache/{yyyy-MM}/{cacheId}.md
 * 文件格式：YAML frontmatter（url/title/fetchedAt/statusCode/contentType/contentLength）+ 正文。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class WebPageCacheService {

    private static final String CACHE_DIR_NAME = "webcache";
    private static final String FRONTMATTER_DELIM = "---";
    private static final int CACHE_ID_LENGTH = 16;

    private final RuleProperties ruleProperties;

    private final RuleServiceProperties ruleServiceProperties;

    /**
     * cacheId -> 缓存条目 的内存索引，启动时从磁盘扫描重建
     */
    private final Map<String, CacheEntry> index = new ConcurrentHashMap<>();

    public record CacheEntry(String cacheId, Path path, String url, String title, String owner,
                             Instant fetchedAt, int statusCode, String contentType, int contentLength) {
    }

    @PostConstruct
    public void init() {
        try {
            Files.createDirectories(cacheRoot());
            rebuildIndex();
            log.info("网页缓存初始化完成: dir={}, entries={}", cacheRoot(), index.size());
        } catch (Exception e) {
            log.error("网页缓存初始化失败", e);
        }
    }

    public Path cacheRoot() {
        return Paths.get(ruleProperties.getAttachmentPath(), CACHE_DIR_NAME);
    }

    /**
     * 计算 cacheId：URL + 归属用户 + 影响内容的请求头摘要，保证不同用户互不命中
     */
    public String cacheIdFor(String url, String owner, Map<String, String> contentHeaders) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            String headerKey = contentHeaders == null ? "" : contentHeaders.entrySet().stream()
                    .filter(entry -> entry.getKey() != null && entry.getValue() != null)
                    .map(entry -> entry.getKey().toLowerCase(Locale.ROOT) + "=" + entry.getValue())
                    .sorted()
                    .collect(Collectors.joining("&"));
            String key = normalizeOwner(owner) + "\n" + normalizeUrl(url) + "\n" + headerKey;
            byte[] hash = digest.digest(key.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(hash).substring(0, CACHE_ID_LENGTH);
        } catch (Exception e) {
            throw new IllegalStateException("计算 cacheId 失败: " + url, e);
        }
    }

    /**
     * 查找 TTL 内未过期的缓存条目，未命中返回 null
     */
    public CacheEntry findFresh(String cacheId) {
        CacheEntry entry = index.get(cacheId);
        if (entry == null || !Files.isRegularFile(entry.path())) {
            if (entry != null) {
                index.remove(cacheId);
            }
            return null;
        }
        Duration ttl = Duration.ofHours(Math.max(1, ruleServiceProperties.getWebCacheTtlHours()));
        if (Instant.now().isAfter(entry.fetchedAt().plus(ttl))) {
            return null;
        }
        return entry;
    }

    /**
     * 按 cacheId 查找条目（不校验 TTL，供 read_cached_page 使用）。
     * 只有抓取者本人能读取，避免跨用户读取缓存内容。
     */
    public CacheEntry find(String cacheId, String owner) {
        CacheEntry entry = index.get(cacheId);
        if (entry == null) {
            return null;
        }
        if (!Files.isRegularFile(entry.path())) {
            index.remove(cacheId);
            return null;
        }
        return normalizeOwner(owner).equals(entry.owner()) ? entry : null;
    }

    /**
     * 写入缓存文件并登记索引，返回缓存条目
     */
    public CacheEntry save(String url, String owner, Map<String, String> contentHeaders,
                           String title, int statusCode, String contentType, String content) {
        String cacheId = cacheIdFor(url, owner, contentHeaders);
        String ownerValue = normalizeOwner(owner);
        Instant now = Instant.now();
        YearMonth ym = YearMonth.from(now.atZone(ZoneOffset.UTC));
        Path dir = cacheRoot().resolve(ym.toString());
        Path file = dir.resolve(cacheId + ".md");
        try {
            Files.createDirectories(dir);
            String frontmatter = FRONTMATTER_DELIM + "\n"
                    + "url: " + escapeMeta(url) + "\n"
                    + "title: " + escapeMeta(title) + "\n"
                    + "owner: " + escapeMeta(ownerValue) + "\n"
                    + "fetchedAt: " + DateTimeFormatter.ISO_INSTANT.format(now) + "\n"
                    + "statusCode: " + statusCode + "\n"
                    + "contentType: " + escapeMeta(contentType) + "\n"
                    + "contentLength: " + content.length() + "\n"
                    + FRONTMATTER_DELIM + "\n\n";
            Files.writeString(file, frontmatter + content, StandardCharsets.UTF_8);
        } catch (IOException e) {
            log.error("写入网页缓存失败: url={}, file={}", LogMaskUtils.maskUrl(url), file, e);
            return null;
        }
        CacheEntry entry = new CacheEntry(cacheId, file, url, title, ownerValue, now, statusCode, contentType, content.length());
        index.put(cacheId, entry);
        log.info("网页缓存已写入: cacheId={}, owner={}, url={}, length={}", cacheId, ownerValue, LogMaskUtils.maskUrl(url), content.length());
        return entry;
    }

    /**
     * 读取缓存正文（剥离 frontmatter）。文件不存在返回 null
     */
    public String readContent(CacheEntry entry) {
        try {
            String raw = Files.readString(entry.path(), StandardCharsets.UTF_8);
            return stripFrontmatter(raw);
        } catch (IOException e) {
            log.error("读取网页缓存失败: {}", entry.path(), e);
            return null;
        }
    }

    /**
     * 每日清理：删除超过保留天数的缓存文件；总容量超限时按最旧优先删除
     */
    @Scheduled(cron = "${service.web-cache-clean-cron:0 20 3 * * ?}")
    public void cleanup() {
        try {
            Instant cutoff = Instant.now().minus(Duration.ofDays(Math.max(1, ruleServiceProperties.getWebCacheRetentionDays())));
            List<Path> files = listCacheFiles();
            int expired = 0;
            for (Path file : files) {
                try {
                    if (Files.getLastModifiedTime(file).toInstant().isBefore(cutoff)) {
                        Files.delete(file);
                        expired++;
                    }
                } catch (IOException e) {
                    log.warn("清理网页缓存文件失败: {}", file, e);
                }
            }
            rebuildIndex();

            long maxBytes = (long) Math.max(1, ruleServiceProperties.getWebCacheMaxSizeMb()) * 1024 * 1024;
            List<Path> remaining = listCacheFiles();
            long total = 0;
            for (Path file : remaining) {
                total += Files.size(file);
            }
            if (total > maxBytes) {
                remaining.sort(Comparator.comparingLong(f -> {
                    try {
                        return Files.getLastModifiedTime(f).toMillis();
                    } catch (IOException e) {
                        return Long.MAX_VALUE;
                    }
                }));
                for (Path file : remaining) {
                    if (total <= maxBytes) break;
                    long size = Files.size(file);
                    Files.delete(file);
                    total -= size;
                }
                rebuildIndex();
                log.info("网页缓存容量超限，已清理最旧文件: dir={}", cacheRoot());
            }
            if (expired > 0) {
                log.info("网页缓存定时清理完成: expired={}, remaining={}", expired, index.size());
            }
        } catch (Exception e) {
            log.error("网页缓存定时清理异常", e);
        }
    }

    private List<Path> listCacheFiles() throws IOException {
        Path root = cacheRoot();
        if (!Files.isDirectory(root)) {
            return List.of();
        }
        try (Stream<Path> stream = Files.walk(root)) {
            return stream.filter(Files::isRegularFile)
                    .filter(p -> p.getFileName().toString().endsWith(".md"))
                    .toList();
        }
    }

    private void rebuildIndex() {
        index.clear();
        List<Path> files;
        try {
            files = listCacheFiles();
        } catch (IOException e) {
            log.error("扫描网页缓存目录失败", e);
            return;
        }
        for (Path file : files) {
            String fileName = file.getFileName().toString();
            String cacheId = fileName.substring(0, fileName.length() - ".md".length());
            try {
                String head = readHead(file, 4096);
                Map<String, String> meta = parseFrontmatter(head);
                Instant fetchedAt = parseInstant(meta.get("fetchedAt"));
                if (fetchedAt == null) {
                    fetchedAt = Files.getLastModifiedTime(file).toInstant();
                }
                int contentLength = parseInt(meta.get("contentLength"), (int) Files.size(file));
                index.put(cacheId, new CacheEntry(cacheId, file,
                        meta.getOrDefault("url", ""),
                        meta.getOrDefault("title", ""),
                        meta.getOrDefault("owner", ""),
                        fetchedAt,
                        parseInt(meta.get("statusCode"), 200),
                        meta.getOrDefault("contentType", ""),
                        contentLength));
            } catch (Exception e) {
                log.warn("解析网页缓存文件失败，跳过: {}", file, e);
            }
        }
    }

    private String readHead(Path file, int maxBytes) throws IOException {
        byte[] bytes = Files.readAllBytes(file);
        int len = Math.min(bytes.length, maxBytes);
        return new String(bytes, 0, len, StandardCharsets.UTF_8);
    }

    /**
     * 解析 YAML frontmatter 为简单键值对（仅支持本项目写入的扁平结构）
     */
    static Map<String, String> parseFrontmatter(String raw) {
        Map<String, String> meta = new java.util.LinkedHashMap<>();
        if (raw == null) return meta;
        String[] lines = raw.split("\n");
        if (lines.length == 0 || !FRONTMATTER_DELIM.equals(lines[0].strip())) {
            return meta;
        }
        for (int i = 1; i < lines.length; i++) {
            String line = lines[i].strip();
            if (FRONTMATTER_DELIM.equals(line)) {
                break;
            }
            int colon = line.indexOf(':');
            if (colon > 0) {
                meta.put(line.substring(0, colon).strip(), unescapeMeta(line.substring(colon + 1).strip()));
            }
        }
        return meta;
    }

    static String stripFrontmatter(String raw) {
        if (raw == null) return "";
        if (!raw.startsWith(FRONTMATTER_DELIM)) {
            return raw;
        }
        int end = raw.indexOf("\n" + FRONTMATTER_DELIM, FRONTMATTER_DELIM.length());
        if (end < 0) {
            return raw;
        }
        int bodyStart = raw.indexOf('\n', end + 1);
        return bodyStart < 0 ? "" : raw.substring(bodyStart + 1).stripLeading();
    }

    /**
     * 提取 Markdown 大纲（h1~h3 标题行），供工具返回给 Agent 定位内容
     */
    public static List<String> extractOutline(String markdown, int maxItems) {
        List<String> outline = new ArrayList<>();
        if (markdown == null) return outline;
        boolean inCodeBlock = false;
        for (String line : markdown.split("\n")) {
            String stripped = line.stripLeading();
            if (stripped.startsWith("```")) {
                inCodeBlock = !inCodeBlock;
                continue;
            }
            if (inCodeBlock) continue;
            if (stripped.startsWith("#") && !stripped.startsWith("####")) {
                outline.add(stripped);
                if (outline.size() >= maxItems) break;
            }
        }
        return outline;
    }

    private static String normalizeUrl(String url) {
        String u = url == null ? "" : url.strip();
        int frag = u.indexOf('#');
        if (frag >= 0) {
            u = u.substring(0, frag);
        }
        return u;
    }

    private static String normalizeOwner(String owner) {
        return owner == null || owner.isBlank() ? "anonymous" : owner.strip();
    }

    private static String escapeMeta(String value) {
        if (value == null) return "";
        return value.replace("\r", " ").replace("\n", " ").replace("\"", "\\\"");
    }

    private static String unescapeMeta(String value) {
        if (value == null) return "";
        String v = value.strip();
        if (v.length() >= 2 && v.startsWith("\"") && v.endsWith("\"")) {
            v = v.substring(1, v.length() - 1);
        }
        return v.replace("\\\"", "\"");
    }

    private static Instant parseInstant(String value) {
        if (value == null || value.isBlank()) return null;
        try {
            return Instant.parse(value);
        } catch (Exception e) {
            return null;
        }
    }

    private static int parseInt(String value, int defaultValue) {
        if (value == null || value.isBlank()) return defaultValue;
        try {
            return Integer.parseInt(value.strip());
        } catch (NumberFormatException e) {
            return defaultValue;
        }
    }
}
