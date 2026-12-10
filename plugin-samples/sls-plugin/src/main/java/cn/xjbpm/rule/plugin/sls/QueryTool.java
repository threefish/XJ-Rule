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

package cn.xjbpm.rule.plugin.sls;

import cn.xjbpm.rule.plugin.api.PluginTool;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Comparator;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import java.util.zip.GZIPInputStream;
import java.util.zip.InflaterInputStream;

/**
 * 阿里云日志服务（SLS）只读查询工具。
 * <p>
 * 认证使用 Signature V1（HMAC-SHA1），不依赖阿里云 SDK；查询结果超过阈值时落盘，
 * 通过 log_search / log_page 分段读取。
 */
public class QueryTool implements PluginTool {

    private static final char[] HEX = "0123456789abcdef".toCharArray();
    private static final char[] HEX_UPPER = "0123456789ABCDEF".toCharArray();

    private static final int MAX_PAGE_LINES = 100;
    private static final int MAX_PAGES = 5;
    private static final int MAX_OFFSET = 10000;
    private static final int MAX_RESPONSE_BYTES = 4 * 1024 * 1024;
    private static final int MAX_RAW_BYTES = 8 * 1024 * 1024;
    private static final int LOG_CHARS = 16000;
    private static final int MAX_HISTOGRAM_BUCKETS = 200;

    private static final Pattern INSTANCE_NAME = Pattern.compile("^[A-Za-z0-9_-]{1,32}$");
    private static final Pattern ENDPOINT = Pattern.compile(
            "^[a-z0-9]([a-z0-9-]{0,61}[a-z0-9])?(\\.[a-z0-9]([a-z0-9-]{0,61}[a-z0-9])?)+$");
    private static final Pattern TEST_ENDPOINT = Pattern.compile("^http://(127\\.0\\.0\\.1|localhost):\\d{2,5}$");
    private static final Pattern PROJECT = Pattern.compile("^[A-Za-z0-9][A-Za-z0-9_-]{0,127}$");
    private static final Pattern LOGSTORE = Pattern.compile("^[A-Za-z0-9][A-Za-z0-9_-]{0,62}$");
    private static final Pattern LOG_ID = Pattern.compile("^[0-9a-f]{32}$");
    private static final Pattern RELATIVE_TIME = Pattern.compile("^(\\d{1,5})([smhd])$");
    private static final Pattern HTML_TITLE = Pattern.compile("(?is)<title[^>]*>(.*?)</title>");

    private static final DateTimeFormatter HTTP_DATE = DateTimeFormatter
            .ofPattern("EEE, dd MMM yyyy HH:mm:ss 'GMT'", Locale.US)
            .withZone(ZoneOffset.UTC);

    private static final String ACTIONS = "projects/logstores/logstore_detail/search/histogram/"
            + "saved_searches/run_saved_search/log_search/log_page";

    private Map<String, Instance> instances = new LinkedHashMap<>();
    private String defaultInstance;
    private int requestTimeoutSeconds = 10;
    private int maxRangeHours = 24;
    private int inlineMaxLines = 50;
    private int inlineMaxChars = 20000;
    private boolean allowTestEndpoint;
    private boolean debug;
    private String configError;
    private LogStore logStore = new LogStore(null);

    @Override
    public void configure(Map<String, Object> config) {
        Map<String, Object> values = config == null ? Map.of() : config;
        this.defaultInstance = text(values.get("defaultInstance"));
        this.requestTimeoutSeconds = clamp(intValue(values.get("requestTimeoutSeconds"), 10), 3, 20);
        this.maxRangeHours = clamp(intValue(values.get("maxRangeHours"), 24), 1, 168);
        this.inlineMaxLines = clamp(intValue(values.get("inlineMaxLines"), 50), 0, 200);
        this.inlineMaxChars = clamp(intValue(values.get("inlineMaxChars"), 20000), 2000, 100000);
        this.allowTestEndpoint = booleanValue(values.get("allowTestEndpoint"), false);
        this.debug = booleanValue(values.get("debug"), false);
        this.logStore = new LogStore(text(values.get("logStoreDir")));
        try {
            this.instances = parseInstances(values.get("instances"));
            if (defaultInstance != null && !instances.containsKey(defaultInstance)) {
                throw new IllegalArgumentException("默认实例 " + defaultInstance + " 不在实例表格中");
            }
            this.configError = null;
        } catch (RuntimeException e) {
            this.instances = new LinkedHashMap<>();
            this.configError = redact(e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage());
        }
    }

    @Override
    public Object execute(Map<String, Object> args) throws Exception {
        Map<String, Object> values = args == null ? Map.of() : args;
        String action = lower(text(values.get("action")));
        if (action == null) {
            throw new IllegalArgumentException("缺少 action，可选：" + ACTIONS);
        }
        if ("log_page".equals(action)) {
            return logPage(values);
        }
        if ("log_search".equals(action)) {
            return logSearch(values);
        }
        if (configError != null) {
            throw new IllegalStateException(configError);
        }
        Instance instance = requireInstance(values);
        Deadline deadline = new Deadline(20);
        Http http = new Http(instance);
        return switch (action) {
            case "projects" -> projects(http, instance, values, deadline);
            case "logstores" -> logstores(http, instance, values, deadline);
            case "logstore_detail" -> logstoreDetail(http, instance, values, deadline);
            case "search" -> search(http, instance, values, deadline);
            case "histogram" -> histogram(http, instance, values, deadline);
            case "saved_searches" -> savedSearches(http, instance, values, deadline);
            case "run_saved_search" -> runSavedSearch(http, instance, values, deadline);
            default -> throw new IllegalArgumentException("不支持的 action：" + action + "，可选：" + ACTIONS);
        };
    }

    // ---------------------------------------------------------------- actions

    private Object projects(Http http, Instance instance, Map<String, Object> args, Deadline deadline)
            throws IOException {
        int limit = clamp(intValue(args.get("limit"), 50), 1, 100);
        String keyword = lower(text(args.get("keyword")));
        Object response = http.get(null, "/", Map.of(), deadline);
        Map<String, Object> root = asMap(response);
        List<Map<String, Object>> matched = new ArrayList<>();
        for (Object raw : asList(root.get("projects"))) {
            Map<String, Object> row = asMap(raw);
            String name = text(row.get("projectName"));
            if (name == null) {
                name = text(row.get("name"));
            }
            if (name == null && raw instanceof String value) {
                name = text(value);
            }
            if (name == null) {
                continue;
            }
            if (keyword != null && !name.toLowerCase(Locale.ROOT).contains(keyword)) {
                continue;
            }
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("projectName", name);
            put(item, "projectId", text(row.get("projectId")));
            put(item, "region", text(row.get("region")));
            put(item, "status", text(row.get("status")));
            matched.add(item);
        }
        List<Map<String, Object>> items = matched.size() > limit ? matched.subList(0, limit) : matched;
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("action", "projects");
        result.put("instance", instance.name());
        result.put("count", longValue(root.get("count"), matched.size()));
        result.put("returned", items.size());
        result.put("projects", items);
        result.put("truncated", matched.size() > items.size());
        if (items.isEmpty()) {
            result.put("hint", keyword == null ? "当前账号在该地域没有可见的 Project"
                    : "没有名称包含「" + keyword + "」的 Project");
        }
        return result;
    }

