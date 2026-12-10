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

package cn.xjbpm.rule.plugin.webdav;

import cn.xjbpm.rule.plugin.api.PluginTool;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;

import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLParameters;
import javax.net.ssl.TrustManager;
import javax.net.ssl.X509TrustManager;
import javax.xml.parsers.DocumentBuilder;
import javax.xml.parsers.DocumentBuilderFactory;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.URI;
import java.net.URLDecoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.security.SecureRandom;
import java.security.cert.X509Certificate;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * WebDAV 文件工具。
 * <p>
 * 读写都使用 java.net.http.HttpClient（支持 PROPFIND/MKCOL/MOVE/COPY 等非标准方法）。
 * 下载的二进制文件写入宿主注入的 {@code __artifactDir}，由 PluginToolExecutor 登记为会话附件。
 */
public class ResourceTool implements PluginTool {

    private static final int MAX_INSTANCES = 10;
    private static final int CALL_BUDGET_SECONDS = 20;
    private static final int MAX_RESPONSE_BYTES = 8 * 1024 * 1024;
    private static final int MAX_DELETE_PATHS = 20;
    private static final int MAX_MOVE_ITEMS = 50;
    private static final int MAX_PATH_LENGTH = 2048;

    private static final Pattern INSTANCE_NAME = Pattern.compile("^[A-Za-z0-9_-]{1,32}$");
    private static final Pattern HTML_TITLE = Pattern.compile("(?is)<title[^>]*>(.*?)</title>");

    private static final Set<String> TEXT_EXTENSIONS = Set.of(
            "txt", "log", "md", "json", "xml", "csv", "yml", "yaml", "ini", "conf", "properties",
            "html", "js", "ts", "java", "py", "sql", "sh", "css", "bat", "ps1", "toml");

    private static final String PROPFIND_BODY = """
            <?xml version="1.0" encoding="utf-8"?>
            <d:propfind xmlns:d="DAV:">
              <d:prop>
                <d:displayname/>
                <d:resourcetype/>
                <d:getcontentlength/>
                <d:getlastmodified/>
                <d:getcontenttype/>
                <d:getetag/>
              </d:prop>
            </d:propfind>
            """;

    private Map<String, Instance> instances = Map.of();
    private String defaultInstance;
    private String configError;
    private String artifactDir;
    private int requestTimeoutSeconds = 10;
    private int maxGetBytes = 65536;
    private int maxPutBytes = 262144;
    private int maxDownloadBytes = 50 * 1024 * 1024;
    private boolean allowHttpEndpoint;
    private boolean debug;
    private final List<String> secrets = new ArrayList<>();

    @Override
    public void configure(Map<String, Object> config) {
        Map<String, Object> cfg = config == null ? Map.of() : config;
        this.configError = null;
        this.instances = Map.of();
        this.defaultInstance = null;
        this.artifactDir = null;
        this.requestTimeoutSeconds = 10;
        this.maxGetBytes = 65536;
        this.maxPutBytes = 262144;
        this.maxDownloadBytes = 50 * 1024 * 1024;
        this.allowHttpEndpoint = false;
        this.debug = false;
        this.secrets.clear();

        try {
            this.requestTimeoutSeconds = intValue(cfg.get("requestTimeoutSeconds"), 10, 3, 30, "requestTimeoutSeconds");
            this.maxGetBytes = intValue(cfg.get("maxGetBytes"), 65536, 1024, 1048576, "maxGetBytes");
            this.maxPutBytes = intValue(cfg.get("maxPutBytes"), 262144, 1024, 2097152, "maxPutBytes");
            this.maxDownloadBytes = intValue(cfg.get("maxDownloadBytes"), 50 * 1024 * 1024,
                    1024, 50 * 1024 * 1024, "maxDownloadBytes");
            this.allowHttpEndpoint = boolValue(cfg.get("allowHttpEndpoint"), false);
            this.debug = boolValue(cfg.get("debug"), false);
            this.artifactDir = text(cfg.get("__artifactDir"));

            Object raw = cfg.get("instances");
            if (!(raw instanceof List<?> rows)) {
                throw new IllegalArgumentException("instances 必须是数组");
            }
            if (rows.isEmpty()) {
                throw new IllegalArgumentException("instances 至少配置一行");
            }
            if (rows.size() > MAX_INSTANCES) {
                throw new IllegalArgumentException("instances 最多 " + MAX_INSTANCES + " 行");
            }

            Map<String, Instance> parsed = new LinkedHashMap<>();
            for (int i = 0; i < rows.size(); i++) {
                Map<String, Object> row = asMap(rows.get(i), "第 " + (i + 1) + " 行");
                String label = "第 " + (i + 1) + " 行";
                String name = requiredText(row, "name", label);
                if (!INSTANCE_NAME.matcher(name).matches()) {
                    throw new IllegalArgumentException("实例名称 " + name + " 不合法：字母、数字、_、-，1-32 位");
                }
                if (parsed.containsKey(name)) {
                    throw new IllegalArgumentException("实例名称重复：" + name);
                }
                String url = requiredText(row, "url", name);
                Instance instance = parseUrl(name, url);
                String username = text(row.get("username"));
                String password = username == null ? null : rawText(row.get("password"));
                if (username != null) {
                    secrets.add(username);
                    secrets.add(password == null ? "" : password);
                }
                String basePath = normalizePath(rawText(row.get("basePath")), true);
                boolean allowWrite = boolValue(row.get("allowWrite"), false);
                boolean insecure = boolValue(row.get("insecureSkipTlsVerify"), false);
                parsed.put(name, new Instance(name, instance.scheme, instance.authority, instance.urlPath,
                        username, password, basePath, allowWrite, insecure));
            }

            String def = text(cfg.get("defaultInstance"));
            if (def != null && !parsed.containsKey(def)) {
                throw new IllegalArgumentException("defaultInstance=" + def + " 不在 instances 中");
            }
            this.instances = Collections.unmodifiableMap(parsed);
            this.defaultInstance = def;
        } catch (RuntimeException e) {
            this.configError = "WebDAV 插件配置有误：" + safeMessage(e);
        }
    }

    @Override
    public Object execute(Map<String, Object> args) throws Exception {
        Map<String, Object> a = args == null ? Map.of() : args;
        String action = text(a.get("action"));
        if (action == null) {
            throw new IllegalArgumentException("action 必填");
        }
        if (configError != null) {
            throw new IllegalStateException(configError);
        }
        Instance instance = resolveInstance(a);
        Deadline deadline = new Deadline(CALL_BUDGET_SECONDS);
        try {
            return switch (action) {
                case "list" -> list(instance, a, deadline);
                case "stat" -> stat(instance, a, deadline);
                case "get" -> getResource(instance, a, deadline);
                case "put" -> put(instance, a, deadline);
                case "mkdir" -> mkdir(instance, a, deadline);
                case "move" -> move(instance, a, deadline, false);
                case "copy" -> move(instance, a, deadline, true);
                case "delete" -> delete(instance, a, deadline);
                default -> throw new IllegalArgumentException("不支持的 action：" + action);
            };
        } catch (ApiException | IllegalArgumentException | IllegalStateException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalStateException(safeMessage(e));
        }
    }

    // ---------------------------------------------------------------- actions

