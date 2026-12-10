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

package cn.xjbpm.rule.plugin.s3;

import cn.xjbpm.rule.plugin.api.PluginTool;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.Node;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import javax.xml.parsers.DocumentBuilder;
import javax.xml.parsers.DocumentBuilderFactory;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.SocketTimeoutException;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.zip.GZIPInputStream;
import javax.net.ssl.SSLException;

/**
 * S3 兼容对象存储工具：阿里云 OSS / 腾讯云 COS / AWS S3 / 京东云 OSS / 自定义 S3。
 * <p>
 * 只依赖 JDK：SigV4 用 javax.crypto.Mac 自实现，XML 用 DOM 解析。
 * 读取 action 不改变远端状态；写入 action 需要实例 allowWrite=true 且调用方传 confirm=true。
 */
public class ObjectTool implements PluginTool {

    private static final String ALGORITHM = "AWS4-HMAC-SHA256";
    private static final String SERVICE = "s3";
    private static final String EMPTY_SHA256 =
            "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855";
    private static final int MAX_RESPONSE_BYTES = 8 * 1024 * 1024;
    private static final int MAX_DELETE_KEYS = 20;
    private static final int MAX_INSTANCES = 10;
    private static final long CALL_BUDGET_SECONDS = 20L;

    private static final DateTimeFormatter AMZ_DATE =
            DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss'Z'").withZone(ZoneOffset.UTC);

    private static final java.util.regex.Pattern INSTANCE_NAME =
            java.util.regex.Pattern.compile("^[A-Za-z0-9_-]{1,32}$");
    private static final java.util.regex.Pattern REGION =
            java.util.regex.Pattern.compile("^[a-z0-9][a-z0-9-]{0,31}$");
    private static final java.util.regex.Pattern HOST =
            java.util.regex.Pattern.compile("^[a-z0-9]([a-z0-9-]{0,61}[a-z0-9])?(\\.[a-z0-9]([a-z0-9-]{0,61}[a-z0-9])?)*(?::\\d{1,5})?$");
    private static final java.util.regex.Pattern BUCKET =
            java.util.regex.Pattern.compile("^[a-z0-9][a-z0-9.-]{1,61}[a-z0-9]$");
    private static final java.util.regex.Pattern HTML_TITLE =
            java.util.regex.Pattern.compile("<title[^>]*>(.*?)</title>", java.util.regex.Pattern.CASE_INSENSITIVE
                    | java.util.regex.Pattern.DOTALL);

    private static final Set<String> TEXT_EXTENSIONS = Set.of(
            "txt", "log", "md", "json", "xml", "csv", "yml", "yaml", "ini", "conf",
            "properties", "html", "htm", "js", "mjs", "ts", "java", "py", "sql", "sh", "bat", "ps1");

    private static final Map<String, String> MIME_TYPES = Map.ofEntries(
            Map.entry("txt", "text/plain; charset=utf-8"),
            Map.entry("log", "text/plain; charset=utf-8"),
            Map.entry("md", "text/markdown; charset=utf-8"),
            Map.entry("json", "application/json"),
            Map.entry("xml", "application/xml"),
            Map.entry("csv", "text/csv; charset=utf-8"),
            Map.entry("yml", "application/yaml"),
            Map.entry("yaml", "application/yaml"),
            Map.entry("html", "text/html; charset=utf-8"),
            Map.entry("htm", "text/html; charset=utf-8"),
            Map.entry("js", "text/javascript"),
            Map.entry("css", "text/css"),
            Map.entry("pdf", "application/pdf"),
            Map.entry("png", "image/png"),
            Map.entry("jpg", "image/jpeg"),
            Map.entry("jpeg", "image/jpeg"),
            Map.entry("gif", "image/gif"),
            Map.entry("webp", "image/webp"),
            Map.entry("svg", "image/svg+xml"),
            Map.entry("zip", "application/zip"),
            Map.entry("gz", "application/gzip"),
            Map.entry("tar", "application/x-tar"));

    private Map<String, Instance> instances = Map.of();
    private String defaultInstance;
    private String configError;
    private int requestTimeoutSeconds = 10;
    private int presignExpiresSeconds = 600;
    private int maxGetBytes = 65536;
    private int maxPutBytes = 262144;
    private boolean allowHttpEndpoint;
    private boolean debug;
    private final List<String> secrets = new ArrayList<>();