    private Object logstores(Http http, Instance instance, Map<String, Object> args, Deadline deadline)
            throws IOException {
        String project = requireProject(args);
        int offset = clamp(intValue(args.get("offset"), 0), 0, 10000);
        int limit = clamp(intValue(args.get("limit"), 100), 1, 500);
        String keyword = lower(text(args.get("keyword")));
        int size = keyword == null ? limit : 500;
        Map<String, String> query = new LinkedHashMap<>();
        query.put("offset", String.valueOf(offset));
        query.put("size", String.valueOf(size));
        Object response = http.get(project, "/logstores", query, deadline);
        Map<String, Object> root = asMap(response);
        List<String> matched = new ArrayList<>();
        for (Object raw : asList(root.get("logstores"))) {
            String name = raw instanceof String value ? text(value) : text(asMap(raw).get("logstoreName"));
            if (name == null) {
                continue;
            }
            if (keyword != null && !name.toLowerCase(Locale.ROOT).contains(keyword)) {
                continue;
            }
            matched.add(name);
        }
        List<String> items = matched.size() > limit ? matched.subList(0, limit) : matched;
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("action", "logstores");
        result.put("instance", instance.name());
        result.put("project", project);
        result.put("offset", offset);
        result.put("total", longValue(root.get("total"), longValue(root.get("count"), matched.size())));
        result.put("returned", items.size());
        result.put("logstores", items);
        result.put("truncated", matched.size() > items.size());
        if (items.isEmpty()) {
            result.put("hint", keyword == null ? "该 Project 下没有 Logstore" : "没有名称包含「" + keyword + "」的 Logstore");
        }
        return result;
    }

    private Object logstoreDetail(Http http, Instance instance, Map<String, Object> args, Deadline deadline)
            throws IOException {
        String project = requireProject(args);
        String logstore = requireLogstore(args);
        Object response = http.get(project, "/logstores/" + encodeSegment(logstore), Map.of(), deadline);
        Map<String, Object> detail = asMap(response);
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("action", "logstore_detail");
        result.put("instance", instance.name());
        result.put("project", project);
        result.put("logstore", logstore);
        result.put("detail", detail);
        put(result, "ttl", value(detail, "ttl"));
        put(result, "shardCount", value(detail, "shardCount"));
        put(result, "createTime", value(detail, "createTime"));
        put(result, "lastModifyTime", value(detail, "lastModifyTime"));
        put(result, "autoSplit", value(detail, "autoSplit"));
        put(result, "maxSplitShard", value(detail, "maxSplitShard"));
        put(result, "hotTtl", value(detail, "hot_ttl") != null ? value(detail, "hot_ttl") : value(detail, "hotTtl"));
        return result;
    }

    private Object search(Http http, Instance instance, Map<String, Object> args, Deadline deadline)
            throws IOException {
        String project = requireProject(args);
        String logstore = requireLogstore(args);
        String queryText = text(args.get("query"));
        if (queryText == null) {
            throw new IllegalArgumentException("缺少 query（查询语句，查全部用 *）");
        }
        if (queryText.length() > 4096) {
            throw new IllegalArgumentException("query 超过 4096 字符，请缩短查询语句");
        }
        String topic = text(args.get("topic"));
        if (topic != null && topic.length() > 128) {
            throw new IllegalArgumentException("topic 超过 128 字符");
        }
        int limit = clamp(intValue(args.get("limit"), 100), 1, 500);
        int offset = clamp(intValue(args.get("offset"), 0), 0, 10000);
        boolean reverse = booleanValue(args.get("reverse"), true);
        TimeRange range = parseRange(args);
        boolean sql = queryText.contains("|");

        List<Map<String, Object>> logs = new ArrayList<>();
        Map<String, Object> meta = new LinkedHashMap<>();
        int pageOffset = offset;
        int page = 0;
        boolean exhausted = false;
        boolean lastPageFull = false;
        int maxPages = sql ? 1 : MAX_PAGES;
        while (page < maxPages && logs.size() < limit) {
            int line = Math.min(MAX_PAGE_LINES, limit - logs.size());
            Map<String, Object> body = new LinkedHashMap<>();
            body.put("from", range.from);
            body.put("to", range.to);
            body.put("query", queryText);
            body.put("line", line);
            body.put("offset", pageOffset);
            body.put("reverse", reverse);
            body.put("powerSql", false);
            if (topic != null) {
                body.put("topic", topic);
            }
            Object response = http.post(project, "/logstores/" + encodeSegment(logstore) + "/logs", body, deadline);
            Map<String, Object> root = asMap(response);
            meta = asMap(root.get("meta"));
            List<Object> data = asList(root.get("data"));
            for (Object raw : data) {
                logs.add(asMap(raw));
            }
            pageOffset += data.size();
            page++;
            lastPageFull = data.size() >= line;
            // meta.count 只是本次返回条数（服务端封顶 line），不能用来判断还有没有下一页
            if (data.isEmpty() || !lastPageFull) {
                exhausted = true;
                break;
            }
            if (!sql && pageOffset >= MAX_OFFSET) {
                exhausted = true;
                break;
            }
        }
        if (logs.size() > limit) {
            logs = new ArrayList<>(logs.subList(0, limit));
        }

        String progress = text(meta.get("progress"));
        boolean complete = progress == null || progress.equalsIgnoreCase("Complete");
        boolean mayHaveMore = !exhausted && lastPageFull && logs.size() >= limit;

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("action", "search");
        result.put("instance", instance.name());
        result.put("project", project);
        result.put("logstore", logstore);
        result.put("query", queryText);
        put(result, "topic", topic);
        result.put("from", range.from);
        result.put("to", range.to);
        result.put("fromIso", Instant.ofEpochSecond(range.from).toString());
        result.put("toIso", Instant.ofEpochSecond(range.to).toString());
        result.put("sql", sql);
        result.put("returned", logs.size());
        result.put("offset", offset);
        result.put("mayHaveMore", mayHaveMore);
        put(result, "progress", progress);
        result.put("complete", complete);
        put(result, "hasSql", booleanValue(meta.get("hasSQL"), sql));
        put(result, "processedRows", value(meta, "processedRows"));
        put(result, "elapsedMs", value(meta, "elapsedMillisecond"));

        String serialized = logs.isEmpty() ? "[]" : Json.stringify(logs);
        boolean inline = logs.size() <= inlineMaxLines && serialized.length() <= inlineMaxChars;
        if (inline) {
            result.put("logs", logs);
        } else {
            List<String> lines = new ArrayList<>();
            for (Map<String, Object> log : logs) {
                Map<String, Object> copy = new LinkedHashMap<>(log);
                Long epoch = asLong(copy.get("__time__"));
                if (epoch != null) {
                    copy.put("__timeIso", Instant.ofEpochSecond(epoch).toString());
                }
                lines.add(Json.stringify(copy));
            }
            Map<String, Object> extra = new LinkedHashMap<>();
            extra.put("action", "search");
            extra.put("query", queryText);
            extra.put("from", range.from);
            extra.put("to", range.to);
            extra.put("returned", logs.size());
            extra.put("mayHaveMore", mayHaveMore);
            LogStore.Written written = logStore.write("search", instance.name(), project, logstore, lines, extra);
            result.put("logId", written.logId());
            result.put("logFile", written.logId() + ".log");
            result.put("totalLines", written.totalLines());
            result.put("bytes", written.bytes());
            result.put("preview", new ArrayList<>(lines.subList(0, Math.min(5, lines.size()))));
            result.put("next", "用 action=log_page + logId 顺序读取，或 action=log_search + logId + keyword 定位异常；"
                    + "不要声称看过完整日志");
        }
        if (mayHaveMore) {
            result.put("moreHint", "结果恰好达到 limit，SLS 未给出总数；可提高 limit（最多 500）、用 offset="
                    + (offset + logs.size()) + " 继续，或缩小时间范围");
        }
        if (sql) {
            result.put("paginationHint", "SQL 查询的 line/offset 由 SLS 忽略，请用 SQL 的 LIMIT 控制行数");
        }
        if (!complete) {
            result.put("progressHint", "SLS 返回 progress=" + progress + "，结果可能不完整，可缩小时间范围后重试");
        }
        return result;
    }