    private Map<String, Object> list(Instance in, Map<String, Object> args, Deadline deadline) {
        String path = normalizePath(rawText(args.get("path")), true);
        int offset = intArg(args, "offset", 0, 0, Integer.MAX_VALUE);
        int maxEntries = intArg(args, "maxEntries", 100, 1, 500);
        boolean detail = boolArg(args, "detail", false);
        Http http = new Http(in, deadline);
        Response response = http.send("PROPFIND", resolvePath(in, path),
                Map.of("Depth", "1", "Content-Type", "application/xml; charset=utf-8"),
                PROPFIND_BODY.getBytes(StandardCharsets.UTF_8));
        ensurePropfind("列出目录", response, path);
        List<DavEntry> all = new ArrayList<>();
        for (DavEntry entry : parseMultiStatus(response.body(), in)) {
            if (!samePath(entry.path(), path)) {
                all.add(entry);
            }
        }
        all.sort((a, b) -> a.path().compareTo(b.path()));
        int total = all.size();
        int from = Math.min(offset, total);
        int to = Math.min(from + maxEntries, total);
        List<Map<String, Object>> entries = new ArrayList<>(to - from);
        for (int i = from; i < to; i++) {
            entries.add(all.get(i).toMap(detail));
        }
        Map<String, Object> out = result();
        out.put("instance", in.name);
        out.put("path", path);
        out.put("total", total);
        out.put("offset", from);
        out.put("count", entries.size());
        out.put("entries", entries);
        out.put("hasMore", to < total);
        if (to < total) {
            out.put("nextOffset", to);
            out.put("note", "还有 " + (total - to) + " 条未返回；继续读取请传 offset=" + to);
        }
        return out;
    }

    private Map<String, Object> stat(Instance in, Map<String, Object> args, Deadline deadline) {
        String path = normalizePath(rawText(args.get("path")), true);
        Http http = new Http(in, deadline);
        Response response = http.send("PROPFIND", resolvePath(in, path),
                Map.of("Depth", "0", "Content-Type", "application/xml; charset=utf-8"),
                PROPFIND_BODY.getBytes(StandardCharsets.UTF_8));
        ensurePropfind("查看元数据", response, path);
        List<DavEntry> entries = parseMultiStatus(response.body(), in);
        DavEntry target = null;
        for (DavEntry entry : entries) {
            if (samePath(entry.path, path)) {
                target = entry;
                break;
            }
        }
        if (target == null) {
            if (entries.isEmpty()) {
                throw new ApiException(404, "资源不存在：" + path);
            }
            target = entries.get(0);
        }
        Map<String, Object> out = target.toMap();
        out.put("instance", in.name);
        return out;
    }

    private Map<String, Object> getResource(Instance in, Map<String, Object> args, Deadline deadline) throws Exception {
        String path = requirePath(args);
        int offset = intArg(args, "offset", 0, 0, Integer.MAX_VALUE);
        int length = intArg(args, "length", maxGetBytes, 1, maxGetBytes);
        boolean forceText = boolArg(args, "asText", false);
        boolean attach = boolArg(args, "attach", false);

        Http http = new Http(in, deadline);
        DavEntry meta = probe(in, path, deadline);
        if (meta.directory) {
            throw new IllegalArgumentException("目标是目录：" + path + "，请用 list 查看内容");
        }
        long totalSize = meta.size;
        String contentType = meta.contentType;
        boolean asText = forceText || looksText(contentType, path);

        if (!asText || attach) {
            return download(in, http, path, meta, contentType);
        }

        if (totalSize >= 0 && offset > totalSize) {
            throw new IllegalArgumentException("offset=" + offset + " 超出文件大小 " + totalSize);
        }
        if (totalSize >= 0 && offset == totalSize) {
            Map<String, Object> out = textBase(in, path, meta, totalSize);
            out.put("text", "");
            out.put("encoding", "utf-8");
            out.put("offset", offset);
            out.put("bytes", 0);
            out.put("truncated", false);
            return out;
        }

        long want = length;
        if (totalSize >= 0) {
            want = Math.min(length, totalSize - offset);
        }
        Map<String, String> headers = new LinkedHashMap<>();
        headers.put("Range", "bytes=" + offset + "-" + (offset + want - 1));
        StreamResult response = http.getStream(resolvePath(in, path), headers, want + 1);
        if (response.status == 200 && offset > 0) {
            throw new ApiException(200, "服务器忽略了 Range 请求；请改用 offset=0 分段读取，或传 attach=true 下载完整文件");
        }
        if (response.status != 200 && response.status != 206) {
            throw apiError("读取文件", response, path);
        }
        byte[] data = response.data;
        boolean hasMore = data.length > want;
        if (hasMore) {
            data = java.util.Arrays.copyOf(data, (int) want);
        }
        String decoded = new String(data, StandardCharsets.UTF_8);
        if (!decoded.isEmpty() && decoded.charAt(0) == '\uFEFF') {
            decoded = decoded.substring(1);
        }
        boolean truncated = totalSize >= 0
                ? offset + data.length < totalSize
                : hasMore;
        Map<String, Object> out = textBase(in, path, meta, totalSize);
        out.put("text", decoded);
        out.put("encoding", "utf-8");
        out.put("offset", offset);
        out.put("bytes", data.length);
        out.put("truncated", truncated);
        if (truncated) {
            out.put("nextOffset", offset + data.length);
        }
        return out;
    }

    private Map<String, Object> download(Instance in, Http http, String path, DavEntry meta,
                                         String contentType) throws Exception {
        if (artifactDir == null || artifactDir.isBlank()) {
            throw new IllegalStateException("当前执行环境未提供插件产出目录，无法下载文件");
        }
        if (meta.size > maxDownloadBytes) {
            throw new ApiException(0, "文件大小 " + meta.size + " 字节超过下载上限 " + maxDownloadBytes
                    + " 字节（可在插件配置中调整 maxDownloadBytes）");
        }
        String fileName = fileNameOf(path);
        Path dir = Path.of(artifactDir);
        Files.createDirectories(dir);
        Path target = uniqueTarget(dir, fileName);
        Map<String, String> headers = new LinkedHashMap<>();
        DownloadResult response = http.download(resolvePath(in, path), headers, target, maxDownloadBytes);
        if (response.status != 200 && response.status != 206) {
            Files.deleteIfExists(target);
            throw apiError("下载文件", response.toStreamResult(), path);
        }
        String mime = firstNonNull(contentType, meta.contentType, mimeOf(fileName));
        Map<String, Object> out = result();
        out.put("instance", in.name);
        out.put("path", path);
        out.put("fileName", target.getFileName().toString());
        out.put("mimeType", mime);
        out.put("size", response.bytes);
        out.put("downloaded", true);
        out.put("note", "文件已写入插件产出目录，平台会自动登记为会话附件（单文件上限 50MB）");
        return out;
    }