    @Override
    public void configure(Map<String, Object> config) {
        Map<String, Object> cfg = config == null ? Map.of() : config;
        this.configError = null;
        this.instances = Map.of();
        this.defaultInstance = null;
        this.requestTimeoutSeconds = 10;
        this.presignExpiresSeconds = 600;
        this.maxGetBytes = 65536;
        this.maxPutBytes = 262144;
        this.allowHttpEndpoint = false;
        this.debug = false;
        this.secrets.clear();

        try {
            this.requestTimeoutSeconds = intValue(cfg.get("requestTimeoutSeconds"), 10, 3, 30, "requestTimeoutSeconds");
            this.presignExpiresSeconds = intValue(cfg.get("presignExpiresSeconds"), 600, 60, 3600, "presignExpiresSeconds");
            this.maxGetBytes = intValue(cfg.get("maxGetBytes"), 65536, 1024, 1048576, "maxGetBytes");
            this.maxPutBytes = intValue(cfg.get("maxPutBytes"), 262144, 1024, 2097152, "maxPutBytes");
            this.allowHttpEndpoint = boolValue(cfg.get("allowHttpEndpoint"), false);
            this.debug = boolValue(cfg.get("debug"), false);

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
                String rowLabel = "第 " + (i + 1) + " 行";
                String name = requiredText(row, "name", rowLabel);
                if (!INSTANCE_NAME.matcher(name).matches()) {
                    throw new IllegalArgumentException("实例名称 " + name + " 不合法：字母、数字、_、-，1-32 位");
                }
                if (parsed.containsKey(name)) {
                    throw new IllegalArgumentException("实例名称重复：" + name);
                }
                String providerText = requiredText(row, "provider", name);
                Provider provider = Provider.parse(providerText);
                String region = requiredText(row, "region", name);
                if (!REGION.matcher(region).matches()) {
                    throw new IllegalArgumentException("实例 " + name + " 的 region 不合法：" + region);
                }
                String accessKeyId = requiredText(row, "accessKeyId", name);
                String accessKeySecret = requiredText(row, "accessKeySecret", name);
                String sessionToken = text(row.get("sessionToken"));
                secrets.add(accessKeySecret);
                secrets.add(accessKeyId);
                if (sessionToken != null) {
                    secrets.add(sessionToken);
                }

                String scheme = "https";
                String endpoint = text(row.get("endpoint"));
                if (endpoint == null) {
                    if (provider == Provider.CUSTOM) {
                        throw new IllegalArgumentException("实例 " + name + " 的 provider=custom，必须填写 endpoint");
                    }
                    endpoint = provider.endpointFor(region);
                } else {
                    String lower = endpoint.toLowerCase(Locale.ROOT);
                    if (lower.startsWith("http://")) {
                        if (!allowHttpEndpoint) {
                            throw new IllegalArgumentException("实例 " + name + " 的 endpoint 不允许 http://；如为本地测试请开启 allowHttpEndpoint");
                        }
                        if (provider != Provider.CUSTOM) {
                            throw new IllegalArgumentException("allowHttpEndpoint 仅对 provider=custom 生效");
                        }
                        String rest = lower.substring("http://".length());
                        if (!rest.startsWith("127.0.0.1:") && !rest.startsWith("localhost:")) {
                            throw new IllegalArgumentException("http endpoint 只允许 127.0.0.1 或 localhost");
                        }
                        scheme = "http";
                        endpoint = rest;
                    } else if (lower.contains("://") || lower.contains("/") || lower.contains("?")
                            || lower.contains("#") || lower.contains(" ")) {
                        throw new IllegalArgumentException("实例 " + name + " 的 endpoint 只能是 host（可带端口），不要带 scheme、路径或空格");
                    } else {
                        endpoint = lower;
                    }
                }
                if (!HOST.matcher(endpoint).matches()) {
                    throw new IllegalArgumentException("实例 " + name + " 的 endpoint 不合法：" + endpoint);
                }
                String hostOnly = endpoint.contains(":") ? endpoint.substring(0, endpoint.indexOf(':')) : endpoint;
                if (!"http".equals(scheme) && hostOnly.matches("\\d{1,3}(\\.\\d{1,3}){3}")) {
                    throw new IllegalArgumentException("实例 " + name + " 的 endpoint 不能是裸 IP，请使用域名"
                            + "（本地测试请开启 allowHttpEndpoint 并使用 http://127.0.0.1:端口）");
                }
                provider.validateEndpoint(name, hostOnly);

                String style = text(row.get("addressingStyle"));
                boolean virtual;
                if (style == null) {
                    virtual = provider.defaultVirtual();
                } else if ("virtual".equalsIgnoreCase(style)) {
                    virtual = true;
                } else if ("path".equalsIgnoreCase(style)) {
                    virtual = false;
                } else {
                    throw new IllegalArgumentException("实例 " + name + " 的 addressingStyle 只能是 virtual 或 path");
                }
                if (provider == Provider.ALIYUN && !virtual) {
                    throw new IllegalArgumentException("阿里云 OSS 的 S3 接口只支持 virtual-hosted；请删掉 addressingStyle=path");
                }

                boolean allowWrite = boolValue(row.get("allowWrite"), false);
                parsed.put(name, new Instance(name, provider, region, endpoint, "http".equals(scheme),
                        accessKeyId, accessKeySecret, sessionToken, virtual, allowWrite));
            }

            String def = text(cfg.get("defaultInstance"));
            if (def != null && !parsed.containsKey(def)) {
                throw new IllegalArgumentException("defaultInstance=" + def + " 不在 instances 中");
            }
            this.instances = Collections.unmodifiableMap(parsed);
            this.defaultInstance = def;
        } catch (RuntimeException e) {
            this.configError = "S3 插件配置有误：" + safeMessage(e);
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
                case "buckets" -> buckets(instance, a, deadline);
                case "objects" -> objects(instance, a, deadline);
                case "stat" -> stat(instance, a, deadline);
                case "get" -> getObject(instance, a, deadline);
                case "presign" -> presign(instance, a);
                case "put" -> putObject(instance, a, deadline);
                case "copy" -> copyObject(instance, a, deadline);
                case "delete" -> deleteObjects(instance, a, deadline);
                default -> throw new IllegalArgumentException("不支持的 action：" + action);
            };
        } catch (ApiException | IllegalArgumentException | IllegalStateException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalStateException(safeMessage(e));
        }
    }

    // ---------------------------------------------------------------- actions

    private Map<String, Object> buckets(Instance in, Map<String, Object> args, Deadline deadline) {
        int limit = intArg(args, "limit", 100, 1, 500);
        String keyword = text(args.get("keyword"));
        Http http = new Http(in, deadline);
        Response response = http.send("GET", null, null, Map.of(), Map.of(), null);
        ensureOk("列出 Bucket", response, null, null);
        Document doc = Xml.parse(response.body());
        Element root = doc.getDocumentElement();
        Element bucketsElement = Xml.childElement(root, "Buckets");
        List<Element> bucketNodes = bucketsElement == null
                ? Xml.children(root, "Bucket")
                : Xml.children(bucketsElement, "Bucket");
        List<Map<String, Object>> items = new ArrayList<>();
        int matched = 0;
        String needle = keyword == null ? null : keyword.toLowerCase(Locale.ROOT);
        for (Element bucket : bucketNodes) {
            String name = Xml.childText(bucket, "Name");
            if (name == null) {
                continue;
            }
            if (needle != null && !name.toLowerCase(Locale.ROOT).contains(needle)) {
                continue;
            }
            matched++;
            if (items.size() >= limit) {
                continue;
            }
            Map<String, Object> item = result();
            item.put("name", name);
            String created = Xml.childText(bucket, "CreationDate");
            if (created != null) {
                item.put("creationDate", created);
            }
            items.add(item);
        }
        Map<String, Object> out = result();
        out.put("instance", in.name());
        out.put("count", matched);
        out.put("returned", items.size());
        out.put("buckets", items);
        out.put("truncated", matched > items.size());
        return out;
    }

    private Map<String, Object> objects(Instance in, Map<String, Object> args, Deadline deadline) {
        String bucket = bucketArg(args);
        String prefix = rawText(args.get("prefix"));
        String delimiter = args.containsKey("delimiter") ? rawText(args.get("delimiter")) : "/";
        int maxKeys = intArg(args, "maxKeys", 200, 1, 1000);
        String token = rawText(args.get("continuationToken"));
        String startAfter = rawText(args.get("startAfter"));

        Map<String, String> query = new LinkedHashMap<>();
        query.put("list-type", "2");
        query.put("max-keys", String.valueOf(maxKeys));
        if (prefix != null) {
            query.put("prefix", prefix);
        }
        if (delimiter != null && !delimiter.isEmpty()) {
            query.put("delimiter", delimiter);
        }
        if (token != null) {
            query.put("continuation-token", token);
        }
        if (startAfter != null) {
            query.put("start-after", startAfter);
        }

        Http http = new Http(in, deadline);
        Response response = http.send("GET", bucket, null, query, Map.of(), null);
        ensureOk("列出对象", response, bucket, null);
        Document doc = Xml.parse(response.body());
        Element root = doc.getDocumentElement();

        List<Map<String, Object>> items = new ArrayList<>();
        for (Element content : Xml.children(root, "Contents")) {
            String key = Xml.childText(content, "Key");
            if (key == null) {
                continue;
            }
            Map<String, Object> item = result();
            item.put("key", key);
            item.put("size", longText(Xml.childText(content, "Size"), -1));
            item.put("etag", Xml.childText(content, "ETag"));
            item.put("lastModified", Xml.childText(content, "LastModified"));
            String storageClass = Xml.childText(content, "StorageClass");
            if (storageClass != null) {
                item.put("storageClass", storageClass);
            }
            items.add(item);
        }

        List<String> prefixes = new ArrayList<>();
        for (Element commonPrefix : Xml.children(root, "CommonPrefixes")) {
            String value = Xml.childText(commonPrefix, "Prefix");
            if (value != null) {
                prefixes.add(value);
            }
        }

        boolean truncated = "true".equalsIgnoreCase(trim(Xml.childText(root, "IsTruncated")));
        String nextToken = Xml.childText(root, "NextContinuationToken");

        Map<String, Object> out = result();
        out.put("instance", in.name());
        out.put("bucket", bucket);
        if (prefix != null) {
            out.put("prefix", prefix);
        }
        out.put("count", items.size());
        out.put("objects", items);
        out.put("prefixes", prefixes);
        out.put("isTruncated", truncated);
        if (truncated && nextToken != null) {
            out.put("nextToken", nextToken);
            out.put("next", "需要更多结果时传 continuationToken=nextToken");
        }
        return out;
    }

    private Map<String, Object> stat(Instance in, Map<String, Object> args, Deadline deadline) {
        String bucket = bucketArg(args);
        String key = keyArg(args, "key");
        Http http = new Http(in, deadline);
        Response response = http.send("HEAD", bucket, key, Map.of(), Map.of(), null);
        ensureOk("查看对象元数据", response, bucket, key);
        Map<String, Object> out = objectBase(bucket, key, response);
        out.put("instance", in.name());
        return out;
    }

    private Map<String, Object> getObject(Instance in, Map<String, Object> args, Deadline deadline) {
        String bucket = bucketArg(args);
        String key = keyArg(args, "key");
        int offset = intArg(args, "offset", 0, 0, Integer.MAX_VALUE);
        int length = intArg(args, "length", maxGetBytes, 1, maxGetBytes);
        boolean forceText = boolArg(args, "asText", false);
        boolean attach = boolArg(args, "attach", false);

        Http http = new Http(in, deadline);
        Response head = http.send("HEAD", bucket, key, Map.of(), Map.of(), null);
        ensureOk("读取对象元数据", head, bucket, key);
        long totalSize = longHeader(head, "Content-Length", -1L);
        String contentType = head.header("Content-Type");
        boolean asText = forceText || looksText(contentType, key);

        if (!asText) {
            return binaryResult(in, bucket, key, head, totalSize, contentType);
        }

        if (totalSize >= 0 && offset > totalSize) {
            throw new IllegalArgumentException("offset=" + offset + " 超出对象大小 " + totalSize);
        }
        if (totalSize >= 0 && offset == totalSize) {
            Map<String, Object> out = textBase(bucket, key, head, totalSize);
            out.put("text", "");
            out.put("encoding", "utf-8");
            out.put("offset", offset);
            out.put("bytes", 0);
            out.put("truncated", false);
            return out;
        }

        int want = length;
        if (totalSize >= 0) {
            want = (int) Math.min((long) length, totalSize - offset);
        }
        Map<String, String> range = new LinkedHashMap<>();
        range.put("Range", "bytes=" + offset + "-" + (offset + want - 1));
        Response response = http.send("GET", bucket, key, Map.of(), range, null);
        if (response.status() == 200 && offset > 0) {
            throw new ApiException(200, "对象存储忽略了 Range 请求；请改用 offset=0 分段读取，或传 attach=true 下载完整对象");
        }
        if (response.status() != 200 && response.status() != 206) {
            throw apiError("读取对象内容", response, bucket, key);
        }
        byte[] data = response.body() == null ? new byte[0] : response.body();
        if (data.length > want) {
            data = java.util.Arrays.copyOf(data, want);
        }
        String text = new String(data, StandardCharsets.UTF_8);
        if (!text.isEmpty() && text.charAt(0) == '\uFEFF') {
            text = text.substring(1);
        }
        boolean truncated = totalSize >= 0
                ? offset + data.length < totalSize
                : data.length >= want;

        Map<String, Object> out = textBase(bucket, key, head, totalSize);
        out.put("text", text);
        out.put("encoding", "utf-8");
        out.put("offset", offset);
        out.put("bytes", data.length);
        out.put("truncated", truncated);
        if (truncated) {
            out.put("nextOffset", offset + data.length);
        }
        if (attach) {
            addFileUrl(out, in, bucket, key, contentType);
        }
        return out;
    }

    private Map<String, Object> presign(Instance in, Map<String, Object> args) {
        String bucket = bucketArg(args);
        String key = keyArg(args, "key");
        String method = text(args.get("method"));
        method = method == null ? "GET" : method.toUpperCase(Locale.ROOT);
        if (!"GET".equals(method) && !"PUT".equals(method)) {
            throw new IllegalArgumentException("presign 的 method 只能是 GET 或 PUT");
        }
        int expires = intArg(args, "expiresSeconds", presignExpiresSeconds, 60, 3600);
        if ("PUT".equals(method)) {
            requireWrite(in, args);
        }
        String url = new Signer(in).presign(method, bucket, key, Map.of(), expires);
        Map<String, Object> out = result();
        out.put("instance", in.name());
        out.put("bucket", bucket);
        out.put("key", key);
        out.put("method", method);
        out.put("url", url);
        out.put("expiresSeconds", expires);
        out.put("expiresAt", Instant.now().plusSeconds(expires).toString());
        out.put("note", "GET".equals(method)
                ? "临时下载地址，持有该 URL 即可在有效期内读取对象；不要长期保存或转发"
                : "临时上传地址，持有该 URL 即可在有效期内覆盖该对象；仅生成本地签名，未发出请求");
        return out;
    }

    private Map<String, Object> putObject(Instance in, Map<String, Object> args, Deadline deadline) {
        requireWrite(in, args);
        String bucket = bucketArg(args);
        String key = keyArg(args, "key");
        Object rawContent = args.get("content");
        if (!(rawContent instanceof String content)) {
            throw new IllegalArgumentException("put 需要 content（UTF-8 文本）");
        }
        byte[] body = content.getBytes(StandardCharsets.UTF_8);
        if (body.length > maxPutBytes) {
            throw new IllegalArgumentException("content 为 " + body.length + " 字节，超过上限 " + maxPutBytes
                    + "（可在插件配置中调整 maxPutBytes）");
        }
        String contentType = text(args.get("contentType"));
        if (contentType == null) {
            contentType = mimeOf(key);
        }

        Http http = new Http(in, deadline);
        if (boolArg(args, "ifAbsent", false)) {
            Response head = http.send("HEAD", bucket, key, Map.of(), Map.of(), null);
            if (head.status() == 200) {
                throw new IllegalStateException("对象已存在：" + bucket + "/" + key + "（ifAbsent=true，未覆盖）");
            }
            if (head.status() != 404) {
                ensureOk("检查对象是否存在", head, bucket, key);
            }
        }
        Map<String, String> headers = new LinkedHashMap<>();
        headers.put("Content-Type", contentType);
        Response response = http.send("PUT", bucket, key, Map.of(), headers, body);
        ensureOk("上传对象", response, bucket, key);

        Map<String, Object> out = result();
        out.put("instance", in.name());
        out.put("bucket", bucket);
        out.put("key", key);
        out.put("etag", response.header("ETag"));
        out.put("size", body.length);
        out.put("contentType", contentType);
        String versionId = response.header("x-amz-version-id");
        if (versionId != null) {
            out.put("versionId", versionId);
        }
        return out;
    }

    private Map<String, Object> copyObject(Instance in, Map<String, Object> args, Deadline deadline) {
        requireWrite(in, args);
        String bucket = bucketArg(args);
        String key = keyArg(args, "key");
        String destKey = keyArg(args, "destKey");
        String destBucket = text(args.get("destBucket"));
        destBucket = destBucket == null ? bucket : validateBucket(destBucket);
        String directive = text(args.get("metadataDirective"));
        directive = directive == null ? "COPY" : directive.toUpperCase(Locale.ROOT);
        if (!"COPY".equals(directive) && !"REPLACE".equals(directive)) {
            throw new IllegalArgumentException("metadataDirective 只能是 COPY 或 REPLACE");
        }

        Map<String, String> headers = new LinkedHashMap<>();
        headers.put("x-amz-copy-source", "/" + bucket + "/" + Uri.encodePath(key));
        headers.put("x-amz-metadata-directive", directive);
        Http http = new Http(in, deadline);
        Response response = http.send("PUT", destBucket, destKey, Map.of(), headers, new byte[0]);
        ensureOk("复制对象", response, bucket, key);

        String etag = response.header("ETag");
        if ((response.body() == null || response.body().length == 0) && etag == null) {
            etag = null;
        } else if (response.body() != null && response.body().length > 0) {
            try {
                Element root = Xml.parse(response.body()).getDocumentElement();
                String copyEtag = Xml.childText(root, "ETag");
                if (copyEtag != null) {
                    etag = copyEtag;
                }
            } catch (RuntimeException ignored) {
                // 部分兼容实现返回空体或非 XML，ETag 取响应头即可
            }
        }

        Map<String, Object> out = result();
        out.put("instance", in.name());
        out.put("source", bucket + "/" + key);
        out.put("destination", destBucket + "/" + destKey);
        out.put("etag", etag);
        out.put("metadataDirective", directive);
        return out;
    }

    private Map<String, Object> deleteObjects(Instance in, Map<String, Object> args, Deadline deadline) {
        String bucket = bucketArg(args);
        List<String> keys = deleteKeys(args);
        boolean dryRun = boolArg(args, "dryRun", false);
        if (dryRun) {
            Map<String, Object> out = result();
            out.put("instance", in.name());
            out.put("bucket", bucket);
            out.put("dryRun", true);
            out.put("keys", keys);
            out.put("count", keys.size());
            out.put("note", "dryRun=true：未发出任何请求。确认后传 dryRun=false + confirm=true 执行删除");
            return out;
        }
        requireWrite(in, args);

        Http http = new Http(in, deadline);
        List<String> deleted = new ArrayList<>();
        List<Map<String, Object>> failed = new ArrayList<>();
        for (String key : keys) {
            if (deadline.remainingMillis() <= 0) {
                Map<String, Object> item = result();
                item.put("key", key);
                item.put("message", "本次调用已超过 " + CALL_BUDGET_SECONDS + " 秒预算，剩余 Key 未处理");
                failed.add(item);
                break;
            }
            try {
                Response response = http.send("DELETE", bucket, key, Map.of(), Map.of(), null);
                if (response.status() == 200 || response.status() == 204 || response.status() == 404) {
                    deleted.add(key);
                } else {
                    ApiException error = apiError("删除对象", response, bucket, key);
                    Map<String, Object> item = result();
                    item.put("key", key);
                    item.put("message", error.getMessage());
                    failed.add(item);
                }
            } catch (ApiException e) {
                Map<String, Object> item = result();
                item.put("key", key);
                item.put("message", e.getMessage());
                failed.add(item);
            }
        }
        if (deleted.isEmpty() && !failed.isEmpty()) {
            throw new IllegalStateException("删除失败：" + failed.get(0).get("message"));
        }
        Map<String, Object> out = result();
        out.put("instance", in.name());
        out.put("bucket", bucket);
        out.put("dryRun", false);
        out.put("deleted", deleted);
        out.put("failed", failed);
        out.put("deletedCount", deleted.size());
        out.put("failedCount", failed.size());
        return out;
    }

    // ---------------------------------------------------------------- helpers

    private Instance resolveInstance(Map<String, Object> args) {
        String name = text(args.get("instance"));
        if (name == null) {
            name = defaultInstance;
        }
        if (name == null && instances.size() == 1) {
            name = instances.keySet().iterator().next();
        }
        if (name == null) {
            throw new IllegalArgumentException("请用 instance 指定实例；可选：" + String.join(", ", instances.keySet()));
        }
        Instance instance = instances.get(name);
        if (instance == null) {
            throw new IllegalArgumentException("未找到实例 " + name + "；可选：" + String.join(", ", instances.keySet()));
        }
        return instance;
    }

    private void requireWrite(Instance in, Map<String, Object> args) {
        if (!in.allowWrite()) {
            throw new IllegalStateException("实例 " + in.name() + " 未开启写入（allowWrite=false），已拒绝，未发出任何请求");
        }
        if (!boolArg(args, "confirm", false)) {
            throw new IllegalArgumentException("写操作需要 confirm=true：请先向用户展示 Bucket/Key 与将执行的内容并取得明确同意");
        }
    }

    private String bucketArg(Map<String, Object> args) {
        String bucket = text(args.get("bucket"));
        if (bucket == null) {
            throw new IllegalArgumentException("bucket 必填");
        }
        return validateBucket(bucket);
    }

    private String validateBucket(String bucket) {
        if (!BUCKET.matcher(bucket).matches() || bucket.contains("..")) {
            throw new IllegalArgumentException("bucket 名称不合法：" + bucket + "（3-63 位小写字母、数字、点、短横线）");
        }
        return bucket;
    }

    private String keyArg(Map<String, Object> args, String field) {
        String key = rawText(args.get(field));
        if (key == null) {
            throw new IllegalArgumentException(field + " 必填");
        }
        validateKey(key);
        return key;
    }

    private void validateKey(String key) {
        if (key.isEmpty()) {
            throw new IllegalArgumentException("key 不能为空");
        }
        if (key.getBytes(StandardCharsets.UTF_8).length > 1024) {
            throw new IllegalArgumentException("key 超过 1024 字节上限");
        }
        for (int i = 0; i < key.length(); i++) {
            char c = key.charAt(i);
            if (c < 0x20 || c == 0x7f) {
                throw new IllegalArgumentException("key 不能包含控制字符");
            }
        }
    }

    private List<String> deleteKeys(Map<String, Object> args) {
        List<String> keys = new ArrayList<>();
        Object raw = args.get("keys");
        if (raw instanceof List<?> list) {
            for (Object item : list) {
                if (item == null) {
                    continue;
                }
                String key = String.valueOf(item);
                validateKey(key);
                keys.add(key);
            }
        } else {
            String key = rawText(args.get("key"));
            if (key != null) {
                validateKey(key);
                keys.add(key);
            }
        }
        if (keys.isEmpty()) {
            throw new IllegalArgumentException("delete 需要 key 或 keys");
        }
        if (keys.size() > MAX_DELETE_KEYS) {
            throw new IllegalArgumentException("单次最多删除 " + MAX_DELETE_KEYS + " 个 Key");
        }
        return new ArrayList<>(new LinkedHashSet<>(keys));
    }

    private Map<String, Object> objectBase(String bucket, String key, Response response) {
        Map<String, Object> out = result();
        out.put("bucket", bucket);
        out.put("key", key);
        out.put("size", longHeader(response, "Content-Length", -1L));
        out.put("etag", response.header("ETag"));
        out.put("contentType", response.header("Content-Type"));
        out.put("lastModified", response.header("Last-Modified"));
        String storageClass = firstNonNull(response.header("x-amz-storage-class"),
                response.header("x-oss-storage-class"));
        if (storageClass != null) {
            out.put("storageClass", storageClass);
        }
        String versionId = response.header("x-amz-version-id");
        if (versionId != null) {
            out.put("versionId", versionId);
        }
        Map<String, Object> metadata = new LinkedHashMap<>();
        for (Map.Entry<String, List<String>> entry : response.headers().entrySet()) {
            if (entry.getKey() == null || entry.getValue() == null || entry.getValue().isEmpty()) {
                continue;
            }
            String name = entry.getKey().toLowerCase(Locale.ROOT);
            if (name.startsWith("x-amz-meta-")) {
                metadata.put(name.substring("x-amz-meta-".length()), entry.getValue().get(0));
            }
        }
        if (!metadata.isEmpty()) {
            out.put("metadata", metadata);
        }
        return out;
    }

    private Map<String, Object> textBase(String bucket, String key, Response head, long totalSize) {
        Map<String, Object> out = objectBase(bucket, key, head);
        out.put("totalSize", totalSize);
        return out;
    }

    private Map<String, Object> binaryResult(Instance in, String bucket, String key, Response head,
                                             long totalSize, String contentType) {
        int expires = presignExpiresSeconds;
        Map<String, Object> out = objectBase(bucket, key, head);
        out.put("instance", in.name());
        out.put("size", totalSize);
        out.put("contentType", contentType);
        addFileUrl(out, in, bucket, key, contentType);
        out.put("note", "二进制对象未内联：fileUrl 是预签名下载地址（有效期 " + expires
                + " 秒），平台会自动登记为会话附件（单文件上限 50MB）；如需按文本读取请传 asText=true");
        return out;
    }

    private void addFileUrl(Map<String, Object> out, Instance in, String bucket, String key, String contentType) {
        int expires = presignExpiresSeconds;
        String url = new Signer(in).presign("GET", bucket, key, Map.of(), expires);
        out.put("fileUrl", url);
        out.put("fileName", fileNameOf(key));
        out.put("mimeType", contentType == null || contentType.isBlank() ? mimeOf(key) : contentType);
        out.put("presignExpiresAt", Instant.now().plusSeconds(expires).toString());
    }

    private void ensureOk(String action, Response response, String bucket, String key) {
        if (response.status() >= 200 && response.status() < 300) {
            return;
        }
        throw apiError(action, response, bucket, key);
    }

    private ApiException apiError(String action, Response response, String bucket, String key) {
        int status = response.status();
        String requestId = firstNonNull(response.header("x-amz-request-id"),
                response.header("x-oss-request-id"), response.header("x-cos-request-id"),
                response.header("x-jdcloud-request-id"));
        String bucketRegion = response.header("x-amz-bucket-region");
        String code = null;
        String message = null;
        byte[] body = response.body();
        String bodyText = body == null ? null : new String(body, StandardCharsets.UTF_8);
        boolean html = bodyText != null && bodyText.trim().toLowerCase(Locale.ROOT).startsWith("<")
                && bodyText.toLowerCase(Locale.ROOT).contains("<html");
        if (bodyText != null && bodyText.trim().startsWith("<") && !html) {
            try {
                Element root = Xml.parse(body).getDocumentElement();
                code = trim(Xml.childText(root, "Code"));
                message = trim(Xml.childText(root, "Message"));
                if (requestId == null) {
                    requestId = trim(Xml.childText(root, "RequestId"));
                }
            } catch (RuntimeException ignored) {
                // 错误体不是标准 XML 时退回状态码提示
            }
        }

        String hint;
        if (status == 301 || status == 307 || "PermanentRedirect".equals(code)) {
            hint = bucketRegion != null
                    ? "地域不符：Bucket 实际位于 " + bucketRegion + "，请把实例 region 改为该值"
                    : "请求被重定向：Bucket 所在地域或 Endpoint 不匹配";
        } else if ("SignatureDoesNotMatch".equals(code)) {
            hint = "签名不匹配：检查 AccessKey Secret、region 是否与 Bucket 地域一致，以及本机时间是否准确";
        } else if ("InvalidAccessKeyId".equals(code)) {
            hint = "AccessKey ID 不存在或已禁用";
        } else if ("RequestTimeTooSkewed".equals(code)) {
            hint = "本机时间与对象存储偏差过大，请校准系统时钟";
        } else if ("AccessDenied".equals(code)) {
            hint = "权限不足：需要 s3:ListBucket / s3:GetObject / s3:PutObject / s3:DeleteObject 等权限";
        } else if ("NoSuchKey".equals(code)) {
            hint = "对象不存在：" + (key == null ? "" : key);
        } else if ("NoSuchBucket".equals(code)) {
            hint = "Bucket 不存在或无权访问：" + (bucket == null ? "" : bucket);
        } else if ("AuthorizationHeaderMalformed".equals(code)) {
            hint = "region 与 Bucket 所在地域不一致，请核对实例配置";
        } else if ("InvalidBucketName".equals(code)) {
            hint = "Bucket 名称不合法";
        } else if (status == 404) {
            hint = "资源不存在或无权访问（S3 对无权限资源也常返回 404）："
                    + (bucket == null ? "" : bucket + (key == null ? "" : "/" + key));
        } else if (status == 403) {
            hint = "鉴权失败：检查 AK/SK、RAM/IAM 权限与 region";
        } else if (status >= 500) {
            hint = "对象存储服务端错误，可稍后重试";
        } else if (html) {
            hint = "对象存储返回了 HTML 错误页，通常是 Endpoint 或代理配置不对";
        } else {
            hint = "请求未成功";
        }

        StringBuilder sb = new StringBuilder();
        sb.append("S3 请求失败（").append(action).append("）HTTP ").append(status);
        if (code != null && !code.isBlank()) {
            sb.append(' ').append(code);
        }
        sb.append("：").append(hint);
        if (message != null && !message.isBlank() && !message.equals(hint)) {
            sb.append("；详情：").append(abbreviate(message, 500));
        }
        if (html) {
            java.util.regex.Matcher matcher = HTML_TITLE.matcher(bodyText);
            if (matcher.find()) {
                sb.append("；页面标题：").append(abbreviate(matcher.group(1).trim(), 200));
            }
        }
        if (requestId != null && !requestId.isBlank()) {
            sb.append("；requestId=").append(requestId);
        }
        return new ApiException(status, redact(sb.toString()));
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
        out = out.replaceAll("(?i)(X-Amz-Signature=)[0-9a-f]+", "$1***");
        out = out.replaceAll("(?i)(X-Amz-Credential=)[^&\\s]+", "$1***");
        out = out.replaceAll("(?i)(X-Amz-Security-Token=)[^&\\s]+", "$1***");
        out = out.replaceAll("(?i)(Authorization: AWS4-HMAC-SHA256 )[^\\r\\n]+", "$1***");
        out = out.replaceAll("(?i)(Signature=)[0-9a-f]{64}", "$1***");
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
            System.err.println("[s3] " + redact(message));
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

    /**
     * 对象 Key 与列举前缀保留原始空白：S3 Key 允许前后空格，trim 会指向另一个对象。
     */
    private static String rawText(Object raw) {
        if (raw == null) {
            return null;
        }
        String value = String.valueOf(raw);
        return value.isEmpty() ? null : value;
    }

    private static String trim(String value) {
        return value == null ? null : value.trim();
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
        if (raw instanceof Number number) {
            value = number.intValue();
        } else {
            String text = String.valueOf(raw).trim();
            if (text.isEmpty()) {
                return defaultValue;
            }
            try {
                value = Integer.parseInt(text);
            } catch (NumberFormatException e) {
                throw new IllegalArgumentException(name + " 必须是整数：" + raw);
            }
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

    private static long longHeader(Response response, String name, long defaultValue) {
        return longText(response.header(name), defaultValue);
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
        String flat = value.replaceAll("\\s+", " ").trim();
        return flat.length() <= max ? flat : flat.substring(0, max) + "…";
    }

    private static String fileNameOf(String key) {
        int index = key.lastIndexOf('/');
        String name = index >= 0 ? key.substring(index + 1) : key;
        return name.isEmpty() ? key : name;
    }

    private static String extension(String key) {
        String name = fileNameOf(key);
        int index = name.lastIndexOf('.');
        return index < 0 || index == name.length() - 1 ? "" : name.substring(index + 1).toLowerCase(Locale.ROOT);
    }

    private static String mimeOf(String key) {
        return MIME_TYPES.getOrDefault(extension(key), "application/octet-stream");
    }

    private static boolean looksText(String contentType, String key) {
        if (contentType != null) {
            String type = contentType.toLowerCase(Locale.ROOT);
            if (type.startsWith("text/") || type.contains("json") || type.contains("xml")
                    || type.contains("csv") || type.contains("javascript") || type.contains("yaml")) {
                return true;
            }
        }
        return TEXT_EXTENSIONS.contains(extension(key));
    }

    private static String sha256Hex(byte[] data) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return hex(digest.digest(data));
        } catch (Exception e) {
            throw new IllegalStateException("SHA-256 不可用：" + e.getMessage(), e);
        }
    }

    private static byte[] hmac(byte[] key, String data) {
        return hmac(key, data.getBytes(StandardCharsets.UTF_8));
    }

    private static byte[] hmac(byte[] key, byte[] data) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(key, "HmacSHA256"));
            return mac.doFinal(data);
        } catch (Exception e) {
            throw new IllegalStateException("HmacSHA256 不可用：" + e.getMessage(), e);
        }
    }

    private static String hex(byte[] bytes) {
        StringBuilder sb = new StringBuilder(bytes.length * 2);
        for (byte b : bytes) {
            sb.append(Character.forDigit((b >> 4) & 0xf, 16)).append(Character.forDigit(b & 0xf, 16));
        }
        return sb.toString();
    }

    private static byte[] readLimited(InputStream input) throws java.io.IOException {
        if (input == null) {
            return new byte[0];
        }
        try (InputStream in = input; ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            byte[] buffer = new byte[8192];
            int read;
            long total = 0;
            while ((read = in.read(buffer)) != -1) {
                total += read;
                if (total > MAX_RESPONSE_BYTES) {
                    throw new ApiException(0, "对象存储响应超过 " + (MAX_RESPONSE_BYTES / 1024 / 1024) + "MB 上限");
                }
                out.write(buffer, 0, read);
            }
            return out.toByteArray();
        }
    }

    private static byte[] gunzip(byte[] data) throws java.io.IOException {
        try (GZIPInputStream in = new GZIPInputStream(new ByteArrayInputStream(data));
             ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            byte[] buffer = new byte[8192];
            int read;
            long total = 0;
            while ((read = in.read(buffer)) != -1) {
                total += read;
                if (total > MAX_RESPONSE_BYTES) {
                    throw new ApiException(0, "解压后的响应超过 " + (MAX_RESPONSE_BYTES / 1024 / 1024) + "MB 上限");
                }
                out.write(buffer, 0, read);
            }
            return out.toByteArray();
        }
    }

    private static Target target(Instance in, String bucket, String key) {
        String path;
        String host;
        if (bucket == null || bucket.isEmpty()) {
            path = "/";
            host = in.endpoint();
        } else if (in.virtualHost()) {
            path = "/" + Uri.encodePath(key == null ? "" : key);
            host = bucket + "." + in.endpoint();
        } else {
            path = "/" + bucket + (key == null || key.isEmpty() ? "" : "/" + Uri.encodePath(key));
            host = in.endpoint();
        }
        return new Target(in.http() ? "http" : "https", host, path);
    }

    // ---------------------------------------------------------------- nested

    private enum Provider {
        ALIYUN, TENCENT, AWS, JD, CUSTOM;

        static Provider parse(String raw) {
            String value = raw == null ? "" : raw.trim().toLowerCase(Locale.ROOT);
            return switch (value) {
                case "aliyun" -> ALIYUN;
                case "tencent" -> TENCENT;
                case "aws" -> AWS;
                case "jd" -> JD;
                case "custom" -> CUSTOM;
                default -> throw new IllegalArgumentException("provider 必须是 aliyun/tencent/aws/jd/custom：" + raw);
            };
        }

        String endpointFor(String region) {
            return switch (this) {
                case ALIYUN -> "s3.oss-" + region + ".aliyuncs.com";
                case TENCENT -> "cos." + region + ".myqcloud.com";
                case AWS -> "s3." + region + ".amazonaws.com";
                case JD -> "s3." + region + ".jdcloud-oss.com";
                case CUSTOM -> null;
            };
        }

        boolean defaultVirtual() {
            return this == ALIYUN || this == TENCENT || this == AWS;
        }

        void validateEndpoint(String instance, String host) {            switch (this) {
                case ALIYUN -> {
                    requirePrefix(instance, host, "s3.oss-", "s3.oss-cn-hangzhou.aliyuncs.com");
                    requireSuffix(instance, host, ".aliyuncs.com");
                }
                case TENCENT -> {
                    requirePrefix(instance, host, "cos.", "cos.ap-guangzhou.myqcloud.com");
                    requireSuffix(instance, host, ".myqcloud.com");
                }
                case JD -> {
                    requirePrefix(instance, host, "s3.", "s3.cn-north-1.jdcloud-oss.com");
                    requireSuffix(instance, host, ".jdcloud-oss.com");
                }
                case AWS, CUSTOM -> {
                }
            }
        }

        private void requirePrefix(String instance, String host, String prefix, String example) {
            if (!host.startsWith(prefix)) {
                throw new IllegalArgumentException("实例 " + instance + " 的 endpoint 形如 " + example + "，当前为 " + host);
            }
        }

        private void requireSuffix(String instance, String host, String suffix) {
            if (!host.endsWith(suffix)) {
                throw new IllegalArgumentException("实例 " + instance + " 的 endpoint 必须以 " + suffix + " 结尾，当前为 " + host);
            }
        }
    }

    private record Instance(String name, Provider provider, String region, String endpoint,
                            boolean http, String accessKeyId, String accessKeySecret,
                            String sessionToken, boolean virtualHost, boolean allowWrite) {
    }

    private record Target(String scheme, String host, String path) {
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

        @SuppressWarnings("unused")
        int status() {
            return status;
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

        static String encodePath(String path) {
            if (path == null || path.isEmpty()) {
                return "";
            }
            String[] parts = path.split("/", -1);
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < parts.length; i++) {
                if (i > 0) {
                    sb.append('/');
                }
                sb.append(encode(parts[i]));
            }
            return sb.toString();
        }

        static String canonicalQuery(Map<String, String> params) {
            if (params == null || params.isEmpty()) {
                return "";
            }
            List<String[]> pairs = new ArrayList<>();
            for (Map.Entry<String, String> entry : params.entrySet()) {
                if (entry.getKey() == null) {
                    continue;
                }
                pairs.add(new String[]{encode(entry.getKey()),
                        entry.getValue() == null ? null : encode(entry.getValue())});
            }
            pairs.sort((a, b) -> {
                int compare = a[0].compareTo(b[0]);
                if (compare != 0) {
                    return compare;
                }
                if (a[1] == null) {
                    return b[1] == null ? 0 : -1;
                }
                return b[1] == null ? 1 : a[1].compareTo(b[1]);
            });
            StringBuilder sb = new StringBuilder();
            for (String[] pair : pairs) {
                if (sb.length() > 0) {
                    sb.append('&');
                }
                sb.append(pair[0]);
                if (pair[1] != null) {
                    sb.append('=').append(pair[1]);
                }
            }
            return sb.toString();
        }
    }

    private static final class Xml {
        static Document parse(byte[] body) {
            if (body == null || body.length == 0) {
                throw new IllegalStateException("对象存储返回了空响应");
            }
            try {
                DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
                factory.setNamespaceAware(false);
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
                // 部分 JDK 实现不支持这些 feature，保持默认安全配置
            }
        }

        static List<Element> children(Element parent, String tag) {
            List<Element> list = new ArrayList<>();
            if (parent == null) {
                return list;
            }
            for (Node node = parent.getFirstChild(); node != null; node = node.getNextSibling()) {
                if (node.getNodeType() == Node.ELEMENT_NODE && tag.equals(((Element) node).getTagName())) {
                    list.add((Element) node);
                }
            }
            return list;
        }

        static Element childElement(Element parent, String tag) {
            if (parent == null) {
                return null;
            }
            for (Node node = parent.getFirstChild(); node != null; node = node.getNextSibling()) {
                if (node.getNodeType() == Node.ELEMENT_NODE && tag.equals(((Element) node).getTagName())) {
                    return (Element) node;
                }
            }
            return null;
        }

        static String childText(Element parent, String tag) {
            Element element = childElement(parent, tag);
            return element == null ? null : element.getTextContent();
        }
    }

    private static final class Signer {
        private final Instance in;

        Signer(Instance in) {
            this.in = in;
        }

        Map<String, String> headers(String method, String host, String path,
                                    Map<String, String> query, Map<String, String> extra, byte[] payload) {
            Instant now = Instant.now();
            String amzDate = AMZ_DATE.format(now);
            String dateStamp = amzDate.substring(0, 8);
            String payloadHash = sha256Hex(payload);

            Map<String, String> signed = new TreeMap<>();
            signed.put("host", host);
            signed.put("x-amz-content-sha256", payloadHash);
            signed.put("x-amz-date", amzDate);
            if (in.sessionToken() != null) {
                signed.put("x-amz-security-token", in.sessionToken());
            }
            if (extra != null) {
                for (Map.Entry<String, String> entry : extra.entrySet()) {
                    if (entry.getKey() == null || entry.getValue() == null) {
                        continue;
                    }
                    String name = entry.getKey().toLowerCase(Locale.ROOT);
                    if (name.startsWith("x-amz-")) {
                        signed.put(name, normalizeHeaderValue(entry.getValue()));
                    }
                }
            }

            StringBuilder canonicalHeaders = new StringBuilder();
            for (Map.Entry<String, String> entry : signed.entrySet()) {
                canonicalHeaders.append(entry.getKey()).append(':').append(entry.getValue()).append('\n');
            }
            String signedHeaders = String.join(";", signed.keySet());
            String canonicalRequest = method + "\n" + path + "\n" + Uri.canonicalQuery(query) + "\n"
                    + canonicalHeaders + "\n" + signedHeaders + "\n" + payloadHash;
            String authorization = ALGORITHM + " Credential=" + in.accessKeyId() + "/"
                    + scope(dateStamp) + ", SignedHeaders=" + signedHeaders
                    + ", Signature=" + signature(canonicalRequest, amzDate, dateStamp);

            Map<String, String> out = new LinkedHashMap<>();
            for (Map.Entry<String, String> entry : signed.entrySet()) {
                if (!"host".equals(entry.getKey())) {
                    out.put(entry.getKey(), entry.getValue());
                }
            }
            if (extra != null) {
                for (Map.Entry<String, String> entry : extra.entrySet()) {
                    if (entry.getKey() == null || entry.getValue() == null) {
                        continue;
                    }
                    if (!entry.getKey().toLowerCase(Locale.ROOT).startsWith("x-amz-")) {
                        out.put(entry.getKey(), entry.getValue());
                    }
                }
            }
            out.put("Authorization", authorization);
            return out;
        }

        String presign(String method, String bucket, String key, Map<String, String> query, int expiresSeconds) {
            Target target = target(in, bucket, key);
            Instant now = Instant.now();
            String amzDate = AMZ_DATE.format(now);
            String dateStamp = amzDate.substring(0, 8);

            Map<String, String> params = new LinkedHashMap<>();
            if (query != null) {
                params.putAll(query);
            }
            params.put("X-Amz-Algorithm", ALGORITHM);
            params.put("X-Amz-Credential", in.accessKeyId() + "/" + scope(dateStamp));
            params.put("X-Amz-Date", amzDate);
            params.put("X-Amz-Expires", String.valueOf(expiresSeconds));
            params.put("X-Amz-SignedHeaders", "host");
            if (in.sessionToken() != null) {
                params.put("X-Amz-Security-Token", in.sessionToken());
            }

            String canonicalRequest = method + "\n" + target.path() + "\n" + Uri.canonicalQuery(params)
                    + "\nhost:" + target.host() + "\n\nhost\nUNSIGNED-PAYLOAD";
            params.put("X-Amz-Signature", signature(canonicalRequest, amzDate, dateStamp));
            return target.scheme() + "://" + target.host() + target.path() + "?" + Uri.canonicalQuery(params);
        }

        private String signature(String canonicalRequest, String amzDate, String dateStamp) {
            String stringToSign = ALGORITHM + "\n" + amzDate + "\n" + scope(dateStamp) + "\n"
                    + sha256Hex(canonicalRequest.getBytes(StandardCharsets.UTF_8));
            byte[] key = hmac(("AWS4" + in.accessKeySecret()).getBytes(StandardCharsets.UTF_8), dateStamp);
            key = hmac(key, in.region());
            key = hmac(key, SERVICE);
            key = hmac(key, "aws4_request");
            return hex(hmac(key, stringToSign));
        }

        private String scope(String dateStamp) {
            return dateStamp + "/" + in.region() + "/" + SERVICE + "/aws4_request";
        }

        private static String normalizeHeaderValue(String value) {
            return value.trim().replaceAll("\\s+", " ");
        }
    }

    private final class Http {
        private final Instance in;
        private final Deadline deadline;
        private final Signer signer;

        Http(Instance in, Deadline deadline) {
            this.in = in;
            this.deadline = deadline;
            this.signer = new Signer(in);
        }

        Response send(String method, String bucket, String key, Map<String, String> query,
                      Map<String, String> extra, byte[] body) {
            if (deadline.remainingMillis() <= 0) {
                throw new ApiException(0, "本次调用已超过 " + CALL_BUDGET_SECONDS + " 秒预算，请缩小操作范围后重试");
            }
            Target target = target(in, bucket, key);
            Map<String, String> params = query == null ? Map.of() : query;
            byte[] payload = body == null ? new byte[0] : body;
            Map<String, String> headers = signer.headers(method, target.host(), target.path(), params, extra, payload);
            String urlText = target.scheme() + "://" + target.host() + target.path()
                    + (params.isEmpty() ? "" : "?" + Uri.canonicalQuery(params));

            long started = System.nanoTime();
            HttpURLConnection connection = null;
            try {
                URL url = java.net.URI.create(urlText).toURL();
                connection = (HttpURLConnection) url.openConnection();
                connection.setRequestMethod(method);
                connection.setInstanceFollowRedirects(false);
                int timeout = (int) Math.min(requestTimeoutSeconds * 1000L,
                        Math.max(1000L, deadline.remainingMillis()));
                connection.setConnectTimeout(timeout);
                connection.setReadTimeout(timeout);
                connection.setRequestProperty("Accept-Encoding", "identity");
                for (Map.Entry<String, String> entry : headers.entrySet()) {
                    if (!"host".equalsIgnoreCase(entry.getKey())) {
                        connection.setRequestProperty(entry.getKey(), entry.getValue());
                    }
                }
                if (body != null) {
                    connection.setDoOutput(true);
                    connection.setFixedLengthStreamingMode(body.length);
                    try (OutputStream output = connection.getOutputStream()) {
                        output.write(body);
                    }
                }
                int status = connection.getResponseCode();
                InputStream input = status >= 400 ? connection.getErrorStream() : connection.getInputStream();
                byte[] raw = readLimited(input);
                String encoding = connection.getHeaderField("Content-Encoding");
                if (raw.length > 0 && encoding != null && encoding.toLowerCase(Locale.ROOT).contains("gzip")) {
                    raw = gunzip(raw);
                }
                Map<String, List<String>> headerFields = connection.getHeaderFields();
                long elapsed = (System.nanoTime() - started) / 1_000_000L;
                log(method + " " + target.scheme() + "://" + target.host() + target.path()
                        + " -> " + status + " (" + elapsed + "ms, " + raw.length + "B)");
                if (status >= 400 && raw.length > 0) {
                    log("响应: " + abbreviate(redact(new String(raw, StandardCharsets.UTF_8)), 2000));
                }
                return new Response(status, headerFields == null ? Map.of() : headerFields, raw);
            } catch (ApiException e) {
                throw e;
            } catch (SocketTimeoutException e) {
                throw new ApiException(0, redact("S3 请求超时（" + method + " " + target.path()
                        + "）：检查 Endpoint 网络连通性或提高 requestTimeoutSeconds"));
            } catch (SSLException e) {
                throw new ApiException(0, redact("TLS 握手失败（" + target.host()
                        + "）：确认 Endpoint 使用 HTTPS；Bucket 名带点号访问 AWS 时请改用 path 寻址"));
            } catch (Exception e) {
                throw new ApiException(0, redact("S3 网络请求失败（" + method + " " + target.host()
                        + target.path() + "）：" + safeMessage(e)));
            } finally {
                if (connection != null) {
                    connection.disconnect();
                }
            }
        }
    }
}