    private Object histogram(Http http, Instance instance, Map<String, Object> args, Deadline deadline)
            throws IOException {
        String project = requireProject(args);
        String logstore = requireLogstore(args);
        String queryText = text(args.get("query"));
        if (queryText == null) {
            throw new IllegalArgumentException("缺少 query（直方图统计的查询语句，查全部用 *）");
        }
        if (queryText.length() > 4096) {
            throw new IllegalArgumentException("query 超过 4096 字符，请缩短查询语句");
        }
        String topic = text(args.get("topic"));
        TimeRange range = parseRange(args);

        Map<String, String> query = new LinkedHashMap<>();
        query.put("type", "histogram");
        query.put("from", String.valueOf(range.from));
        query.put("to", String.valueOf(range.to));
        query.put("query", queryText);
        if (topic != null) {
            query.put("topic", topic);
        }
        Object response = http.get(project, "/logstores/" + encodeSegment(logstore), query, deadline);
        List<Object> rawBuckets = asList(response);
        List<Map<String, Object>> buckets = new ArrayList<>();
        boolean incomplete = false;
        for (Object raw : rawBuckets) {
            Map<String, Object> row = asMap(raw);
            Map<String, Object> bucket = new LinkedHashMap<>();
            put(bucket, "from", value(row, "from"));
            put(bucket, "to", value(row, "to"));
            put(bucket, "count", value(row, "count"));
            String progress = text(row.get("progress"));
            put(bucket, "progress", progress);
            if (progress != null && !progress.equalsIgnoreCase("Complete")) {
                incomplete = true;
            }
            buckets.add(bucket);
        }
        boolean truncated = buckets.size() > MAX_HISTOGRAM_BUCKETS;
        if (truncated) {
            buckets = new ArrayList<>(buckets.subList(0, MAX_HISTOGRAM_BUCKETS));
        }
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("action", "histogram");
        result.put("instance", instance.name());
        result.put("project", project);
        result.put("logstore", logstore);
        result.put("query", queryText);
        put(result, "topic", topic);
        result.put("from", range.from);
        result.put("to", range.to);
        result.put("fromIso", Instant.ofEpochSecond(range.from).toString());
        result.put("toIso", Instant.ofEpochSecond(range.to).toString());
        result.put("bucketCount", buckets.size());
        result.put("incomplete", incomplete);
        result.put("truncated", truncated);
        result.put("buckets", buckets);
        if (incomplete) {
            result.put("hint", "部分区间 progress=Incomplete，可缩小时间范围后重试");
        }
        if (buckets.isEmpty()) {
            result.put("hint", "该时间范围内没有匹配日志；可放宽 query 或扩大 from/to");
        }
        return result;
    }

    private Object savedSearches(Http http, Instance instance, Map<String, Object> args, Deadline deadline)
            throws IOException {
        String project = requireProject(args);
        int limit = clamp(intValue(args.get("limit"), 100), 1, 100);
        String keyword = lower(text(args.get("keyword")));
        Object response = http.get(project, "/savedsearches", savedSearchQuery(), deadline);
        Map<String, Object> root = asMap(response);
        List<Map<String, Object>> matched = new ArrayList<>();
        for (Map<String, Object> row : savedSearchItems(root)) {
            String name = text(row.get("savedsearchName"));
            if (name == null) {
                name = text(row.get("name"));
            }
            if (name == null) {
                continue;
            }
            if (keyword != null && !name.toLowerCase(Locale.ROOT).contains(keyword)) {
                continue;
            }
            matched.add(savedSearchItem(row));
        }
        List<Map<String, Object>> items = matched.size() > limit ? matched.subList(0, limit) : matched;
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("action", "saved_searches");
        result.put("instance", instance.name());
        result.put("project", project);
        result.put("total", longValue(root.get("total"), matched.size()));
        result.put("returned", items.size());
        result.put("truncated", matched.size() > items.size());
        result.put("items", items);
        if (items.isEmpty()) {
            result.put("hint", keyword == null ? "该 Project 下没有保存的查询"
                    : "没有名称包含「" + keyword + "」的保存查询");
        }
        return result;
    }

    private Object runSavedSearch(Http http, Instance instance, Map<String, Object> args, Deadline deadline)
            throws IOException {
        String project = requireProject(args);
        String name = text(args.get("name"));
        if (name == null) {
            throw new IllegalArgumentException("缺少 name（保存查询的名称，可先用 action=saved_searches 查看）");
        }
        String wantedLogstore = text(args.get("logstore"));
        Object response = http.get(project, "/savedsearches", savedSearchQuery(), deadline);
        Map<String, Object> chosen = null;
        for (Map<String, Object> row : savedSearchItems(asMap(response))) {
            String rowName = text(row.get("savedsearchName"));
            if (rowName == null) {
                rowName = text(row.get("name"));
            }
            String rowLogstore = text(row.get("logstore"));
            if (!name.equals(rowName)) {
                continue;
            }
            if (wantedLogstore != null && !wantedLogstore.equals(rowLogstore)) {
                continue;
            }
            chosen = row;
            break;
        }
        if (chosen == null) {
            throw new IllegalArgumentException("未找到保存查询：" + name
                    + (wantedLogstore == null ? "" : "（logstore=" + wantedLogstore + "）")
                    + "；可用 action=saved_searches 查看当前 Project 的保存查询");
        }
        String resolvedQuery = text(chosen.get("searchQuery"));
        if (resolvedQuery == null) {
            resolvedQuery = text(chosen.get("query"));
        }
        String resolvedLogstore = text(chosen.get("logstore"));
        if (resolvedQuery == null) {
            throw new IllegalArgumentException("保存查询 " + name + " 没有查询语句");
        }
        if (resolvedLogstore == null) {
            throw new IllegalArgumentException("保存查询 " + name + " 没有关联 Logstore，请显式传 logstore");
        }
        Map<String, Object> merged = new LinkedHashMap<>(args);
        merged.put("logstore", resolvedLogstore);
        merged.put("query", resolvedQuery);
        if (text(merged.get("topic")) == null) {
            String topic = text(chosen.get("topic"));
            if (topic != null) {
                merged.put("topic", topic);
            }
        }
        Object searched = search(http, instance, merged, deadline);
        if (searched instanceof Map<?, ?> rawMap) {
            Map<String, Object> result = asMap(rawMap);
            result.put("savedSearch", name);
            result.put("resolvedQuery", resolvedQuery);
            result.put("resolvedLogstore", resolvedLogstore);
            return result;
        }
        return searched;
    }

    private Object logPage(Map<String, Object> args) {
        String logId = requireLogId(args);
        int startLine = Math.max(1, intValue(args.get("startLine"), 1));
        int lineCount = clamp(intValue(args.get("lineCount"), 100), 1, 500);
        List<String> all = logStore.readLines(logId);
        List<String> lines = new ArrayList<>();
        int chars = 0;
        boolean charTruncated = false;
        int index = startLine - 1;
        while (index < all.size() && lines.size() < lineCount) {
            String line = all.get(index);
            if (chars + line.length() + 1 > LOG_CHARS) {
                charTruncated = true;
                break;
            }
            lines.add(line);
            chars += line.length() + 1;
            index++;
        }
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("action", "log_page");
        result.put("logId", logId);
        result.put("startLine", startLine);
        result.put("returnedLines", lines.size());
        result.put("totalLines", all.size());
        result.put("eof", index >= all.size());
        result.put("charTruncated", charTruncated);
        if (index < all.size()) {
            result.put("nextStartLine", index + 1);
        }
        result.put("lines", lines);
        return result;
    }