    private Map<String, Object> put(Instance in, Map<String, Object> args, Deadline deadline) throws Exception {
        requireWrite(in, args);
        String path = requirePath(args);
        Object rawContent = args.get("content");
        if (!(rawContent instanceof String content)) {
            throw new IllegalArgumentException("put 需要 content（UTF-8 文本）");
        }
        byte[] body = content.getBytes(StandardCharsets.UTF_8);
        if (body.length > maxPutBytes) {
            throw new IllegalArgumentException("content 为 " + body.length + " 字节，超过上限 " + maxPutBytes
                    + " 字节（可在插件配置中调整 maxPutBytes）");
        }
        String contentType = text(args.get("contentType"));
        if (contentType == null) {
            contentType = mimeOf(path);
        }
        Http http = new Http(in, deadline);
        Response response = http.send("PUT", resolvePath(in, path),
                Map.of("Content-Type", contentType + (contentType.startsWith("text/") ? "; charset=utf-8" : "")),
                body);
        if (response.status != 200 && response.status != 201 && response.status != 204) {
            throw apiError("上传文件", response, path);
        }
        Map<String, Object> out = result();
        out.put("instance", in.name);
        out.put("path", path);
        out.put("bytes", body.length);
        out.put("contentType", contentType);
        out.put("etag", response.header("ETag"));
        out.put("lastModified", response.header("Last-Modified"));
        out.put("status", response.status);
        return out;
    }

    private Map<String, Object> mkdir(Instance in, Map<String, Object> args, Deadline deadline) {
        requireWrite(in, args);
        String path = requirePath(args);
        Http http = new Http(in, deadline);
        Response response = http.send("MKCOL", resolvePath(in, path), Map.of(), null);
        if (response.status != 201 && response.status != 200) {
            if (response.status == 405) {
                throw new ApiException(405, "目录已存在或服务器不允许在此创建目录：" + path);
            }
            throw apiError("创建目录", response, path);
        }
        Map<String, Object> out = result();
        out.put("instance", in.name);
        out.put("path", path);
        out.put("created", true);
        return out;
    }