    private Object logSearch(Map<String, Object> args) {
        String logId = requireLogId(args);
        String keyword = text(args.get("keyword"));
        if (keyword == null) {
            throw new IllegalArgumentException("log_search 需要 keyword");
        }
        int contextLines = clamp(intValue(args.get("contextLines"), 2), 0, 3);
        int maxMatches = clamp(intValue(args.get("maxMatches"), 20), 1, 50);
        String needle = keyword.toLowerCase(Locale.ROOT);
        List<String> all = logStore.readLines(logId);
        List<Map<String, Object>> matches = new ArrayList<>();
        int totalMatches = 0;
        int chars = 0;
        boolean charTruncated = false;
        for (int i = 0; i < all.size(); i++) {
            if (!all.get(i).toLowerCase(Locale.ROOT).contains(needle)) {
                continue;
            }
            totalMatches++;
            if (matches.size() < maxMatches) {
                List<String> context = new ArrayList<>();
                for (int c = Math.max(0, i - contextLines); c <= Math.min(all.size() - 1, i + contextLines); c++) {
                    context.add(all.get(c));
                }
                Map<String, Object> match = new LinkedHashMap<>();
                match.put("lineNumber", i + 1);
                match.put("line", all.get(i));
                if (contextLines > 0) {
                    match.put("context", context);
                }
                int size = all.get(i).length() + context.size() * 20;
                if (chars + size > LOG_CHARS) {
                    charTruncated = true;
                    break;
                }
                chars += size;
                matches.add(match);
            }
        }
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("action", "log_search");
        result.put("logId", logId);
        result.put("keyword", keyword);
        result.put("totalLines", all.size());
        result.put("totalMatches", totalMatches);
        result.put("returned", matches.size());
        result.put("charTruncated", charTruncated);
        result.put("matches", matches);
        if (totalMatches == 0) {
            result.put("hint", "没有命中。可换更短的关键字（如 ERROR、Exception、timeout）或用 log_page 顺序读");
        } else if (matches.size() < totalMatches) {
            result.put("hint", "命中较多，本次只返回部分；可提高 maxMatches（最多 50）或用更精确的关键字");
        }
        return result;
    }

    // ---------------------------------------------------------------- validation

    private Map<String, Instance> parseInstances(Object raw) {
        if (!(raw instanceof List<?> rows) || rows.isEmpty()) {
            throw new IllegalArgumentException("插件未配置任何 SLS 实例，请在插件管理中按「账号 + 地域」添加一行");
        }
        if (rows.size() > 10) {
            throw new IllegalArgumentException("SLS 实例最多 10 个，当前 " + rows.size() + " 个");
        }
        Map<String, Instance> result = new LinkedHashMap<>();
        for (Object item : rows) {
            Map<String, Object> row = asMap(item);
            String name = text(row.get("name"));
            if (name == null || !INSTANCE_NAME.matcher(name).matches()) {
                throw new IllegalArgumentException("实例名称不合法：" + name + "（字母、数字、_、-，1-32 位）");
            }
            if (result.containsKey(name)) {
                throw new IllegalArgumentException("实例名称重复：" + name);
            }
            String endpoint = normalizeEndpoint(name, text(row.get("endpoint")));
            String akId = text(row.get("accessKeyId"));
            String akSecret = text(row.get("accessKeySecret"));
            if (akId == null) {
                throw new IllegalArgumentException("实例 " + name + " 缺少 AccessKey ID");
            }
            if (akSecret == null) {
                throw new IllegalArgumentException("实例 " + name + " 缺少 AccessKey Secret");
            }
            result.put(name, new Instance(name, endpoint, akId, akSecret, endpoint.startsWith("http://")));
        }
        return result;
    }

    private String normalizeEndpoint(String name, String raw) {
        if (raw == null) {
            throw new IllegalArgumentException("实例 " + name + " 缺少 endpoint");
        }
        String value = raw.trim();
        while (value.endsWith("/")) {
            value = value.substring(0, value.length() - 1);
        }
        if (value.isEmpty()) {
            throw new IllegalArgumentException("实例 " + name + " 缺少 endpoint");
        }
        if (value.startsWith("https://")) {
            value = value.substring("https://".length());
        }
        if (value.startsWith("http://")) {
            if (!allowTestEndpoint) {
                throw new IllegalArgumentException("实例 " + name
                        + " 的 endpoint 不支持 http://，请使用阿里云 SLS 域名（如 cn-hangzhou.log.aliyuncs.com）");
            }
            if (!TEST_ENDPOINT.matcher(value).matches()) {
                throw new IllegalArgumentException("测试 endpoint 只允许 http://127.0.0.1:<端口> 或 http://localhost:<端口>");
            }
            return value;
        }
        value = value.toLowerCase(Locale.ROOT);
        if (value.contains("://") || value.contains("/") || value.contains("?") || value.contains("#")
                || value.contains(":") || value.contains(" ") || value.contains("..")) {
            throw new IllegalArgumentException("实例 " + name + " 的 endpoint 格式不正确：" + raw
                    + "（只要域名，如 cn-hangzhou.log.aliyuncs.com）");
        }
        if (!ENDPOINT.matcher(value).matches() || !value.endsWith(".aliyuncs.com")) {
            throw new IllegalArgumentException("实例 " + name + " 的 endpoint 必须是阿里云 SLS 域名，如 cn-hangzhou.log.aliyuncs.com");
        }
        return value;
    }

    private Instance requireInstance(Map<String, Object> args) {
        String name = text(args.get("instance"));
        if (name == null) {
            name = defaultInstance;
        }
        if (name == null) {
            if (instances.size() == 1) {
                return instances.values().iterator().next();
            }
            throw new IllegalArgumentException("请指定 instance（可用：" + String.join(", ", instances.keySet()) + "）");
        }
        Instance instance = instances.get(name);
        if (instance == null) {
            throw new IllegalArgumentException("未找到实例：" + name
                    + "（可用：" + String.join(", ", instances.keySet()) + "）");
        }
        return instance;
    }

    private static String requireProject(Map<String, Object> args) {
        String project = text(args.get("project"));
        if (project == null) {
            throw new IllegalArgumentException("缺少 project（SLS 项目名称）");
        }
        if (!PROJECT.matcher(project).matches()) {
            throw new IllegalArgumentException("project 名称不合法：" + project
                    + "（只允许字母、数字、_、-，不能包含 / 或 .）");
        }
        return project;
    }

    private static String requireLogstore(Map<String, Object> args) {
        String logstore = text(args.get("logstore"));
        if (logstore == null) {
            throw new IllegalArgumentException("缺少 logstore（日志库名称）");
        }
        if (!LOGSTORE.matcher(logstore).matches()) {
            throw new IllegalArgumentException("logstore 名称不合法：" + logstore
                    + "（只允许字母、数字、_、-，不能包含 / 或 .）");
        }
        return logstore;
    }

    private static String requireLogId(Map<String, Object> args) {
        String logId = lower(text(args.get("logId")));
        if (logId == null || !LOG_ID.matcher(logId).matches()) {
            throw new IllegalArgumentException("logId 不合法；请使用 search 返回的 logId");
        }
        return logId;
    }

    private TimeRange parseRange(Map<String, Object> args) {
        long now = Instant.now().getEpochSecond();
        long to = args.get("to") == null ? now : parseTime(args.get("to"), now);
        long from = args.get("from") == null ? to - 900 : parseTime(args.get("from"), now);
        if (from < 0) {
            throw new IllegalArgumentException("from 不能早于 1970-01-01");
        }
        if (from >= to) {
            throw new IllegalArgumentException("from 必须早于 to（from=" + from + ", to=" + to + "）");
        }
        if (to > now + 300) {
            throw new IllegalArgumentException("to 不能晚于当前时间 5 分钟以上");
        }
        long span = to - from;
        if (span > maxRangeHours * 3600L) {
            throw new IllegalArgumentException("查询时间跨度 " + (span / 3600)
                    + " 小时超过上限 " + maxRangeHours + " 小时，请缩小范围或调大 maxRangeHours");
        }
        return new TimeRange(from, to);
    }

    private static long parseTime(Object raw, long now) {
        String value = text(raw);
        if (value == null) {
            throw new IllegalArgumentException("时间参数不能为空");
        }
        String lower = value.toLowerCase(Locale.ROOT);
        if ("now".equals(lower)) {
            return now;
        }
        Matcher relative = RELATIVE_TIME.matcher(lower);
        if (relative.matches()) {
            long amount = Long.parseLong(relative.group(1));
            long unit = switch (relative.group(2)) {
                case "s" -> 1L;
                case "m" -> 60L;
                case "h" -> 3600L;
                default -> 86400L;
            };
            return now - amount * unit;
        }
        boolean digits = !value.isEmpty();
        for (int i = 0; i < value.length(); i++) {
            if (!Character.isDigit(value.charAt(i))) {
                digits = false;
                break;
            }
        }
        if (digits) {
            long epoch = Long.parseLong(value);
            if (value.length() >= 13) {
                epoch /= 1000L;
            }
            return epoch;
        }
        try {
            return Instant.parse(value).getEpochSecond();
        } catch (DateTimeParseException ignored) {
            // 尝试带偏移的 ISO-8601
        }
        try {
            return OffsetDateTime.parse(value).toEpochSecond();
        } catch (DateTimeParseException e) {
            throw new IllegalArgumentException("时间格式不正确：" + value
                    + "；支持 15m/1h/24h/7d、epoch 秒/毫秒、ISO-8601（如 2026-10-27T10:00:00+08:00）");
        }
    }

    // ---------------------------------------------------------------- signing & http

    private Map<String, String> sign(Instance instance, String verb, String path, String canonicalQuery,
                                     byte[] body, String contentType) {
        String date = HTTP_DATE.format(Instant.now());
        boolean hasBody = body.length > 0;
        String contentMd5 = hasBody ? md5Hex(body) : "";

        Map<String, String> headers = new LinkedHashMap<>();
        headers.put("Date", date);
        // x-log-date 与 Date 同值：部分代理会拦截 Date 请求头，SLS 优先用 x-log-date 校验时间（该头不参与签名）
        headers.put("x-log-date", date);
        headers.put("x-log-apiversion", "0.6.0");
        headers.put("x-log-bodyrawsize", String.valueOf(body.length));
        headers.put("x-log-signaturemethod", "hmac-sha1");
        if (!contentType.isEmpty()) {
            headers.put("Content-Type", contentType);
        }
        if (hasBody) {
            headers.put("Content-MD5", contentMd5);
        }

        TreeMap<String, String> logHeaders = new TreeMap<>();
        for (Map.Entry<String, String> entry : headers.entrySet()) {
            String key = entry.getKey().toLowerCase(Locale.ROOT);
            if (key.equals("x-log-date")) {
                continue;
            }
            if (key.startsWith("x-log-") || key.startsWith("x-acs-")) {
                logHeaders.put(key, entry.getValue().trim());
            }
        }
        StringBuilder canonicalHeaders = new StringBuilder();
        for (Map.Entry<String, String> entry : logHeaders.entrySet()) {
            if (canonicalHeaders.length() > 0) {
                canonicalHeaders.append('\n');
            }
            canonicalHeaders.append(entry.getKey()).append(':').append(entry.getValue());
        }

        String resource = path + (canonicalQuery.isEmpty() ? "" : "?" + canonicalQuery);
        String stringToSign = verb + "\n"
                + contentMd5 + "\n"
                + contentType + "\n"
                + date + "\n"
                + canonicalHeaders + "\n"
                + resource;
        try {
            Mac mac = Mac.getInstance("HmacSHA1");
            mac.init(new SecretKeySpec(instance.akSecret().getBytes(StandardCharsets.UTF_8), "HmacSHA1"));
            String signature = Base64.getEncoder()
                    .encodeToString(mac.doFinal(stringToSign.getBytes(StandardCharsets.UTF_8)));
            headers.put("Authorization", "LOG " + instance.akId() + ":" + signature);
            if (debug) {
                log("sign " + verb + " " + instance.name()
                        + "\n  stringToSign=<<<\n" + stringToSign + "\n>>>"
                        + "\n  ai=" + instance.accessKeyFingerprint()
                        + "\n  signature=" + signature);
            }
        } catch (Exception e) {
            throw new IllegalStateException("计算 SLS 签名失败：" + e.getClass().getSimpleName());
        }
        return headers;
    }

    private static String md5Hex(byte[] bytes) {
        try {
            byte[] digest = MessageDigest.getInstance("MD5").digest(bytes);
            StringBuilder builder = new StringBuilder(32);
            for (byte value : digest) {
                int unsigned = value & 0xff;
                builder.append(HEX_UPPER[unsigned >> 4]).append(HEX_UPPER[unsigned & 0x0f]);
            }
            return builder.toString();
        } catch (Exception e) {
            throw new IllegalStateException("计算 MD5 失败：" + e.getClass().getSimpleName());
        }
    }

    private static String rfc3986(String value) {
        byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
        StringBuilder builder = new StringBuilder(bytes.length + 16);
        for (byte raw : bytes) {
            int current = raw & 0xff;
            if ((current >= 'A' && current <= 'Z') || (current >= 'a' && current <= 'z')
                    || (current >= '0' && current <= '9') || current == '-' || current == '_'
                    || current == '.' || current == '~') {
                builder.append((char) current);
            } else {
                builder.append('%').append(HEX_UPPER[current >> 4]).append(HEX_UPPER[current & 0x0f]);
            }
        }
        return builder.toString();
    }

    private static String encodeSegment(String value) {
        return rfc3986(value);
    }

    private final class Http {

        private final Instance instance;

        private Http(Instance instance) {
            this.instance = instance;
        }

        private Object get(String project, String path, Map<String, String> query, Deadline deadline)
                throws IOException {
            return send("GET", project, path, query, new byte[0], "", deadline);
        }

        private Object post(String project, String path, Map<String, Object> body, Deadline deadline)
                throws IOException {
            byte[] bytes = Json.stringify(body).getBytes(StandardCharsets.UTF_8);
            return send("POST", project, path, Map.of(), bytes, "application/json", deadline);
        }

        private Object send(String verb, String project, String path, Map<String, String> query,
                            byte[] body, String contentType, Deadline deadline) throws IOException {
            TreeMap<String, String> sorted = new TreeMap<>(query);
            // 待签串使用未编码的原始值（SLS 服务端按解码后的参数重算签名），实际 URL 仍做百分号编码
            StringBuilder canonicalQuery = new StringBuilder();
            StringBuilder urlQuery = new StringBuilder();
            for (Map.Entry<String, String> entry : sorted.entrySet()) {
                String rawValue = entry.getValue() == null ? "" : entry.getValue();
                if (canonicalQuery.length() > 0) {
                    canonicalQuery.append('&');
                    urlQuery.append('&');
                }
                canonicalQuery.append(entry.getKey()).append('=').append(rawValue);
                urlQuery.append(rfc3986(entry.getKey())).append('=').append(rfc3986(rawValue));
            }
            String base = project == null ? instance.baseHost() : instance.projectHost(project);
            String url = base + path + (urlQuery.length() == 0 ? "" : "?" + urlQuery);
            Map<String, String> headers = sign(instance, verb, path, canonicalQuery.toString(), body, contentType);
            if (debug) {
                log("request " + verb + " " + url + " bodyBytes=" + body.length
                        + " date=" + headers.get("Date"));
            }

            HttpURLConnection connection = (HttpURLConnection) URI.create(url).toURL().openConnection();
            connection.setRequestMethod(verb);
            connection.setInstanceFollowRedirects(false);
            connection.setRequestProperty("Accept-Encoding", "gzip");
            connection.setRequestProperty("User-Agent", "XJ-Rule-SlsPlugin/1.0");
            for (Map.Entry<String, String> header : headers.entrySet()) {
                connection.setRequestProperty(header.getKey(), header.getValue());
            }
            int timeoutMillis = Math.max(1000, Math.min(requestTimeoutSeconds, deadline.remainingSeconds()) * 1000);
            connection.setConnectTimeout(timeoutMillis);
            connection.setReadTimeout(timeoutMillis);
            if (body.length > 0) {
                connection.setDoOutput(true);
                connection.setFixedLengthStreamingMode(body.length);
                try (OutputStream output = connection.getOutputStream()) {
                    output.write(body);
                }
            }

            int status;
            try {
                status = connection.getResponseCode();
            } catch (IOException e) {
                throw new IOException("请求 SLS 失败：" + safeMessage(e), e);
            }
            String requestId = connection.getHeaderField("x-log-requestid");
            String serverDate = connection.getHeaderField("Date");
            if (status >= 300 && status < 400) {
                String location = connection.getHeaderField("Location");
                throw new ApiException(status, redact("请求被 SLS 重定向到 " + location
                        + "，通常是 endpoint 与 Project 不匹配或网络代理要求登录"));
            }
            InputStream input = status >= 400 ? connection.getErrorStream() : connection.getInputStream();
            byte[] raw = readBytes(input, MAX_RAW_BYTES);
            // SLS 用 x-log-compresstype 标记响应压缩（官方 SDK 同款），Content-Encoding 只在经过代理时出现
            String compressType = lower(connection.getHeaderField("x-log-compresstype"));
            String encoding = lower(connection.getContentEncoding());
            String compression = compressType != null ? compressType : encoding;
            if (compression != null) {
                raw = decompress(status, raw, compression);
            }
            String text = new String(raw, StandardCharsets.UTF_8);
            if (debug) {
                log("response " + status + " " + verb + " " + url
                        + " requestId=" + requestId + " serverDate=" + serverDate
                        + " compress=" + compression + " contentEncoding=" + encoding
                        + " contentType=" + connection.getContentType()
                        + " bytes=" + raw.length
                        + " body=" + abbreviate(redact(text), status >= 400 ? 2000 : 300));
            }
            if (status < 200 || status >= 300) {
                throw apiError(status, text, requestId, serverDate);
            }
            if (text.isBlank()) {
                throw new ApiException(status, "SLS 返回空响应" + requestIdSuffix(requestId));
            }
            try {
                return Json.parse(text);
            } catch (IllegalArgumentException e) {
                if (text.trim().startsWith("<")) {
                    throw new ApiException(status, "SLS 返回了 HTML 页面：" + htmlTitle(text)
                            + "（通常是网关或代理错误）" + requestIdSuffix(requestId));
                }
                throw new ApiException(status, "SLS 响应不是合法 JSON：" + abbreviate(text) + requestIdSuffix(requestId));
            }
        }
    }