    private Map<String, Object> move(Instance in, Map<String, Object> args, Deadline deadline, boolean copy) {
        List<MoveItem> items = moveItems(args);
        boolean dryRun = boolArg(args, "dryRun", false);
        if (!dryRun) {
            requireWrite(in, args);
        }
        String action = copy ? "copy" : "move";
        Map<String, Object> out = result();
        out.put("instance", in.name);
        out.put("action", action);
        out.put("dryRun", dryRun);
        out.put("total", items.size());
        List<Map<String, Object>> rows = new ArrayList<>(items.size());
        if (dryRun) {
            for (MoveItem item : items) {
                Map<String, Object> row = new LinkedHashMap<>();
                row.put("path", item.path);
                row.put("destPath", item.destPath);
                row.put("status", "planned");
                rows.add(row);
            }
            out.put("succeeded", 0);
            out.put("failed", 0);
            out.put("items", rows);
            out.put("note", "仅校验并预览映射，未发出任何请求；确认后传 dryRun=false 且 confirm=true 执行");
            return out;
        }
        Http http = new Http(in, deadline);
        String method = copy ? "COPY" : "MOVE";
        int succeeded = 0;
        int failed = 0;
        for (MoveItem item : items) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("path", item.path);
            row.put("destPath", item.destPath);
            if (deadline.remainingMillis() <= 0) {
                row.put("status", "skipped");
                row.put("error", "本次调用时间预算已用尽，未执行");
                failed++;
                rows.add(row);
                continue;
            }
            try {
                Response response = http.send(method, resolvePath(in, item.path), Map.of(
                        "Destination", absoluteUrl(in, resolvePath(in, item.destPath)),
                        "Overwrite", item.overwrite ? "T" : "F"), null);
                if (response.status == 201 || response.status == 204 || response.status == 200) {
                    row.put("status", response.status);
                    succeeded++;
                } else if (response.status == 412) {
                    row.put("status", 412);
                    row.put("error", "目标已存在且 overwrite=false");
                    failed++;
                } else {
                    ApiException error = apiError(copy ? "复制" : "移动", response, item.path);
                    row.put("status", error.status);
                    row.put("error", error.getMessage());
                    failed++;
                }
            } catch (ApiException e) {
                row.put("status", e.status);
                row.put("error", e.getMessage());
                failed++;
            }
            rows.add(row);
        }
        out.put("succeeded", succeeded);
        out.put("failed", failed);
        out.put("items", rows);
        return out;
    }

    private Map<String, Object> delete(Instance in, Map<String, Object> args, Deadline deadline) {
        List<String> paths = deletePaths(args);
        boolean dryRun = boolArg(args, "dryRun", false);
        if (!dryRun) {
            requireWrite(in, args);
        }
        Map<String, Object> out = result();
        out.put("instance", in.name);
        out.put("dryRun", dryRun);
        out.put("planned", paths);
        if (dryRun) {
            out.put("note", "仅列出将删除的路径，未发出任何请求；确认后传 dryRun=false 且 confirm=true 执行");
            return out;
        }
        Http http = new Http(in, deadline);
        List<String> deleted = new ArrayList<>();
        List<Map<String, Object>> failed = new ArrayList<>();
        for (String path : paths) {
            try {
                Response response = http.send("DELETE", resolvePath(in, path), Map.of(), null);
                if (response.status == 200 || response.status == 204) {
                    deleted.add(path);
                } else if (response.status == 404) {
                    Map<String, Object> failure = new LinkedHashMap<>();
                    failure.put("path", path);
                    failure.put("status", 404);
                    failure.put("error", "资源不存在");
                    failed.add(failure);
                } else {
                    ApiException error = apiError("删除", response, path);
                    Map<String, Object> failure = new LinkedHashMap<>();
                    failure.put("path", path);
                    failure.put("status", error.status);
                    failure.put("error", error.getMessage());
                    failed.add(failure);
                }
            } catch (ApiException e) {
                Map<String, Object> failure = new LinkedHashMap<>();
                failure.put("path", path);
                failure.put("status", e.status);
                failure.put("error", e.getMessage());
                failed.add(failure);
            }
        }
        out.put("deleted", deleted);
        out.put("count", deleted.size());
        if (!failed.isEmpty()) {
            out.put("failed", failed);
        }
        return out;
    }

    // ---------------------------------------------------------------- helpers

    private DavEntry probe(Instance in, String path, Deadline deadline) {
        Http http = new Http(in, deadline);
        Response response = http.send("PROPFIND", resolvePath(in, path),
                Map.of("Depth", "0", "Content-Type", "application/xml; charset=utf-8"),
                PROPFIND_BODY.getBytes(StandardCharsets.UTF_8));
        ensurePropfind("读取元数据", response, path);
        List<DavEntry> entries = parseMultiStatus(response.body(), in);
        for (DavEntry entry : entries) {
            if (samePath(entry.path, path)) {
                return entry;
            }
        }
        if (entries.isEmpty()) {
            throw new ApiException(404, "资源不存在：" + path);
        }
        return entries.get(0);
    }

    private List<DavEntry> parseMultiStatus(byte[] body, Instance in) {
        Document document = Xml.parse(body);
        List<DavEntry> entries = new ArrayList<>();
        for (Element response : Xml.elements(document.getDocumentElement(), "response")) {
            Element hrefElement = Xml.first(response, "href");
            if (hrefElement == null) {
                continue;
            }
            String entryPath = relativePath(in, hrefElement.getTextContent());
            Element prop = null;
            for (Element propstat : Xml.elements(response, "propstat")) {
                Element status = Xml.first(propstat, "status");
                String statusText = status == null ? "" : status.getTextContent();
                if (statusText.contains(" 200 ")) {
                    prop = Xml.first(propstat, "prop");
                    break;
                }
            }
            if (prop == null) {
                prop = Xml.first(response, "prop");
            }
            if (prop == null) {
                prop = response;
            }
            Element resType = Xml.first(prop, "resourcetype");
            boolean directory = resType != null && Xml.first(resType, "collection") != null;
            long size = longText(Xml.text(prop, "getcontentlength"), -1L);
            String displayName = trim(Xml.text(prop, "displayname"));
            String name = displayName != null && !displayName.isEmpty() ? displayName : fileNameOf(entryPath);
            entries.add(new DavEntry(entryPath, name, directory, size,
                    trim(Xml.text(prop, "getlastmodified")),
                    trim(Xml.text(prop, "getcontenttype")),
                    trim(Xml.text(prop, "getetag"))));
        }
        return entries;
    }

    /**
     * 把服务器返回的 href 转换为相对于实例根（url + basePath）的路径。
     * href 可能是绝对 URL、绝对路径或相对路径，先统一解码再按边界剥离前缀。
     */
    private String relativePath(Instance in, String href) {
        if (href == null) {
            return "";
        }
        String rawPath = href.trim();
        try {
            URI uri = URI.create(rawPath);
            if (uri.getRawPath() != null) {
                rawPath = uri.getRawPath();
            }
        } catch (RuntimeException ignored) {
            // 非标准 href，按原值处理
        }
        String decoded = decodePath(stripSlashes(rawPath));
        String base = decodePath(stripSlashes(effectiveBase(in)));
        if (!base.isEmpty()) {
            if (decoded.equals(base)) {
                return "";
            }
            if (decoded.startsWith(base + "/")) {
                return decoded.substring(base.length() + 1);
            }
        }
        return decoded;
    }

    /** 服务器地址路径 + 实例默认目录，均以 / 分隔且无首尾斜杠。 */
    private String effectiveBase(Instance in) {
        String urlPath = stripSlashes(in.urlPath == null ? "" : in.urlPath);
        String basePath = in.basePath == null ? "" : in.basePath;
        if (urlPath.isEmpty()) {
            return basePath;
        }
        return basePath.isEmpty() ? urlPath : urlPath + "/" + basePath;
    }

    private void ensurePropfind(String action, Response response, String path) {
        if (response.status == 207 || (response.status == 200 && response.body.length > 0)) {
            return;
        }
        throw apiError(action, response, path);
    }

    private void requireWrite(Instance in, Map<String, Object> args) {
        if (!in.allowWrite) {
            throw new IllegalStateException("实例 " + in.name + " 未开启写入（allowWrite=false），已拒绝，未发出任何请求");
        }
        if (!boolArg(args, "confirm", false)) {
            throw new IllegalArgumentException("写操作需要 confirm=true：请先向用户展示路径与将执行的内容并取得明确同意");
        }
    }

    private Instance resolveInstance(Map<String, Object> args) {
        String name = text(args.get("instance"));
        if (name == null) {
            name = defaultInstance;
        }
        if (name == null && instances.size() == 1) {
            return instances.values().iterator().next();
        }
        if (name == null) {
            throw new IllegalArgumentException("instance 必填（可用：" + String.join("、", instances.keySet()) + "）");
        }
        Instance instance = instances.get(name);
        if (instance == null) {
            throw new IllegalArgumentException("未知实例：" + name + "（可用：" + String.join("、", instances.keySet()) + "）");
        }
        return instance;
    }

    private String requirePath(Map<String, Object> args) {
        String path = normalizePath(rawText(args.get("path")), true);
        if (path == null || path.isEmpty()) {
            throw new IllegalArgumentException("path 必填");
        }
        return path;
    }

    private List<String> deletePaths(Map<String, Object> args) {
        List<String> paths = new ArrayList<>();
        Object raw = args.get("paths");
        if (raw instanceof List<?> list) {
            for (Object item : list) {
                if (item == null) {
                    continue;
                }
                String path = normalizePath(String.valueOf(item), true);
                if (path != null && !path.isEmpty()) {
                    paths.add(path);
                }
            }
        } else {
            String path = normalizePath(rawText(args.get("path")), true);
            if (path != null && !path.isEmpty()) {
                paths.add(path);
            }
        }
        if (paths.isEmpty()) {
            throw new IllegalArgumentException("delete 需要 path 或 paths");
        }
        if (paths.size() > MAX_DELETE_PATHS) {
            throw new IllegalArgumentException("单次最多删除 " + MAX_DELETE_PATHS + " 个路径");
        }
        return new ArrayList<>(new LinkedHashSet<>(paths));
    }

    /**
     * 解析 move/copy 参数：单条用 path/destPath，批量用 items。整批先做结构校验，
     * 任一不合法直接拒绝，保证 dryRun 与执行都不会在部分请求后才发现参数错误。
     */
    private List<MoveItem> moveItems(Map<String, Object> args) {
        List<MoveItem> items = new ArrayList<>();
        Object raw = args.get("items");
        boolean batch = raw instanceof List<?>;
        if (batch) {
            List<?> list = (List<?>) raw;
            if (list.size() > MAX_MOVE_ITEMS) {
                throw new IllegalArgumentException("单次最多 " + MAX_MOVE_ITEMS + " 条（当前 "
                        + list.size() + " 条），请拆成多批执行");
            }
            boolean batchOverwrite = boolArg(args, "overwrite", false);
            for (int i = 0; i < list.size(); i++) {
                Map<String, Object> row = asMap(list.get(i), "items[" + i + "]");
                String path = normalizePath(rawText(row.get("path")), true);
                String destPath = normalizePath(rawText(row.get("destPath")), true);
                if (path.isEmpty()) {
                    throw new IllegalArgumentException("items[" + i + "] 缺少 path");
                }
                if (destPath.isEmpty()) {
                    throw new IllegalArgumentException("items[" + i + "] 缺少 destPath");
                }
                boolean overwrite = row.containsKey("overwrite")
                        ? boolValue(row.get("overwrite"), false)
                        : batchOverwrite;
                items.add(new MoveItem(path, destPath, overwrite));
            }
        } else {
            String path = requirePath(args);
            String destPath = normalizePath(rawText(args.get("destPath")), true);
            if (destPath.isEmpty()) {
                throw new IllegalArgumentException("destPath 必填");
            }
            items.add(new MoveItem(path, destPath, boolArg(args, "overwrite", true)));
        }
        if (items.isEmpty()) {
            throw new IllegalArgumentException("需要 items 或 path/destPath");
        }
        Set<String> sources = new LinkedHashSet<>();
        Set<String> targets = new LinkedHashSet<>();
        for (MoveItem item : items) {
            if (samePath(item.path, item.destPath)) {
                throw new IllegalArgumentException("源路径与目标路径相同：" + item.path);
            }
            if (!sources.add(stripSlashes(item.path))) {
                throw new IllegalArgumentException("批内源路径重复：" + item.path);
            }
            if (!targets.add(stripSlashes(item.destPath))) {
                throw new IllegalArgumentException("批内目标路径重复：" + item.destPath);
            }
        }
        return items;
    }

    private String resolvePath(Instance in, String path) {
        String prefix = in.basePath == null ? "" : in.basePath;
        String relative = path == null ? "" : path;
        return prefix.isEmpty() ? relative
                : (relative.isEmpty() ? prefix : prefix + "/" + relative);
    }

    /**
     * 用户输入路径：统一用 /，拒绝 .. 与控制字符，折叠多余斜杠。
     */
    private String normalizePath(String raw, boolean allowEmpty) {
        if (raw == null) {
            if (allowEmpty) {
                return "";
            }
            throw new IllegalArgumentException("path 必填");
        }
        String value = raw.trim().replace('\\', '/');
        if (value.length() > MAX_PATH_LENGTH) {
            throw new IllegalArgumentException("path 超过 " + MAX_PATH_LENGTH + " 字符上限");
        }
        List<String> parts = new ArrayList<>();
        for (String part : value.split("/")) {
            if (part.isEmpty() || ".".equals(part)) {
                continue;
            }
            if ("..".equals(part)) {
                throw new IllegalArgumentException("path 不能包含 ..");
            }
            for (int i = 0; i < part.length(); i++) {
                if (part.charAt(i) < 0x20 || part.charAt(i) == 0x7f) {
                    throw new IllegalArgumentException("path 不能包含控制字符");
                }
            }
            parts.add(part);
        }
        String normalized = String.join("/", parts);
        if (normalized.isEmpty() && !allowEmpty) {
            throw new IllegalArgumentException("path 不能为空");
        }
        return normalized;
    }

    private static boolean samePath(String left, String right) {
        return stripSlashes(left == null ? "" : left).equals(stripSlashes(right == null ? "" : right));
    }

    private Map<String, Object> textBase(Instance in, String path, DavEntry meta, long totalSize) {
        Map<String, Object> out = result();
        out.put("instance", in.name);
        out.put("path", path);
        out.put("contentType", meta.contentType);
        out.put("lastModified", meta.lastModified);
        out.put("etag", meta.etag);
        out.put("totalSize", totalSize);
        return out;
    }

    private ApiException apiError(String action, Response response, String path) {
        int status = response.status;
        String code = null;
        String message = null;
        String bodyText = response.bodyText();
        boolean html = bodyText != null && bodyText.trim().toLowerCase(Locale.ROOT).startsWith("<")
                && bodyText.toLowerCase(Locale.ROOT).contains("<html");
        if (bodyText != null && bodyText.trim().startsWith("<") && !html) {
            try {
                Document document = Xml.parse(response.body);
                message = trim(Xml.text(document.getDocumentElement(), "message"));
                if (message == null) {
                    message = trim(Xml.text(document.getDocumentElement(), "exception"));
                }
            } catch (RuntimeException ignored) {
                // 非标准 XML 错误体
            }
        }

        String hint;
        if (status == 301 || status == 302 || status == 303 || status == 307 || status == 308) {
            String location = response.header("Location");
            hint = "服务器要求重定向" + (location == null ? "" : "到 " + abbreviate(location, 200))
                    + "：请把实例 url 改为最终地址（不要依赖自动跟随）";
        } else if (status == 401) {
            hint = "认证失败：检查用户名/密码；Nextcloud、坚果云请在「安全」中生成应用密码，不要使用登录主密码";
        } else if (status == 403) {
            hint = "没有权限访问该路径；确认账号对该目录有读/写权限";
        } else if (status == 404) {
            hint = "资源不存在：" + path;
        } else if (status == 405) {
            hint = "服务器不允许该操作（如目录已存在、目标类型不匹配）";
        } else if (status == 409) {
            hint = "父目录不存在或目标状态冲突；请先 mkdir 创建父目录";
        } else if (status == 412) {
            hint = "目标已存在且 overwrite=false，或前置条件不满足";
        } else if (status == 423) {
            hint = "资源被锁定（可能正被 Office/客户端编辑）；稍后重试或先解除锁";
        } else if (status == 507) {
            hint = "服务器存储空间不足";
        } else if (status >= 500) {
            hint = "WebDAV 服务端错误（" + status + "）";
        } else {
            hint = "请求失败（HTTP " + status + "）";
        }

        StringBuilder sb = new StringBuilder(action).append("失败：").append(hint);
        if (message != null && !message.isBlank() && !message.equals(hint)) {
            sb.append("；服务端说明：").append(abbreviate(message, 300));
        }
        if (html) {
            Matcher matcher = HTML_TITLE.matcher(bodyText);
            if (matcher.find()) {
                sb.append("；页面标题：").append(abbreviate(matcher.group(1).trim(), 200));
            }
        }
        return new ApiException(status, redact(sb.toString()));
    }

    private ApiException apiError(String action, StreamResult response, String path) {
        Response asResponse = new Response(response.status, response.headers, response.data);
        return apiError(action, asResponse, path);
    }

    private String redact(String message) {
        if (message == null) {
            return "";
        }
        String out = message;
        List<String> sorted = new ArrayList<>(secrets);
        sorted.sort((a, b) -> Integer.compare(b.length(), a.length()));
        for (String secret : sorted) {
            if (secret != null && !secret.isEmpty()) {
                out = out.replace(secret, "***");
            }
        }
        out = out.replaceAll("(?i)(Authorization: Basic )[A-Za-z0-9+/=]+", "$1***");
        return out;
    }

    private String safeMessage(Throwable error) {
        String message = error.getMessage();
        if (message == null || message.isBlank()) {
            message = error.getClass().getSimpleName();
        }
        return redact(message).replaceAll("\\s+", " ").trim();
    }

    private void log(String message) {
        if (debug) {
            System.err.println("[webdav] " + redact(message));
        }
    }

    private Instance parseUrl(String name, String url) {
        String value = url.trim();
        if (value.contains("?") || value.contains("#")) {
            throw new IllegalArgumentException("实例 " + name + " 的 url 不能带查询参数或 #");
        }
        URI uri;
        try {
            uri = URI.create(value);
        } catch (RuntimeException e) {
            throw new IllegalArgumentException("实例 " + name + " 的 url 不合法：" + value);
        }
        String scheme = uri.getScheme();
        if (scheme == null || (!"https".equalsIgnoreCase(scheme) && !"http".equalsIgnoreCase(scheme))) {
            throw new IllegalArgumentException("实例 " + name + " 的 url 必须以 https:// 或 http:// 开头");
        }
        scheme = scheme.toLowerCase(Locale.ROOT);
        if ("http".equals(scheme) && !allowHttpEndpoint) {
            throw new IllegalArgumentException("实例 " + name + " 使用 http:// 需要开启 allowHttpEndpoint"
                    + "（密码会以明文传输，生产环境请改用 https）");
        }
        if (uri.getHost() == null || uri.getHost().isBlank()) {
            throw new IllegalArgumentException("实例 " + name + " 的 url 缺少主机名");
        }
        if (uri.getUserInfo() != null) {
            throw new IllegalArgumentException("实例 " + name + " 的 url 不能包含用户名密码，请填到 username/password 列");
        }
        String authority = uri.getRawAuthority();
        String rawPath = uri.getRawPath() == null ? "" : uri.getRawPath();
        while (rawPath.endsWith("/")) {
            rawPath = rawPath.substring(0, rawPath.length() - 1);
        }
        return new Instance(name, scheme, authority, rawPath, null, null, "", false, false);
    }

    private String absoluteUrl(Instance in, String path) {
        String base = stripSlashes(in.urlPath == null ? "" : in.urlPath);
        StringBuilder sb = new StringBuilder(in.scheme).append("://").append(in.authority);
        if (!base.isEmpty()) {
            sb.append('/').append(encodePath(base));
        }
        String encodedPath = encodePath(path);
        sb.append(encodedPath.isEmpty() ? "/" : "/" + encodedPath);
        return sb.toString();
    }

    private Path uniqueTarget(Path dir, String fileName) {
        Path target = dir.resolve(fileName);
        if (!Files.exists(target)) {
            return target;
        }
        String stem = fileName;
        String ext = "";
        int dot = fileName.lastIndexOf('.');
        if (dot > 0) {
            stem = fileName.substring(0, dot);
            ext = fileName.substring(dot);
        }
        for (int i = 2; ; i++) {
            Path candidate = dir.resolve(stem + "-" + i + ext);
            if (!Files.exists(candidate)) {
                return candidate;
            }
        }
    }

    private static String fileNameOf(String path) {
        if (path == null) {
            return "download";
        }
        String value = stripSlashes(path);
        int slash = value.lastIndexOf('/');
        String name = slash >= 0 ? value.substring(slash + 1) : value;
        if (name.isBlank()) {
            return "download";
        }
        StringBuilder sb = new StringBuilder(name.length());
        for (int i = 0; i < name.length(); i++) {
            char c = name.charAt(i);
            if (c < 0x20 || c == 0x7f || "<>:\"|?*".indexOf(c) >= 0 || c == '\\') {
                sb.append('_');
            } else {
                sb.append(c);
            }
        }
        String safe = sb.toString().trim();
        if (safe.isEmpty() || ".".equals(safe) || "..".equals(safe)) {
            return "download";
        }
        if (safe.length() > 120) {
            int dot = safe.lastIndexOf('.');
            String ext = dot > 0 ? safe.substring(dot) : "";
            safe = safe.substring(0, Math.max(1, 120 - ext.length())) + ext;
        }
        return safe;
    }

    private static String stripSlashes(String value) {
        String out = value == null ? "" : value.trim();
        while (out.startsWith("/")) {
            out = out.substring(1);
        }
        while (out.endsWith("/")) {
            out = out.substring(0, out.length() - 1);
        }
        return out;
    }

    private static String decodePath(String rawPath) {
        if (rawPath == null || rawPath.isEmpty()) {
            return "";
        }
        String[] parts = rawPath.split("/", -1);
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < parts.length; i++) {
            if (i > 0) {
                sb.append('/');
            }
            sb.append(decodeSegment(parts[i]));
        }
        return sb.toString();
    }

    private static String decodeSegment(String segment) {
        if (segment.indexOf('%') < 0 && segment.indexOf('+') < 0) {
            return segment;
        }
        try {
            return URLDecoder.decode(segment.replace("+", "%2B"), StandardCharsets.UTF_8);
        } catch (IllegalArgumentException e) {
            return segment;
        }
    }

    private static String encodePath(String path) {
        if (path == null || path.isEmpty()) {
            return "";
        }
        String[] parts = path.split("/", -1);
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < parts.length; i++) {
            if (i > 0) {
                sb.append('/');
            }
            sb.append(Uri.encode(parts[i]));
        }
        return sb.toString();
    }

    private static boolean looksText(String contentType, String path) {
        if (contentType != null) {
            String type = contentType.toLowerCase(Locale.ROOT);
            if (type.startsWith("text/") || type.contains("json") || type.contains("xml")
                    || type.contains("csv") || type.contains("javascript") || type.contains("yaml")) {
                return true;
            }
        }
        return TEXT_EXTENSIONS.contains(extension(path));
    }

    private static String extension(String path) {
        if (path == null) {
            return "";
        }
        String name = path;
        int slash = Math.max(name.lastIndexOf('/'), name.lastIndexOf('\\'));
        if (slash >= 0) {
            name = name.substring(slash + 1);
        }
        int dot = name.lastIndexOf('.');
        if (dot < 0 || dot == name.length() - 1) {
            return "";
        }
        return name.substring(dot + 1).toLowerCase(Locale.ROOT);
    }

    private static String mimeOf(String path) {
        return switch (extension(path)) {
            case "txt", "log", "md", "csv", "ini", "conf", "properties", "yml", "yaml", "sh", "sql" -> "text/plain";
            case "json" -> "application/json";
            case "xml" -> "application/xml";
            case "html", "htm" -> "text/html";
            case "pdf" -> "application/pdf";
            case "png" -> "image/png";
            case "jpg", "jpeg" -> "image/jpeg";
            case "gif" -> "image/gif";
            case "svg" -> "image/svg+xml";
            case "zip" -> "application/zip";
            case "gz" -> "application/gzip";
            case "tar" -> "application/x-tar";
            default -> "application/octet-stream";
        };
    }

    private static byte[] readLimited(InputStream input, long limit) throws Exception {
        if (input == null) {
            return new byte[0];
        }
        try (InputStream in = input; ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            byte[] buffer = new byte[8192];
            int read;
            long total = 0;
            while ((read = in.read(buffer)) != -1) {
                total += read;
                if (total > limit) {
                    throw new ApiException(0, "响应超过 " + (limit / 1024 / 1024) + "MB 上限");
                }
                out.write(buffer, 0, read);
            }
            return out.toByteArray();
        }
    }

    private static Map<String, Object> result() {
        return new LinkedHashMap<>();
    }

    private static Map<String, Object> asMap(Object raw, String label) {
        if (!(raw instanceof Map<?, ?> map)) {
            throw new IllegalArgumentException(label + " 必须是对象");
        }
        Map<String, Object> out = new LinkedHashMap<>();
        for (Map.Entry<?, ?> entry : map.entrySet()) {
            if (entry.getKey() != null) {
                out.put(String.valueOf(entry.getKey()), entry.getValue());
            }
        }
        return out;
    }

    private static String requiredText(Map<String, Object> row, String field, String owner) {
        String value = text(row.get(field));
        if (value == null) {
            throw new IllegalArgumentException(owner + " 缺少 " + field);
        }
        return value;
    }

    private static String text(Object raw) {
        if (raw == null) {
            return null;
        }
        String value = String.valueOf(raw).trim();
        return value.isEmpty() ? null : value;
    }

    private static String rawText(Object raw) {
        if (raw == null) {
            return null;
        }
        return String.valueOf(raw);
    }

    private static String trim(String value) {
        return value == null ? null : value.trim();
    }

    private static String firstNonNull(String... values) {
        for (String value : values) {
            if (value != null && !value.isBlank()) {
                return value;
            }
        }
        return null;
    }

    private static String abbreviate(String value, int max) {
        if (value == null) {
            return "";
        }
        String single = value.replaceAll("\\s+", " ").trim();
        return single.length() <= max ? single : single.substring(0, max) + "...";
    }

    private static boolean boolValue(Object raw, boolean defaultValue) {
        if (raw == null) {
            return defaultValue;
        }
        if (raw instanceof Boolean bool) {
            return bool;
        }
        String value = String.valueOf(raw).trim().toLowerCase(Locale.ROOT);
        if (value.isEmpty()) {
            return defaultValue;
        }
        if ("true".equals(value) || "1".equals(value) || "yes".equals(value)) {
            return true;
        }
        if ("false".equals(value) || "0".equals(value) || "no".equals(value)) {
            return false;
        }
        throw new IllegalArgumentException("布尔值不合法：" + raw);
    }

    private static boolean boolArg(Map<String, Object> args, String field, boolean defaultValue) {
        return boolValue(args.get(field), defaultValue);
    }

    private static int intValue(Object raw, int defaultValue, int min, int max, String name) {
        if (raw == null) {
            return defaultValue;
        }
        int value;
        try {
            value = raw instanceof Number number ? number.intValue() : Integer.parseInt(String.valueOf(raw).trim());
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException(name + " 必须是整数：" + raw);
        }
        if (value < min || value > max) {
            throw new IllegalArgumentException(name + " 必须在 " + min + "-" + max + " 之间：" + value);
        }
        return value;
    }

    private static int intArg(Map<String, Object> args, String field, int defaultValue, int min, int max) {
        return intValue(args.get(field), defaultValue, min, max, field);
    }

    private static long longText(String raw, long defaultValue) {
        if (raw == null || raw.isBlank()) {
            return defaultValue;
        }
        try {
            return Long.parseLong(raw.trim());
        } catch (NumberFormatException e) {
            return defaultValue;
        }
    }

    // ---------------------------------------------------------------- nested

    /**
     * @param urlPath  服务器地址中的路径部分（URL 已剥离末尾斜杠）
     * @param basePath 实例配置的默认目录，相对于 urlPath，可为空
     */
    private record Instance(String name, String scheme, String authority, String urlPath,
                            String username, String password, String basePath,
                            boolean allowWrite, boolean insecure) {
    }

    private record DavEntry(String path, String name, boolean directory, long size,
                            String lastModified, String contentType, String etag) {
        Map<String, Object> toMap(boolean detail) {
            Map<String, Object> out = result();
            if (detail) {
                out.put("path", path);
            }
            out.put("name", name);
            out.put("isDirectory", directory);
            if (!directory && size >= 0) {
                out.put("size", size);
            }
            if (lastModified != null && !lastModified.isEmpty()) {
                out.put("lastModified", lastModified);
            }
            if (detail && contentType != null && !contentType.isEmpty()) {
                out.put("contentType", contentType);
            }
            if (detail && etag != null && !etag.isEmpty()) {
                out.put("etag", etag);
            }
            return out;
        }

        Map<String, Object> toMap() {
            return toMap(true);
        }
    }

    private record MoveItem(String path, String destPath, boolean overwrite) {
    }

    private static final class Deadline {
        private final long endNanos;

        Deadline(long seconds) {
            this.endNanos = System.nanoTime() + seconds * 1_000_000_000L;
        }

        long remainingMillis() {
            return Math.max(0L, (endNanos - System.nanoTime()) / 1_000_000L);
        }
    }

    private static final class ApiException extends RuntimeException {
        private static final long serialVersionUID = 1L;
        private final int status;

        ApiException(int status, String message) {
            super(message);
            this.status = status;
        }
    }

    private record Response(int status, Map<String, List<String>> headers, byte[] body) {
        String header(String name) {
            if (headers == null || name == null) {
                return null;
            }
            for (Map.Entry<String, List<String>> entry : headers.entrySet()) {
                if (entry.getKey() != null && entry.getKey().equalsIgnoreCase(name)
                        && entry.getValue() != null && !entry.getValue().isEmpty()) {
                    return entry.getValue().get(0);
                }
            }
            return null;
        }

        String bodyText() {
            return body == null ? null : new String(body, StandardCharsets.UTF_8);
        }
    }

    private static final class StreamResult {
        private final int status;
        private final Map<String, List<String>> headers;
        private final byte[] data;

        StreamResult(int status, Map<String, List<String>> headers, byte[] data) {
            this.status = status;
            this.headers = headers;
            this.data = data;
        }
    }

    private static final class DownloadResult {
        private final int status;
        private final Map<String, List<String>> headers;
        private final long bytes;
        private final byte[] errorBody;

        DownloadResult(int status, Map<String, List<String>> headers, long bytes, byte[] errorBody) {
            this.status = status;
            this.headers = headers;
            this.bytes = bytes;
            this.errorBody = errorBody;
        }

        StreamResult toStreamResult() {
            return new StreamResult(status, headers, errorBody == null ? new byte[0] : errorBody);
        }
    }

    /**
     * 所有请求共用：Basic 认证、不跟随重定向、固定超时、可选跳过 TLS 校验。
     */
    private final class Http {
        private final Instance in;
        private final Deadline deadline;
        private final HttpClient client;

        Http(Instance in, Deadline deadline) {
            this.in = in;
            this.deadline = deadline;
            this.client = buildClient(in);
        }

        Response send(String method, String encodedPath, Map<String, String> extra, byte[] body) {
            HttpRequest request = request(method, encodedPath, extra, body);
            long started = System.nanoTime();
            try {
                HttpResponse<InputStream> response = client.send(request, HttpResponse.BodyHandlers.ofInputStream());
                byte[] data;
                try (InputStream input = response.body()) {
                    data = response.statusCode() >= 400
                            ? readUpTo(input, 64 * 1024)
                            : readLimited(input, MAX_RESPONSE_BYTES);
                }
                Map<String, List<String>> headers = response.headers().map();
                long elapsed = (System.nanoTime() - started) / 1_000_000L;
                log(method + " " + encodedPath + " -> " + response.statusCode()
                        + " (" + elapsed + "ms, " + data.length + "B)");
                return new Response(response.statusCode(), headers, data);
            } catch (java.net.http.HttpTimeoutException e) {
                throw new ApiException(0, redact("WebDAV 请求超时（" + method + " " + encodedPath
                        + "）：检查网络连通性或提高 requestTimeoutSeconds"));
            } catch (javax.net.ssl.SSLException e) {
                throw new ApiException(0, redact("TLS 握手失败（" + in.name + "）：确认 url 使用 https 且证书有效；"
                        + "自签名证书可在实例上开启 insecureSkipTlsVerify"));
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new ApiException(0, "WebDAV 请求被中断");
            } catch (Exception e) {
                throw new ApiException(0, redact("WebDAV 网络请求失败（" + method + " " + encodedPath + "）："
                        + safeMessage(e)));
            }
        }

        StreamResult getStream(String encodedPath, Map<String, String> extra, long limit) {
            HttpRequest request = request("GET", encodedPath, extra, null);
            try {
                HttpResponse<InputStream> response = client.send(request, HttpResponse.BodyHandlers.ofInputStream());
                Map<String, List<String>> headers = response.headers().map();
                try (InputStream input = response.body()) {
                    byte[] data = response.statusCode() >= 400
                            ? readUpTo(input, 64 * 1024)
                            : readUpTo(input, limit);
                    return new StreamResult(response.statusCode(), headers, data);
                }
            } catch (java.net.http.HttpTimeoutException e) {
                throw new ApiException(0, redact("下载超时（" + encodedPath + "）：检查网络或提高 requestTimeoutSeconds"));
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new ApiException(0, "下载被中断");
            } catch (Exception e) {
                throw new ApiException(0, redact("下载失败（" + encodedPath + "）：" + safeMessage(e)));
            }
        }

        DownloadResult download(String encodedPath, Map<String, String> extra, Path target, long limit) {
            HttpRequest request = request("GET", encodedPath, extra, null);
            long started = System.nanoTime();
            boolean ok = false;
            try {
                HttpResponse<InputStream> response = client.send(request, HttpResponse.BodyHandlers.ofInputStream());
                int status = response.statusCode();
                Map<String, List<String>> headers = response.headers().map();
                if (status >= 400) {
                    byte[] errorBody;
                    try (InputStream input = response.body()) {
                        errorBody = readUpTo(input, 64 * 1024);
                    }
                    return new DownloadResult(status, headers, 0, errorBody);
                }
                long total = 0;
                try (InputStream input = response.body();
                     OutputStream output = Files.newOutputStream(target, StandardOpenOption.CREATE_NEW)) {
                    byte[] buffer = new byte[8192];
                    int read;
                    while ((read = input.read(buffer)) != -1) {
                        total += read;
                        if (total > limit) {
                            throw new ApiException(0, "文件超过下载上限 " + limit + " 字节（可在插件配置中调整 maxDownloadBytes）");
                        }
                        output.write(buffer, 0, read);
                    }
                }
                ok = true;
                long elapsed = (System.nanoTime() - started) / 1_000_000L;
                log("GET " + encodedPath + " -> " + status + " (" + elapsed + "ms, " + total + "B)");
                return new DownloadResult(status, headers, total, new byte[0]);
            } catch (ApiException e) {
                throw e;
            } catch (java.net.http.HttpTimeoutException e) {
                throw new ApiException(0, redact("下载超时（" + encodedPath + "）：检查网络或提高 requestTimeoutSeconds"));
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new ApiException(0, "下载被中断");
            } catch (Exception e) {
                throw new ApiException(0, redact("下载失败（" + encodedPath + "）：" + safeMessage(e)));
            } finally {
                if (!ok) {
                    try {
                        Files.deleteIfExists(target);
                    } catch (Exception ignored) {
                        // 清理失败不影响错误返回
                    }
                }
            }
        }

        private HttpRequest request(String method, String encodedPath, Map<String, String> extra, byte[] body) {
            String base = stripSlashes(in.urlPath == null ? "" : in.urlPath);
            StringBuilder raw = new StringBuilder(in.scheme).append("://").append(in.authority);
            if (!base.isEmpty()) {
                raw.append('/').append(encodePath(base));
            }
            // 目录请求统一带结尾斜杠，避免部分服务器 301 到斜杠地址
            raw.append(encodedPath == null || encodedPath.isEmpty() ? "/" : "/" + encodePath(encodedPath));
            URI uri = URI.create(raw.toString());
            long remaining = deadline.remainingMillis();
            long timeout = Math.max(1000L, Math.min(requestTimeoutSeconds * 1000L, remaining));
            HttpRequest.Builder builder = HttpRequest.newBuilder(uri)
                    .timeout(Duration.ofMillis(timeout))
                    .header("Accept-Encoding", "identity");
            if (in.username != null) {
                String token = Base64.getEncoder().encodeToString(
                        (in.username + ":" + (in.password == null ? "" : in.password))
                                .getBytes(StandardCharsets.UTF_8));
                builder.header("Authorization", "Basic " + token);
            }
            if (extra != null) {
                for (Map.Entry<String, String> entry : extra.entrySet()) {
                    if (entry.getKey() != null && entry.getValue() != null) {
                        builder.header(entry.getKey(), entry.getValue());
                    }
                }
            }
            return builder.method(method, body == null
                    ? HttpRequest.BodyPublishers.noBody()
                    : HttpRequest.BodyPublishers.ofByteArray(body)).build();
        }

        private HttpClient buildClient(Instance in) {
            HttpClient.Builder builder = HttpClient.newBuilder()
                    .connectTimeout(Duration.ofSeconds(Math.max(1, requestTimeoutSeconds)))
                    .followRedirects(HttpClient.Redirect.NEVER);
            if (in.insecure) {
                try {
                    SSLContext context = SSLContext.getInstance("TLS");
                    context.init(null, new TrustManager[]{new TrustAllManager()}, new SecureRandom());
                    SSLParameters parameters = new SSLParameters();
                    parameters.setEndpointIdentificationAlgorithm(null);
                    builder.sslContext(context).sslParameters(parameters);
                } catch (Exception e) {
                    throw new IllegalStateException("初始化跳过 TLS 校验失败：" + e.getMessage(), e);
                }
            }
            return builder.build();
        }
    }

    private static byte[] readUpTo(InputStream input, long limit) throws Exception {
        try (InputStream in = input; ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            byte[] buffer = new byte[8192];
            int read;
            long total = 0;
            while (total < limit && (read = in.read(buffer, 0, (int) Math.min(buffer.length, limit - total))) != -1) {
                total += read;
                out.write(buffer, 0, read);
            }
            return out.toByteArray();
        }
    }

    private static final class TrustAllManager implements X509TrustManager {
        @Override
        public void checkClientTrusted(X509Certificate[] chain, String authType) {
        }

        @Override
        public void checkServerTrusted(X509Certificate[] chain, String authType) {
        }

        @Override
        public X509Certificate[] getAcceptedIssuers() {
            return new X509Certificate[0];
        }
    }

    private static final class Uri {
        private static final char[] HEX = "0123456789ABCDEF".toCharArray();

        static String encode(String value) {
            if (value == null) {
                return "";
            }
            byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
            StringBuilder sb = new StringBuilder(bytes.length * 3);
            for (byte raw : bytes) {
                int c = raw & 0xff;
                if ((c >= 'A' && c <= 'Z') || (c >= 'a' && c <= 'z') || (c >= '0' && c <= '9')
                        || c == '-' || c == '_' || c == '.' || c == '~') {
                    sb.append((char) c);
                } else {
                    sb.append('%').append(HEX[c >> 4]).append(HEX[c & 0xf]);
                }
            }
            return sb.toString();
        }
    }

    private static final class Xml {
        static Document parse(byte[] body) {
            if (body == null || body.length == 0) {
                throw new IllegalStateException("WebDAV 返回了空响应");
            }
            try {
                DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
                factory.setNamespaceAware(true);
                trySetFeature(factory, "http://apache.org/xml/features/disallow-doctype-decl", true);
                trySetFeature(factory, "http://xml.org/sax/features/external-general-entities", false);
                trySetFeature(factory, "http://xml.org/sax/features/external-parameter-entities", false);
                factory.setExpandEntityReferences(false);
                DocumentBuilder builder = factory.newDocumentBuilder();
                return builder.parse(new ByteArrayInputStream(body));
            } catch (Exception e) {
                throw new IllegalStateException("XML 解析失败：" + e.getMessage(), e);
            }
        }

        private static void trySetFeature(DocumentBuilderFactory factory, String feature, boolean value) {
            try {
                factory.setFeature(feature, value);
            } catch (Exception ignored) {
                // 部分 JDK 实现不支持，保持默认安全配置
            }
        }

        /** 所有后代元素中 localName 匹配的项 */
        static List<Element> elements(Element parent, String localName) {
            List<Element> list = new ArrayList<>();
            if (parent == null) {
                return list;
            }
            NodeList all = parent.getElementsByTagNameNS("*", localName);
            for (int i = 0; i < all.getLength(); i++) {
                Node node = all.item(i);
                if (node.getNodeType() == Node.ELEMENT_NODE) {
                    list.add((Element) node);
                }
            }
            return list;
        }

        /** 直接子元素中 localName 匹配的第一项 */
        static Element first(Element parent, String localName) {
            if (parent == null) {
                return null;
            }
            for (Node node = parent.getFirstChild(); node != null; node = node.getNextSibling()) {
                if (node.getNodeType() == Node.ELEMENT_NODE
                        && localName.equals(node.getLocalName())) {
                    return (Element) node;
                }
            }
            return null;
        }

        static String text(Element parent, String localName) {
            Element element = first(parent, localName);
            return element == null ? null : element.getTextContent();
        }
    }
}