    private ApiException apiError(int status, String body, String requestId, String serverDate) {
        Map<String, Object> error = null;
        try {
            Object parsed = Json.parse(body);
            if (parsed instanceof Map<?, ?> map) {
                error = asMap(map);
            }
        } catch (RuntimeException ignored) {
            // 非 JSON 错误体，走 HTML/纯文本分支
        }
        String code = error == null ? null : text(error.get("errorCode"));
        String message = error == null ? null
                : firstText(error.get("errorMessage"), error.get("message"));
        Map<String, Object> denied = error == null ? null : mapOrNull(error.get("accessDeniedDetail"));
        String deniedAction = denied == null ? null : text(denied.get("AuthAction"));
        String principal = denied == null ? null
                : firstText(denied.get("AuthPrincipalDisplayName"), denied.get("AuthPrincipalOwnerId"));
        String owner = denied == null ? null : text(denied.get("AuthPrincipalOwnerId"));
        // 签名通过与 RAM 拒绝都会返回 401：errorCode=Unauthorized + denied by sts or ram 及 accessDeniedDetail
        boolean ramDenied = deniedAction != null
                || (message != null && message.toLowerCase(Locale.ROOT).contains("denied by"));
        String detail = "";
        if (code != null || message != null) {
            detail = "：" + (code == null ? "" : code + " ") + (message == null ? "" : message);
        } else if (body != null && body.trim().startsWith("<")) {
            detail = "：" + htmlTitle(body);
        } else if (body != null && !body.isBlank()) {
            detail = "：" + abbreviate(body);
        }
        String mapped = switch (status) {
            case 401 -> ramDenied
                    ? "SLS 鉴权失败（401）：签名已通过，但 RAM 拒绝了这个 AK" + ramDeniedHint(deniedAction, principal, owner)
                    + detail
                    : "SLS 鉴权失败（401）：AccessKey ID 或 AccessKey Secret 错误/被禁用" + detail
                    + "。" + authHint(code, serverDate);
            case 403 -> "SLS 权限不足（403）：请为 RAM 用户授予 log:ListProject / log:GetLogStore / "
                    + "log:GetLogStoreLogs 等只读权限"
                    + (ramDenied ? ramDeniedHint(deniedAction, principal, owner) : "") + detail;
            case 404 -> "SLS 资源不存在（404）" + detail
                    + "。注意 SLS 对无读权限的资源也会返回 404，请同时检查 RAM 授权";
            case 400 -> "SLS 请求参数错误（400）" + detail + hintForCode(code);
            default -> "SLS 返回 HTTP " + status + detail;
        };
        return new ApiException(status, redact(mapped + requestIdSuffix(requestId)));
    }

    /**
     * 401 的排查提示：签名不匹配时补充最常见的原因，时间偏差超过 5 分钟时直接点明
     */
    private String authHint(String code, String serverDate) {
        StringBuilder hint = new StringBuilder("请检查：1) AK/SK 是否同一账号且未被禁用（粘贴时不要带首尾空格/换行）；");
        Long skew = clockSkewSeconds(serverDate);
        if (skew != null && Math.abs(skew) > 300) {
            hint.append("2) 本机时间比 SLS 服务端")
                    .append(skew > 0 ? "快 " : "慢 ")
                    .append(Math.abs(skew))
                    .append(" 秒，签名时间窗只有 15 分钟，请校准系统时间；");
        } else {
            hint.append("2) 本机时间与 SLS 服务端偏差是否超过 15 分钟；");
        }
        hint.append("3) 是否使用了 STS 临时凭证（本插件只支持 AK/SK）；")
                .append("4) 是否经过会改写/删除请求头的代理");
        if (code != null && code.toLowerCase(Locale.ROOT).contains("signature")) {
            hint.append("。服务端判定为签名不匹配");
        }
        return hint.toString();
    }

    /**
     * RAM 拒绝时给出可直接照做的授权指引：缺哪个 action、是哪个 RAM 主体
     */
    private static String ramDeniedHint(String action, String principal, String owner) {
        StringBuilder hint = new StringBuilder(action == null ? "：RAM 策略拒绝了本次只读请求" : "：缺少 " + action);
        if (principal != null) {
            hint.append("（RAM 主体 ").append(principal);
            if (owner != null && !owner.equals(principal)) {
                hint.append("，主账号 ").append(owner);
            }
            hint.append("）");
        }
        hint.append("。请在 RAM 控制台给该用户授予 AliyunLogReadOnlyAccess（日志服务只读系统策略），"
                + "或按提示的 action 逐项放行；projects 列表至少需要 log:ListProject 于 acs:log:*:*:project/*");
        return hint.toString();
    }

    private static Long clockSkewSeconds(String serverDate) {
        if (serverDate == null || serverDate.isBlank()) {
            return null;
        }
        try {
            Instant server = ZonedDateTime.parse(serverDate.trim(), DateTimeFormatter.RFC_1123_DATE_TIME)
                    .toInstant();
            return server.getEpochSecond() - Instant.now().getEpochSecond();
        } catch (RuntimeException e) {
            return null;
        }
    }

    private void log(String message) {
        System.err.println("[sls] " + redact(message));
    }

    private static String hintForCode(String code) {
        if (code == null) {
            return "";
        }
        return switch (code) {
            case "InvalidQueryString" -> "。请检查检索语句语法（字段名、引号、SQL 的 SELECT/WHERE）";
            case "ParameterInvalid" -> "。该字段在 Logstore 索引里不是键值字段：改用全文检索、换成已建索引的字段名，"
                    + "或把值用双引号包起来（如 \"含:冒号的值\"）";
            case "InvalidTimeRange" -> "。请检查 from/to：必须是秒级时间戳且 from < to";
            case "IndexConfigNotExist" -> "。该 Logstore 未开启索引，无法检索；请先在 SLS 控制台配置索引";
            case "ProjectNotExist" -> "。请确认 project 名称与地域 endpoint 匹配";
            case "LogStoreNotExist" -> "。请用 action=logstores 确认日志库名称";
            default -> "";
        };
    }

    private static String htmlTitle(String html) {
        Matcher matcher = HTML_TITLE.matcher(html);
        if (matcher.find()) {
            return matcher.group(1).trim();
        }
        return "无标题页面";
    }

    private static String requestIdSuffix(String requestId) {
        return requestId == null || requestId.isBlank() ? "" : "（requestId=" + requestId + "）";
    }

    private static String abbreviate(String text) {
        return abbreviate(text, 300);
    }

    private static String abbreviate(String text, int limit) {
        String value = text.replaceAll("\\s+", " ").trim();
        return value.length() <= limit ? value : value.substring(0, limit) + "...";
    }

    private String redact(String message) {
        if (message == null) {
            return null;
        }
        String result = message.replaceAll("(?i)LOG\\s+[A-Za-z0-9]+:[^\\s\"',}]+", "LOG ***");
        for (Instance instance : instances.values()) {
            if (instance.akSecret() != null && instance.akSecret().length() >= 4) {
                result = result.replace(instance.akSecret(), "***");
            }
            if (instance.akId() != null && instance.akId().length() >= 4) {
                result = result.replace(instance.akId(), "***");
            }
        }
        return result;
    }

    private String safeMessage(Exception e) {
        String message = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
        return redact(message).replaceAll("\\s+", " ");
    }

    private static byte[] readBytes(InputStream input, int limit) throws IOException {
        if (input == null) {
            return new byte[0];
        }
        try (InputStream stream = input) {
            ByteArrayOutputStream output = new ByteArrayOutputStream();
            byte[] buffer = new byte[8192];
            int total = 0;
            int read;
            while ((read = stream.read(buffer)) > 0) {
                total += read;
                if (total > limit) {
                    output.write(buffer, 0, read - (total - limit));
                    break;
                }
                output.write(buffer, 0, read);
            }
            return output.toByteArray();
        }
    }

    private static byte[] gunzip(byte[] raw) throws IOException {
        try (GZIPInputStream input = new GZIPInputStream(new ByteArrayInputStream(raw))) {
            return readBytes(input, MAX_RESPONSE_BYTES);
        }
    }

    /**
     * SLS 的 x-log-compresstype 可能是 gzip/deflate 或 lz4/zstd；gzip 与 deflate 实际都按 zlib 解，
     * 这里再用魔数区分（1f 8b 为 gzip，78 xx 为 zlib），避免服务端把两者混用
     */
    private static byte[] decompress(int status, byte[] raw, String type) throws IOException {
        if (type.contains("lz4") || type.contains("zstd")) {
            throw new ApiException(status, "SLS 返回了 " + type
                    + " 压缩内容，JDK 无法解压；请在配置或代理上关闭该压缩方式");
        }
        if (raw.length >= 2 && (raw[0] & 0xff) == 0x1f && (raw[1] & 0xff) == 0x8b) {
            return gunzip(raw);
        }
        try (InflaterInputStream input = new InflaterInputStream(new ByteArrayInputStream(raw))) {
            return readBytes(input, MAX_RESPONSE_BYTES);
        }
    }

    // ---------------------------------------------------------------- saved search helpers

    private static Map<String, String> savedSearchQuery() {
        Map<String, String> query = new LinkedHashMap<>();
        query.put("offset", "0");
        query.put("size", "500");
        return query;
    }

    private static List<Map<String, Object>> savedSearchItems(Map<String, Object> root) {
        List<Object> raw = asList(root.get("savedsearchItems"));
        if (raw.isEmpty()) {
            raw = asList(root.get("savedsearch"));
        }
        List<Map<String, Object>> items = new ArrayList<>();
        for (Object item : raw) {
            items.add(asMap(item));
        }
        return items;
    }

    private static Map<String, Object> savedSearchItem(Map<String, Object> row) {
        Map<String, Object> item = new LinkedHashMap<>();
        String name = text(row.get("savedsearchName"));
        item.put("name", name == null ? text(row.get("name")) : name);
        put(item, "displayName", text(row.get("displayName")));
        String query = text(row.get("searchQuery"));
        item.put("query", query == null ? text(row.get("query")) : query);
        put(item, "logstore", text(row.get("logstore")));
        put(item, "topic", text(row.get("topic")));
        return item;
    }

    // ---------------------------------------------------------------- log store

    private static final class LogStore {

        static final long TTL_MILLIS = 12L * 60 * 60 * 1000;
        static final long MAX_BYTES = 200L * 1024 * 1024;

        private final Path dir;
        private final boolean available;
        private final String unavailableReason;

        private LogStore(String configured) {
            Path path;
            boolean ok = false;
            String reason = null;
            Path fallback = Path.of(System.getProperty("java.io.tmpdir"), "xj-sls-logs")
                    .toAbsolutePath().normalize();
            try {
                path = configured == null || configured.isBlank()
                        ? fallback
                        : Path.of(configured.trim()).toAbsolutePath().normalize();
                Files.createDirectories(path);
                ok = Files.isDirectory(path) && Files.isWritable(path);
                if (!ok) {
                    reason = "目录不可写";
                }
            } catch (IOException | RuntimeException e) {
                path = fallback;
                reason = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
            }
            this.dir = path;
            this.available = ok;
            this.unavailableReason = reason;
        }

        private Path resolve(String fileName) {
            Path resolved = dir.resolve(fileName).normalize();
            if (!resolved.startsWith(dir)) {
                throw new IllegalArgumentException("非法的日志文件名");
            }
            return resolved;
        }

        private void requireAvailable() {
            if (!available) {
                throw new IllegalStateException("日志目录不可用：" + unavailableReason
                        + "。请检查 logStoreDir 配置与目录权限");
            }
        }

        private Written write(String kind, String instance, String project, String logstore,
                              List<String> lines, Map<String, Object> extra) throws IOException {
            requireAvailable();
            String logId = newLogId();
            StringBuilder content = new StringBuilder();
            for (String line : lines) {
                content.append(line).append('\n');
            }
            byte[] bytes = content.toString().getBytes(StandardCharsets.UTF_8);
            Path logPath = resolve(logId + ".log");
            Path manifestPath = resolve(logId + ".json");
            try {
                Files.write(logPath, bytes, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE);
                Map<String, Object> manifest = new LinkedHashMap<>();
                manifest.put("logId", logId);
                manifest.put("createdAt", Instant.now().toString());
                manifest.put("kind", kind);
                manifest.put("instance", instance);
                manifest.put("project", project);
                manifest.put("logstore", logstore);
                manifest.putAll(extra);
                manifest.put("totalLines", lines.size());
                manifest.put("bytes", bytes.length);
                Files.writeString(manifestPath, Json.stringify(manifest), StandardCharsets.UTF_8,
                        StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE);
            } catch (IOException | RuntimeException e) {
                deletePair(logPath);
                throw e;
            }
            cleanup();
            return new Written(logId, lines.size(), bytes.length);
        }

        private List<String> readLines(String logId) {
            Path path = resolve(logId + ".log");
            if (!Files.isRegularFile(path)) {
                throw new IllegalArgumentException("日志不存在或已过期（12 小时自动清理），请重新执行 action=search");
            }
            try {
                return Files.readAllLines(path, StandardCharsets.UTF_8);
            } catch (IOException e) {
                throw new IllegalStateException("读取日志文件失败：" + e.getMessage());
            }
        }

        private void deletePair(Path logPath) {
            try {
                Files.deleteIfExists(logPath);
            } catch (IOException ignored) {
                // 清理失败不影响主流程
            }
            try {
                Files.deleteIfExists(manifestSibling(logPath));
            } catch (IOException ignored) {
                // 清理失败不影响主流程
            }
        }

        private static Path manifestSibling(Path logPath) {
            String name = logPath.getFileName().toString();
            String base = name.endsWith(".log") ? name.substring(0, name.length() - 4) : name;
            return logPath.resolveSibling(base + ".json");
        }

        private void cleanup() {
            if (!available) {
                return;
            }
            List<Path> logs = new ArrayList<>();
            try (Stream<Path> stream = Files.list(dir)) {
                stream.filter(Files::isRegularFile)
                        .filter(path -> path.getFileName().toString().endsWith(".log"))
                        .forEach(logs::add);
            } catch (IOException e) {
                return;
            }
            logs.sort(Comparator.comparingLong(LogStore::modified));
            long now = System.currentTimeMillis();
            List<Path> alive = new ArrayList<>();
            for (Path log : logs) {
                if (now - modified(log) > TTL_MILLIS) {
                    deletePair(log);
                } else {
                    alive.add(log);
                }
            }
            long total = 0;
            for (Path log : alive) {
                total += size(log) + size(manifestSibling(log));
            }
            Iterator<Path> iterator = alive.iterator();
            while (iterator.hasNext() && total > MAX_BYTES) {
                Path log = iterator.next();
                total -= size(log) + size(manifestSibling(log));
                deletePair(log);
            }
        }

        private static long modified(Path path) {
            try {
                return Files.getLastModifiedTime(path).toMillis();
            } catch (IOException e) {
                return 0L;
            }
        }

        private static long size(Path path) {
            try {
                return Files.size(path);
            } catch (IOException e) {
                return 0L;
            }
        }

        private static String newLogId() {
            byte[] bytes = new byte[16];
            new SecureRandom().nextBytes(bytes);
            StringBuilder id = new StringBuilder(32);
            for (byte value : bytes) {
                int unsigned = value & 0xff;
                id.append(HEX[unsigned >> 4]).append(HEX[unsigned & 0x0f]);
            }
            return id.toString().toLowerCase(Locale.ROOT);
        }

        private record Written(String logId, int totalLines, int bytes) {
        }
    }

    // ---------------------------------------------------------------- nested helpers

    private record Instance(String name, String endpoint, String akId, String akSecret, boolean testMode) {

        private String baseHost() {
            return testMode ? endpoint : "https://" + endpoint;
        }

        private String projectHost(String project) {
            return testMode ? endpoint : "https://" + project + "." + endpoint;
        }

        /** 只暴露 AK 的前 4 位与长度，用于排查「配置里传进来的是不是这把钥匙」，不泄露完整 AK */
        private String accessKeyFingerprint() {
            int keep = Math.min(4, akId.length());
            return akId.substring(0, keep) + "***（长度 " + akId.length() + "）+ secret 长度 " + akSecret.length();
        }
    }

    private record TimeRange(long from, long to) {
    }

    private static final class Deadline {
        private final long endNanos;

        private Deadline(int seconds) {
            this.endNanos = System.nanoTime() + seconds * 1_000_000_000L;
        }

        private int remainingSeconds() {
            long remainingMillis = (endNanos - System.nanoTime()) / 1_000_000L;
            return (int) Math.max(1L, remainingMillis / 1000L);
        }
    }

    private static final class ApiException extends RuntimeException {
        private static final long serialVersionUID = 1L;
        final int status;

        private ApiException(int status, String message) {
            super(message);
            this.status = status;
        }
    }

    // ---------------------------------------------------------------- small helpers

    private static Map<String, Object> asMap(Object value) {
        Map<String, Object> result = new LinkedHashMap<>();
        if (value instanceof Map<?, ?> map) {
            for (Map.Entry<?, ?> entry : map.entrySet()) {
                result.put(String.valueOf(entry.getKey()), entry.getValue());
            }
        }
        return result;
    }

    private static List<Object> asList(Object value) {
        return value instanceof List<?> list ? new ArrayList<>(list) : new ArrayList<>();
    }

    private static Map<String, Object> mapOrNull(Object value) {
        return value instanceof Map<?, ?> ? asMap(value) : null;
    }

    private static String firstText(Object first, Object second) {
        String value = text(first);
        return value != null ? value : text(second);
    }

    private static String text(Object value) {
        if (value == null) {
            return null;
        }
        String text = String.valueOf(value).trim();
        return text.isEmpty() ? null : text;
    }

    private static String lower(String value) {
        return value == null ? null : value.toLowerCase(Locale.ROOT);
    }

    private static Object value(Map<String, Object> map, String key) {
        return map == null ? null : map.get(key);
    }

    private static void put(Map<String, Object> target, String key, Object value) {
        if (value != null) {
            target.put(key, value);
        }
    }

    private static int intValue(Object value, int fallback) {
        if (value instanceof Number number) {
            return number.intValue();
        }
        String text = text(value);
        if (text == null) {
            return fallback;
        }
        try {
            return Integer.parseInt(text);
        } catch (NumberFormatException e) {
            return fallback;
        }
    }

    private static long longValue(Object value, long fallback) {
        if (value instanceof Number number) {
            return number.longValue();
        }
        String text = text(value);
        if (text == null) {
            return fallback;
        }
        try {
            return Long.parseLong(text);
        } catch (NumberFormatException e) {
            return fallback;
        }
    }

    private static Long asLong(Object value) {
        long parsed = longValue(value, Long.MIN_VALUE);
        return parsed == Long.MIN_VALUE ? null : parsed;
    }

    private static boolean booleanValue(Object value, boolean fallback) {
        if (value instanceof Boolean bool) {
            return bool;
        }
        String text = lower(text(value));
        if (text == null) {
            return fallback;
        }
        if (text.equals("true") || text.equals("1") || text.equals("yes")) {
            return true;
        }
        if (text.equals("false") || text.equals("0") || text.equals("no")) {
            return false;
        }
        return fallback;
    }

    private static int clamp(int value, int min, int max) {
        return Math.max(min, Math.min(max, value));
    }

    // ---------------------------------------------------------------- json

    private static final class Json {

        private final String source;
        private int index;

        private Json(String source) {
            this.source = source;
        }

        private static Object parse(String text) {
            Json parser = new Json(text);
            parser.skipWhitespace();
            Object value = parser.readValue();
            parser.skipWhitespace();
            if (parser.index < parser.source.length()) {
                throw parser.error("存在多余内容");
            }
            return value;
        }

        private static String stringify(Object value) {
            StringBuilder builder = new StringBuilder();
            writeValue(value, builder);
            return builder.toString();
        }

        private static void writeValue(Object value, StringBuilder builder) {
            if (value == null) {
                builder.append("null");
            } else if (value instanceof String text) {
                writeString(text, builder);
            } else if (value instanceof Number || value instanceof Boolean) {
                builder.append(value);
            } else if (value instanceof Map<?, ?> map) {
                builder.append('{');
                boolean first = true;
                for (Map.Entry<?, ?> entry : map.entrySet()) {
                    if (!first) {
                        builder.append(',');
                    }
                    first = false;
                    writeString(String.valueOf(entry.getKey()), builder);
                    builder.append(':');
                    writeValue(entry.getValue(), builder);
                }
                builder.append('}');
            } else if (value instanceof Iterable<?> iterable) {
                builder.append('[');
                boolean first = true;
                for (Object item : iterable) {
                    if (!first) {
                        builder.append(',');
                    }
                    first = false;
                    writeValue(item, builder);
                }
                builder.append(']');
            } else {
                writeString(String.valueOf(value), builder);
            }
        }

        private static void writeString(String text, StringBuilder builder) {
            builder.append('"');
            for (int i = 0; i < text.length(); i++) {
                char current = text.charAt(i);
                switch (current) {
                    case '"' -> builder.append("\\\"");
                    case '\\' -> builder.append("\\\\");
                    case '\n' -> builder.append("\\n");
                    case '\r' -> builder.append("\\r");
                    case '\t' -> builder.append("\\t");
                    default -> {
                        if (current < 0x20) {
                            builder.append(String.format("\\u%04x", (int) current));
                        } else {
                            builder.append(current);
                        }
                    }
                }
            }
            builder.append('"');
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
