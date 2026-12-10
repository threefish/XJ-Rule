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

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * s3-plugin 的本地 mock 测试。
 * <p>
 * 两个独立 HttpServer 模拟「两个账号/地域」。服务端用本文件内独立实现的 SigV4 参考校验器
 * 逐请求重算签名，不匹配就返回 403；因此工具侧签名只要有一处不规范，测试就会失败，
 * 而不是自我验证。运行方式：
 *
 * <pre>
 * javac -encoding UTF-8 --release 21 -cp src/main/java -d target/test-classes \
 *   src/main/java/cn/xjbpm/rule/plugin/api/PluginTool.java \
 *   src/main/java/cn/xjbpm/rule/plugin/s3/ObjectTool.java \
 *   src/test/java/cn/xjbpm/rule/plugin/s3/S3MockServerTest.java
 * java -Dstdout.encoding=UTF-8 -cp target/test-classes cn.xjbpm.rule.plugin.s3.S3MockServerTest
 * </pre>
 */
public class S3MockServerTest {

    private static final String EMPTY_SHA256 =
            "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855";
    private static final String LAST_MODIFIED = "Tue, 20 Oct 2026 08:00:00 GMT";
    private static final String LAST_MODIFIED_ISO = "2026-10-20T08:00:00.000Z";

    private static int checks;
    private static final List<String> failures = new ArrayList<>();

    public static void main(String[] args) throws Exception {
        Srv alpha = new Srv("alpha", "AKIDALPHA0001", "alphaSecretKey0001", "us-east-1");
        Srv beta = new Srv("beta", "AKIDBETA0002", "betaSecretKey0002", "us-east-1");
        alpha.start();
        beta.start();
        try {
            run(alpha, beta);
        } finally {
            alpha.stop();
            beta.stop();
        }
        System.out.println();
        System.out.println("checks=" + checks + ", failed=" + failures.size());
        if (!failures.isEmpty()) {
            System.out.println("--- 失败项 ---");
            failures.forEach(item -> System.out.println("  " + item));
            System.exit(1);
        }
        System.out.println("全部通过");
    }

    // ------------------------------------------------------------------ cases

    private static void run(Srv alpha, Srv beta) {
        ObjectTool rw = tool(config(List.of(
                instanceRow("alpha", alpha.port, alpha.ak, alpha.secret, true, null))));
        ObjectTool ro = tool(config(List.of(
                instanceRow("alpha", alpha.port, alpha.ak, alpha.secret, false, null))));

        endpointDerivation();
        buckets(alpha, rw);
        listObjects(alpha, rw);
        stat(alpha, rw);
        getObject(alpha, rw);
        putCopyDelete(alpha, rw);
        presign(alpha, rw, ro);
        errorMapping(alpha, rw);
        multiInstance(alpha, beta);
        configValidation(alpha);
    }

    private static void endpointDerivation() {
        section("端点推导（预签名，本地无请求）");
        ObjectTool aws = derived("aws", "us-east-1", null);
        ObjectTool awsPath = derived("aws", "us-east-1", "path");
        ObjectTool tencent = derived("tencent", "ap-guangzhou", null);
        ObjectTool aliyun = derived("aliyun", "cn-hangzhou", null);
        ObjectTool jd = derived("jd", "cn-north-1", null);
        ObjectTool jdVirtual = derived("jd", "cn-north-1", "virtual");

        String url = presignUrl(aws, "demo-bucket", "dir/a.txt");
        eq("AWS virtual host", "https://demo-bucket.s3.us-east-1.amazonaws.com/dir/a.txt",
                stripQuery(url));
        eq("AWS 预签名可复算", null, Ref.presignFailure(url, "GET", "AKIDDERIVE",
                "deriveSecretKey", "us-east-1"));

        url = presignUrl(awsPath, "my.dotted.bucket", "dir/a.txt");
        eq("AWS path + 点号 bucket", "https://s3.us-east-1.amazonaws.com/my.dotted.bucket/dir/a.txt",
                stripQuery(url));

        url = presignUrl(tencent, "demo-bucket", "dir/a.txt");
        eq("腾讯云 virtual host", "https://demo-bucket.cos.ap-guangzhou.myqcloud.com/dir/a.txt",
                stripQuery(url));
        eq("腾讯云预签名可复算", null, Ref.presignFailure(url, "GET", "AKIDDERIVE",
                "deriveSecretKey", "ap-guangzhou"));

        url = presignUrl(aliyun, "demo-bucket", "dir/a.txt");
        eq("阿里云 virtual host", "https://demo-bucket.s3.oss-cn-hangzhou.aliyuncs.com/dir/a.txt",
                stripQuery(url));
        eq("阿里云预签名可复算", null, Ref.presignFailure(url, "GET", "AKIDDERIVE",
                "deriveSecretKey", "cn-hangzhou"));

        url = presignUrl(jd, "demo-bucket", "dir/a.txt");
        eq("京东云默认 path 风格", "https://s3.cn-north-1.jdcloud-oss.com/demo-bucket/dir/a.txt",
                stripQuery(url));
        eq("京东云预签名可复算", null, Ref.presignFailure(url, "GET", "AKIDDERIVE",
                "deriveSecretKey", "cn-north-1"));

        url = presignUrl(jdVirtual, "demo-bucket", "dir/a.txt");
        eq("京东云显式 virtual", "https://demo-bucket.s3.cn-north-1.jdcloud-oss.com/dir/a.txt",
                stripQuery(url));

        url = presignUrl(aliyun, "demo-bucket", "a b/中文+x.txt");
        eq("预签名 key 编码一次",
                "https://demo-bucket.s3.oss-cn-hangzhou.aliyuncs.com/a%20b/%E4%B8%AD%E6%96%87%2Bx.txt",
                stripQuery(url));
        check("预签名不含 + 号空格", !stripQuery(url).contains("+"));
        check("预签名含 X-Amz-SignedHeaders",
                url.contains("X-Amz-SignedHeaders=host"));
        check("预签名 Credential 编码", url.contains("X-Amz-Credential=AKIDDERIVE%2F"));
        check("预签名 date 格式", url.matches(".*X-Amz-Date=\\d{8}T\\d{6}Z.*"));
        eq("预签名 GET 默认过期 600",
                "600", queryOf(url).get("X-Amz-Expires"));

        ObjectTool aliyunPath = derived("aliyun", "cn-hangzhou", "path");
        expectError("阿里云 path 风格被拒绝", "只支持 virtual-hosted",
                () -> presignUrl(aliyunPath, "demo-bucket", "a.txt"));

        ObjectTool badAliyun = derivedEndpoint("aliyun", "cn-hangzhou", "s3.cn-hangzhou.aliyuncs.com");
        expectError("阿里云 endpoint 前缀校验", "形如 s3.oss-cn-hangzhou.aliyuncs.com",
                () -> presignUrl(badAliyun, "demo-bucket", "a.txt"));

        ObjectTool badTencent = derivedEndpoint("tencent", "ap-guangzhou", "cos.ap-guangzhou.aliyuncs.com");
        expectError("腾讯云 endpoint 后缀校验", ".myqcloud.com",
                () -> presignUrl(badTencent, "demo-bucket", "a.txt"));
    }

    private static void buckets(Srv alpha, ObjectTool rw) {
        section("buckets");
        alpha.reset();
        Map<String, Object> out = call(rw, "action", "buckets");
        eq("buckets count", 4, out.get("count"));
        eq("buckets returned", 4, out.get("returned"));
        eq("buckets truncated", false, out.get("truncated"));
        List<?> list = (List<?>) out.get("buckets");
        eq("buckets 元素数", 4, list.size());
        Map<?, ?> first = (Map<?, ?>) list.get(0);
        eq("首个 bucket", "demo-bucket", first.get("name"));
        eq("bucket creationDate", "2026-01-01T00:00:00.000Z", first.get("creationDate"));

        Req req = alpha.last();
        eq("GET / 方法", "GET", req.method);
        eq("GET / 路径", "/", req.rawPath);
        check("Authorization 前缀与 AK",
                req.authorization != null
                        && req.authorization.startsWith("AWS4-HMAC-SHA256 Credential=AKIDALPHA0001/"));
        eq("空 body 哈希", EMPTY_SHA256, req.payloadHash);
        eq("GET 无 Content-Length", null, req.contentLength);
        eq("GET 未分块", null, req.transferEncoding);
        check("x-amz-date 格式", req.date != null && req.date.matches("\\d{8}T\\d{6}Z"));
        check("SignedHeaders 已排序", Ref.isSorted(Ref.signedHeadersOf(req.authorization)));
        contains("SignedHeaders 含 host", Ref.signedHeadersOf(req.authorization), "host");
        contains("SignedHeaders 含 x-amz-date", Ref.signedHeadersOf(req.authorization), "x-amz-date");
        contains("SignedHeaders 含 x-amz-content-sha256",
                Ref.signedHeadersOf(req.authorization), "x-amz-content-sha256");
        notContains("SignedHeaders 不含 content-type",
                Ref.signedHeadersOf(req.authorization), "content-type");
        eq("buckets 请求数", 1, alpha.count());

        out = call(rw, "action", "buckets", "keyword", "LOG");
        eq("buckets keyword count", 1, out.get("count"));
        eq("buckets keyword name", "logs-bucket",
                ((Map<?, ?>) ((List<?>) out.get("buckets")).get(0)).get("name"));

        out = call(rw, "action", "buckets", "limit", 2);
        eq("buckets limit returned", 2, out.get("returned"));
        eq("buckets limit count", 4, out.get("count"));
        eq("buckets limit truncated", true, out.get("truncated"));

        expectError("buckets limit 越界", "limit 必须在", () -> call(rw, "action", "buckets", "limit", 0));
    }

    private static void listObjects(Srv alpha, ObjectTool rw) {
        section("objects");
        alpha.reset();
        Map<String, Object> out = call(rw, "action", "objects", "bucket", "demo-bucket");
        eq("根目录对象数", 2, out.get("count"));
        List<?> keys = out.get("objects") instanceof List<?> l ? l : List.of();
        eq("根目录首个对象", "readme.md", ((Map<?, ?>) keys.get(0)).get("key"));
        List<?> prefixes = (List<?>) out.get("prefixes");
        eq("根目录前缀数", 4, prefixes.size());
        check("根目录前缀内容", prefixes.containsAll(List.of("archive/", "docs/", "images/", "logs/")));
        eq("根目录未截断", false, out.get("isTruncated"));

        Req req = alpha.last();
        contains("list-type=2", req.rawQuery, "list-type=2");
        contains("delimiter 已编码", req.rawQuery, "delimiter=%2F");
        contains("max-keys 默认 200", req.rawQuery, "max-keys=200");

        out = call(rw, "action", "objects", "bucket", "demo-bucket", "prefix", "docs/", "delimiter", "");
        eq("prefix 对象数", 2, out.get("count"));
        eq("prefix 首个对象", "docs/notes.txt",
                ((Map<?, ?>) ((List<?>) out.get("objects")).get(0)).get("key"));
        contains("prefix 已编码", alpha.last().rawQuery, "prefix=docs%2F");
        notContains("空 delimiter 不下发", alpha.last().rawQuery, "delimiter=");

        out = call(rw, "action", "objects", "bucket", "demo-bucket", "prefix", "a b/");
        contains("query 空格编码为 %20", alpha.last().rawQuery, "prefix=a%20b%2F");
        notContains("query 不含 + 号", alpha.last().rawQuery, "+");
        eq("不存在的 prefix", 0, out.get("count"));

        out = call(rw, "action", "objects", "bucket", "demo-bucket", "maxKeys", 2);
        eq("分页第 1 页截断", true, out.get("isTruncated"));
        String token = (String) out.get("nextToken");
        check("分页给出 nextToken", token != null && !token.isEmpty());
        eq("分页第 1 页前缀数", 2, ((List<?>) out.get("prefixes")).size());
        check("分页附 next 提示", out.get("next") != null);

        out = call(rw, "action", "objects", "bucket", "demo-bucket", "maxKeys", 2, "continuationToken", token);
        contains("continuation-token 已下发", alpha.last().rawQuery, "continuation-token=");
        eq("分页第 2 页截断", true, out.get("isTruncated"));
        List<?> page2Prefixes = (List<?>) out.get("prefixes");
        check("分页第 2 页前缀", page2Prefixes.containsAll(List.of("images/", "logs/")));

        out = call(rw, "action", "objects", "bucket", "demo-bucket", "maxKeys", 2,
                "continuationToken", out.get("nextToken"));
        eq("分页第 3 页对象数", 2, out.get("count"));
        eq("分页第 3 页结束", false, out.get("isTruncated"));

        out = call(rw, "action", "objects", "bucket", "demo-bucket", "startAfter", "docs/notes.txt", "delimiter", "");
        contains("start-after 已下发", alpha.last().rawQuery, "start-after=docs%2Fnotes.txt");
        eq("start-after 结果数", 5, out.get("count"));

        Map<?, ?> item = (Map<?, ?>) ((List<?>) call(rw, "action", "objects", "bucket", "demo-bucket",
                "prefix", "archive/", "delimiter", "").get("objects")).get(0);
        eq("对象 size", 8, ((Number) item.get("size")).intValue());
        check("对象 etag", String.valueOf(item.get("etag")).startsWith("\""));
        eq("对象 lastModified", LAST_MODIFIED_ISO, item.get("lastModified"));
        eq("对象 storageClass", "STANDARD", item.get("storageClass"));

        expectError("objects maxKeys 越界", "maxKeys 必须在",
                () -> call(rw, "action", "objects", "bucket", "demo-bucket", "maxKeys", 0));
        expectError("objects 缺 bucket", "bucket 必填",
                () -> call(rw, "action", "objects"));
        expectError("objects bucket 穿越", "bucket 名称不合法",
                () -> call(rw, "action", "objects", "bucket", "../x"));
        expectError("objects bucket 大写", "bucket 名称不合法",
                () -> call(rw, "action", "objects", "bucket", "Demo-Bucket"));
        expectError("objects bucket 不存在", "Bucket 不存在",
                () -> call(rw, "action", "objects", "bucket", "no-such"));
    }

    private static void stat(Srv alpha, ObjectTool rw) {
        section("stat");
        alpha.reset();
        Map<String, Object> out = call(rw, "action", "stat", "bucket", "demo-bucket", "key", "logs/app.log");
        eq("stat size", Fixtures.APP_LOG_BYTES.length, ((Number) out.get("size")).intValue());
        eq("stat contentType", "text/plain; charset=utf-8", out.get("contentType"));
        eq("stat etag", Fixtures.quote(Fixtures.md5(Fixtures.APP_LOG_BYTES)), out.get("etag"));
        eq("stat lastModified", LAST_MODIFIED, out.get("lastModified"));
        eq("stat storageClass", "STANDARD", out.get("storageClass"));
        Map<?, ?> meta = (Map<?, ?>) out.get("metadata");
        eq("stat metadata owner", "platform", meta.get("owner"));
        eq("stat metadata env", "prod", meta.get("env"));
        eq("stat HEAD 路径", "/demo-bucket/logs/app.log", alpha.last().rawPath);
        eq("stat 只发 HEAD", 1, alpha.count());

        out = call(rw, "action", "stat", "bucket", "demo-bucket", "key", "docs/report.json");
        eq("stat versionId", "v-2026-10-20", out.get("versionId"));

        alpha.reset();
        out = call(rw, "action", "stat", "bucket", "demo-bucket", "key", "中文 空格+x.txt");
        eq("编码 key 原样送达",
                "/demo-bucket/%E4%B8%AD%E6%96%87%20%E7%A9%BA%E6%A0%BC%2Bx.txt", alpha.last().rawPath);
        eq("编码 key 的 size", Fixtures.UNICODE_KEY_CONTENT.length(),
                ((Number) out.get("size")).intValue());

        expectError("key 控制字符", "控制字符",
                () -> call(rw, "action", "stat", "bucket", "demo-bucket", "key", "a\u0001b"));
        expectError("key 超长", "1024 字节",
                () -> call(rw, "action", "stat", "bucket", "demo-bucket", "key", "k".repeat(1025)));
        expectError("key 缺失", "key 必填",
                () -> call(rw, "action", "stat", "bucket", "demo-bucket"));
        expectError("stat 404", "资源不存在",
                () -> call(rw, "action", "stat", "bucket", "demo-bucket", "key", "missing.txt"));
    }

    private static void getObject(Srv alpha, ObjectTool rw) {
        section("get");
        alpha.reset();
        Map<String, Object> out = call(rw, "action", "get", "bucket", "demo-bucket", "key", "logs/app.log");
        eq("文本首段字节", 1024, out.get("bytes"));
        eq("文本首段截断", true, out.get("truncated"));
        eq("文本首段 nextOffset", 1024, out.get("nextOffset"));
        eq("文本 totalSize", Fixtures.APP_LOG_BYTES.length, ((Number) out.get("totalSize")).intValue());
        eq("文本编码", "utf-8", out.get("encoding"));
        eq("文本首段长度", 1024, ((String) out.get("text")).length());
        check("文本内容一致", ((String) out.get("text")).equals(Fixtures.APP_LOG.substring(0, 1024)));
        eq("Range 头", "bytes=0-1023", alpha.last().range);
        eq("get 先 HEAD 再 GET", 2, alpha.count());

        out = call(rw, "action", "get", "bucket", "demo-bucket", "key", "logs/app.log", "offset", 1024);
        eq("第二段字节", 1024, out.get("bytes"));
        eq("第二段 nextOffset", 2048, out.get("nextOffset"));
        eq("第二段 Range", "bytes=1024-2047", alpha.last().range);

        out = call(rw, "action", "get", "bucket", "demo-bucket", "key", "logs/app.log",
                "offset", Fixtures.APP_LOG_BYTES.length - 500);
        eq("末段字节", 500, out.get("bytes"));
        eq("末段结束", false, out.get("truncated"));
        eq("末段无 nextOffset", null, out.get("nextOffset"));

        out = call(rw, "action", "get", "bucket", "demo-bucket", "key", "logs/app.log",
                "offset", Fixtures.APP_LOG_BYTES.length);
        eq("offset=size 文本为空", "", out.get("text"));
        eq("offset=size 未截断", false, out.get("truncated"));
        expectError("offset 越界", "超出对象大小",
                () -> call(rw, "action", "get", "bucket", "demo-bucket", "key", "logs/app.log",
                        "offset", Fixtures.APP_LOG_BYTES.length + 1));
        expectError("length 越界", "length 必须在",
                () -> call(rw, "action", "get", "bucket", "demo-bucket", "key", "logs/app.log",
                        "length", 99999));

        alpha.reset();
        out = call(rw, "action", "get", "bucket", "demo-bucket", "key", "images/logo.png");
        eq("二进制不发 GET", 1, alpha.count());
        eq("二进制无 text", null, out.get("text"));
        eq("二进制 size", Fixtures.PNG.length, ((Number) out.get("size")).intValue());
        eq("二进制 contentType", "image/png", out.get("contentType"));
        eq("二进制 fileName", "logo.png", out.get("fileName"));
        eq("二进制 mimeType", "image/png", out.get("mimeType"));
        String fileUrl = (String) out.get("fileUrl");
        check("二进制 fileUrl 存在", fileUrl != null);
        check("二进制 fileUrl 主机", fileUrl != null && fileUrl.startsWith(
                "http://127.0.0.1:" + alpha.port + "/demo-bucket/images/logo.png?"));
        eq("二进制 fileUrl 可复算", null, Ref.presignFailure(fileUrl, "GET",
                alpha.ak, alpha.secret, "us-east-1"));
        check("二进制 presignExpiresAt", out.get("presignExpiresAt") != null);

        out = call(rw, "action", "get", "bucket", "demo-bucket", "key", "archive/data.bin", "asText", true);
        check("asText 强制文本", out.get("text") instanceof String);
        eq("asText 走 Range GET", "bytes=0-7", alpha.last().range);

        out = call(rw, "action", "get", "bucket", "demo-bucket", "key", "docs/notes.txt", "attach", true);
        eq("文本 attach 内容", Fixtures.NOTES_CONTENT, out.get("text"));
        check("文本 attach 也返回 fileUrl", out.get("fileUrl") != null);

        out = call(rw, "action", "get", "bucket", "demo-bucket", "key", "docs/notes.txt");
        eq("文本默认不返回 fileUrl", null, out.get("fileUrl"));
    }

    private static void putCopyDelete(Srv alpha, ObjectTool rw) {
        section("put / copy / delete");
        alpha.reset();
        Map<String, Object> out = call(rw, "action", "put", "bucket", "demo-bucket",
                "key", "uploads/new.txt", "content", "hello world", "confirm", true);
        eq("put size", 11, out.get("size"));
        eq("put etag", Fixtures.quote(Fixtures.md5("hello world".getBytes(StandardCharsets.UTF_8))),
                out.get("etag"));
        eq("put contentType 推断", "text/plain; charset=utf-8", out.get("contentType"));
        Req req = alpha.last();
        eq("put 方法", "PUT", req.method);
        eq("put body", "hello world", new String(req.body, StandardCharsets.UTF_8));
        eq("put 载荷哈希", Ref.sha256Hex("hello world".getBytes(StandardCharsets.UTF_8)), req.payloadHash);
        eq("put Content-Length", "11", req.contentLength);
        eq("put 未分块", null, req.transferEncoding);
        eq("put content-type 头", "text/plain; charset=utf-8", req.contentType);
        check("put SignedHeaders 未含 content-type",
                !Ref.signedHeadersOf(req.authorization).contains("content-type"));

        int before = alpha.count();
        expectError("ifAbsent 命中已存在", "对象已存在",
                () -> call(rw, "action", "put", "bucket", "demo-bucket", "key", "docs/notes.txt",
                        "content", "x", "ifAbsent", true, "confirm", true));
        eq("ifAbsent 只发一次 HEAD", before + 1, alpha.count());

        out = call(rw, "action", "put", "bucket", "demo-bucket", "key", "uploads/new2.txt",
                "content", "abc", "ifAbsent", true, "confirm", true);
        eq("ifAbsent 新建成功", 3, out.get("size"));

        out = call(rw, "action", "put", "bucket", "demo-bucket", "key", "uploads/blob.bin",
                "content", "{}", "contentType", "application/json", "confirm", true);
        eq("put 自定义 contentType", "application/json", out.get("contentType"));

        before = alpha.count();
        expectError("put 超限", "超过上限",
                () -> call(rw, "action", "put", "bucket", "demo-bucket", "key", "uploads/big.txt",
                        "content", "x".repeat(2000), "confirm", true));
        eq("put 超限零请求", before, alpha.count());

        alpha.reset();
        out = call(rw, "action", "copy", "bucket", "demo-bucket", "key", "中文 空格+x.txt",
                "destKey", "docs/copy 2.txt", "confirm", true);
        eq("copy source", "demo-bucket/中文 空格+x.txt", out.get("source"));
        eq("copy destination", "demo-bucket/docs/copy 2.txt", out.get("destination"));
        eq("copy metadataDirective", "COPY", out.get("metadataDirective"));
        check("copy etag", out.get("etag") != null);
        req = alpha.last();
        eq("copy 源已编码",
                "/demo-bucket/%E4%B8%AD%E6%96%87%20%E7%A9%BA%E6%A0%BC%2Bx.txt", req.copySource);
        eq("copy 目标已编码", "/demo-bucket/docs/copy%202.txt", req.rawPath);
        eq("copy 空 body", 0, req.body.length);
        eq("copy Content-Length", "0", req.contentLength);
        eq("copy 未分块", null, req.transferEncoding);
        eq("copy metadata-directive 头", "COPY", req.metadataDirective);
        contains("copy SignedHeaders 含 copy-source",
                Ref.signedHeadersOf(req.authorization), "x-amz-copy-source");

        out = call(rw, "action", "copy", "bucket", "demo-bucket", "key", "readme.md",
                "destKey", "readme-copy.md", "destBucket", "src-bucket", "confirm", true);
        eq("跨 bucket copy 目标", "src-bucket/readme-copy.md", out.get("destination"));
        eq("跨 bucket copy 路径", "/src-bucket/readme-copy.md", alpha.last().rawPath);

        alpha.reset();
        out = call(rw, "action", "delete", "bucket", "demo-bucket", "key", "uploads/new.txt",
                "confirm", true);
        eq("delete deleted", List.of("uploads/new.txt"), out.get("deleted"));
        eq("delete failed", 0, out.get("failedCount"));
        eq("delete 方法", "DELETE", alpha.last().method);
        eq("delete 路径", "/demo-bucket/uploads/new.txt", alpha.last().rawPath);

        out = call(rw, "action", "delete", "bucket", "demo-bucket",
                "keys", List.of("uploads/new2.txt", "uploads/blob.bin", "docs/copy 2.txt"),
                "confirm", true);
        eq("批量 delete 数量", 3, out.get("deletedCount"));

        out = call(rw, "action", "delete", "bucket", "demo-bucket", "key", "no-such-key.txt",
                "confirm", true);
        eq("delete 404 视为已删除", List.of("no-such-key.txt"), out.get("deleted"));

        int beforeDry = alpha.count();
        out = call(rw, "action", "delete", "bucket", "demo-bucket",
                "keys", List.of("a.txt", "b.txt"), "dryRun", true);
        eq("dryRun 只返回计划", true, out.get("dryRun"));
        eq("dryRun 数量", 2, out.get("count"));
        eq("dryRun 零请求", beforeDry, alpha.count());

        expectError("delete 单键失败", "删除失败",
                () -> call(rw, "action", "delete", "bucket", "demo-bucket", "key", "boom.txt",
                        "confirm", true));
        expectError("delete 缺 key", "key 或 keys",
                () -> call(rw, "action", "delete", "bucket", "demo-bucket", "confirm", true));
        expectError("delete 超 20 个 key", "最多删除 20",
                () -> call(rw, "action", "delete", "bucket", "demo-bucket",
                        "keys", java.util.stream.IntStream.range(0, 21).mapToObj(i -> "k" + i).toList(),
                        "confirm", true));
    }

    private static void presign(Srv alpha, ObjectTool rw, ObjectTool ro) {
        section("presign 与写入门禁");
        alpha.reset();
        Map<String, Object> out = call(rw, "action", "presign", "bucket", "demo-bucket",
                "key", "docs/report.json");
        eq("presign 零请求", 0, alpha.count());
        eq("presign method", "GET", out.get("method"));
        eq("presign expiresSeconds", 900, out.get("expiresSeconds"));
        String url = (String) out.get("url");
        contains("presign 过期参数", url, "X-Amz-Expires=900");
        eq("presign GET 可复算", null, Ref.presignFailure(url, "GET", alpha.ak, alpha.secret, "us-east-1"));

        out = call(rw, "action", "presign", "bucket", "demo-bucket", "key", "uploads/put.txt",
                "method", "PUT", "expiresSeconds", 120, "confirm", true);
        eq("presign PUT 零请求", 0, alpha.count());
        eq("presign PUT 可复算", null, Ref.presignFailure((String) out.get("url"), "PUT",
                alpha.ak, alpha.secret, "us-east-1"));
        expectError("presign method 非法", "只能是 GET 或 PUT",
                () -> call(rw, "action", "presign", "bucket", "demo-bucket", "key", "a.txt", "method", "DELETE"));
        expectError("presign expires 越界", "expiresSeconds 必须在",
                () -> call(rw, "action", "presign", "bucket", "demo-bucket", "key", "a.txt", "expiresSeconds", 10));

        int before = alpha.count();
        expectError("allowWrite=false put", "未开启写入",
                () -> call(ro, "action", "put", "bucket", "demo-bucket", "key", "x.txt",
                        "content", "x", "confirm", true));
        expectError("allowWrite=false copy", "未开启写入",
                () -> call(ro, "action", "copy", "bucket", "demo-bucket", "key", "readme.md",
                        "destKey", "x.md", "confirm", true));
        expectError("allowWrite=false delete", "未开启写入",
                () -> call(ro, "action", "delete", "bucket", "demo-bucket", "key", "x.txt", "confirm", true));
        expectError("allowWrite=false presign PUT", "未开启写入",
                () -> call(ro, "action", "presign", "bucket", "demo-bucket", "key", "x.txt",
                        "method", "PUT", "confirm", true));
        eq("只读实例零请求", before, alpha.count());

        out = call(ro, "action", "delete", "bucket", "demo-bucket", "key", "x.txt", "dryRun", true);
        eq("只读实例允许 dryRun", true, out.get("dryRun"));
        eq("只读实例 dryRun 零请求", before, alpha.count());

        expectError("缺 confirm put", "confirm=true",
                () -> call(rw, "action", "put", "bucket", "demo-bucket", "key", "x.txt", "content", "x"));
        expectError("缺 confirm copy", "confirm=true",
                () -> call(rw, "action", "copy", "bucket", "demo-bucket", "key", "readme.md",
                        "destKey", "x.md"));
        expectError("缺 confirm delete", "confirm=true",
                () -> call(rw, "action", "delete", "bucket", "demo-bucket", "key", "x.txt"));
        expectError("缺 confirm presign PUT", "confirm=true",
                () -> call(rw, "action", "presign", "bucket", "demo-bucket", "key", "x.txt", "method", "PUT"));
        eq("缺 confirm 零请求", before, alpha.count());
    }

    private static void errorMapping(Srv alpha, ObjectTool rw) {
        section("错误映射与脱敏");
        alpha.reset();
        String msg = error(() -> call(rw, "action", "stat", "bucket", "demo-bucket", "key", "denied.txt"));
        contains("HEAD 403 退回状态码提示", msg, "鉴权失败");
        contains("HEAD 403 带 requestId", msg, "requestId=");

        msg = error(() -> call(rw, "action", "objects", "bucket", "denied-bucket"));
        contains("403 AccessDenied 提示", msg, "权限不足");
        contains("403 带错误码", msg, "AccessDenied");

        msg = error(() -> call(rw, "action", "objects", "bucket", "expired-bucket"));
        contains("InvalidAccessKeyId 提示", msg, "AccessKey ID 不存在");

        msg = error(() -> call(rw, "action", "objects", "bucket", "skewed-bucket"));
        contains("时间偏差提示", msg, "时钟");

        msg = error(() -> call(rw, "action", "objects", "bucket", "no-such"));
        contains("NoSuchBucket 提示", msg, "Bucket 不存在");

        msg = error(() -> call(rw, "action", "objects", "bucket", "wrong-region"));
        contains("301 提示正确地域", msg, "eu-west-1");

        msg = error(() -> call(rw, "action", "objects", "bucket", "boom-bucket"));
        contains("5xx 提示", msg, "服务端错误");
        contains("5xx requestId", msg, "requestId=");

        msg = error(() -> call(rw, "action", "objects", "bucket", "html-bucket"));
        contains("HTML 错误页标题", msg, "502 Bad Gateway");
        notContains("HTML 标签不外泄", msg, "<html");
        notContains("HTML head 不外泄", msg, "<head");

        msg = error(() -> call(rw, "action", "objects", "bucket", "secret-bucket"));
        contains("错误体密钥被脱敏", msg, "***");
        notContains("错误体不含 AK", msg, alpha.ak);
        notContains("错误体不含 SK", msg, alpha.secret);

        msg = error(() -> call(rw, "action", "stat", "bucket", "demo-bucket", "key", "missing.txt"));
        contains("HEAD 404 提示资源不存在", msg, "资源不存在");

        msg = error(() -> call(rw, "action", "copy", "bucket", "demo-bucket", "key", "missing-src.txt",
                "destKey", "x.txt", "confirm", true));
        contains("NoSuchKey 提示", msg, "对象不存在");

        ObjectTool bad = tool(config(List.of(
                instanceRow("alpha", alpha.port, alpha.ak, "wrongSecretKey", true, null))));
        msg = error(() -> call(bad, "action", "buckets"));
        contains("错误 Secret 提示签名不匹配", msg, "签名不匹配");
        notContains("错误 Secret 不外泄", msg, "wrongSecretKey");

        expectError("未知 action", "不支持的 action",
                () -> call(rw, "action", "explode"));
        expectError("未知实例", "未找到实例",
                () -> call(rw, "action", "buckets", "instance", "ghost"));
        expectError("缺 action", "action 必填",
                () -> call(rw));
    }

    private static void multiInstance(Srv alpha, Srv beta) {
        section("多实例隔离");
        beta.reset();
        int alphaBefore = alpha.count();
        ObjectTool betaTool = tool(config(List.of(
                instanceRow("beta", beta.port, beta.ak, beta.secret, false, null))));
        Map<String, Object> out = call(betaTool, "action", "buckets");
        eq("beta 收到的请求数", 1, beta.count());
        eq("alpha 未收到 beta 请求", alphaBefore, alpha.count());
        eq("beta 数据", 4, out.get("count"));
        check("beta Authorization 使用 beta AK",
                beta.last().authorization.contains("Credential=AKIDBETA0002/"));
        boolean leaked = beta.history.stream()
                .anyMatch(r -> r.authorization != null && r.authorization.contains("AKIDALPHA0001"));
        check("beta 从未收到 alpha 凭据", !leaked);

        alpha.reset();
        ObjectTool sts = tool(config(List.of(
                instanceRow("sts", alpha.port, alpha.ak, alpha.secret, false, "SESSION-TOKEN-123"))));
        call(sts, "action", "buckets");
        Req req = alpha.last();
        eq("session token 头", "SESSION-TOKEN-123", req.token);
        contains("session token 参与签名",
                Ref.signedHeadersOf(req.authorization), "x-amz-security-token");
    }

    private static void configValidation(Srv alpha) {
        section("配置校验（零请求）");
        int before = alpha.count();

        List<Map<String, Object>> many = new ArrayList<>();
        for (int i = 0; i < 11; i++) {
            many.add(instanceRow("i" + i, alpha.port, "AK", "SK", false, null));
        }
        expectConfigError("实例超过 10 行", "最多 10 行", many);

        List<Map<String, Object>> dup = List.of(
                instanceRow("same", alpha.port, "AK", "SK", false, null),
                instanceRow("same", alpha.port, "AK2", "SK2", false, null));
        expectConfigError("实例名重复", "实例名称重复", dup);

        List<Map<String, Object>> noEndpoint = List.of(row("x", "custom", "us-east-1", null, "AK", "SK"));
        expectConfigError("custom 缺 endpoint", "必须填写 endpoint", noEndpoint);

        List<Map<String, Object>> bareIp = List.of(row("x", "custom", "us-east-1", "10.0.0.8", "AK", "SK"));
        expectConfigError("裸 IP endpoint", "不能是裸 IP", bareIp);

        List<Map<String, Object>> scheme = List.of(
                row("x", "custom", "us-east-1", "https://s3.amazonaws.com", "AK", "SK"));
        expectConfigError("endpoint 带 scheme", "不要带 scheme", scheme);

        List<Map<String, Object>> path = List.of(
                row("x", "custom", "us-east-1", "s3.amazonaws.com/path", "AK", "SK"));
        expectConfigError("endpoint 带路径", "只能是 host", path);

        List<Map<String, Object>> aliyunPath = List.of(
                row("x", "aliyun", "cn-hangzhou", "s3.oss-cn-hangzhou.aliyuncs.com", "AK", "SK", "path"));
        expectConfigError("阿里云 path 配置", "只支持 virtual-hosted", aliyunPath);

        List<Map<String, Object>> badProvider = List.of(
                row("x", "minio", "us-east-1", "minio.example.com", "AK", "SK"));
        expectConfigError("非法 provider", "provider 必须是", badProvider);

        List<Map<String, Object>> badRegion = List.of(
                row("x", "aws", "US-EAST-1", null, "AK", "SK"));
        expectConfigError("非法 region", "region 不合法", badRegion);

        List<Map<String, Object>> badName = List.of(
                row("bad.name", "aws", "us-east-1", null, "AK", "SK"));
        expectConfigError("非法实例名", "实例名称", badName);

        List<Map<String, Object>> missingSk = List.of(row("x", "aws", "us-east-1", null, "AK", null));
        expectConfigError("缺 Secret", "缺少 accessKeySecret", missingSk);

        Map<String, Object> badDefault = config(List.of(
                instanceRow("alpha", alpha.port, "AK", "SK", false, null)));
        badDefault.put("defaultInstance", "nope");
        expectConfigError("defaultInstance 不存在", "不在 instances 中", badDefault);

        Map<String, Object> badTimeout = config(List.of(
                instanceRow("alpha", alpha.port, "AK", "SK", false, null)));
        badTimeout.put("requestTimeoutSeconds", 2);
        expectConfigError("超时越界", "requestTimeoutSeconds 必须在", badTimeout);

        Map<String, Object> badPresign = config(List.of(
                instanceRow("alpha", alpha.port, "AK", "SK", false, null)));
        badPresign.put("presignExpiresSeconds", 30);
        expectConfigError("预签名有效期越界", "presignExpiresSeconds 必须在", badPresign);

        Map<String, Object> empty = new LinkedHashMap<>();
        empty.put("instances", List.of());
        expectConfigError("实例为空", "至少配置一行", empty);

        Map<String, Object> noRows = new LinkedHashMap<>();
        expectConfigError("instances 缺失", "instances 必须是数组", noRows);

        eq("配置错误零请求", before, alpha.count());
    }

    // ------------------------------------------------------------- assertions

    private static void section(String name) {
        System.out.println();
        System.out.println("== " + name);
    }

    private static void check(String label, boolean ok) {
        checks++;
        if (!ok) {
            failures.add(label);
            System.out.println("  FAIL " + label);
        }
    }

    private static void eq(String label, Object expected, Object actual) {
        boolean ok = expected == null ? actual == null : expected.equals(actual);
        check(label + "（期望 " + expected + "，实际 " + actual + "）", ok);
    }

    private static void contains(String label, String text, String needle) {
        check(label + "（缺少「" + needle + "」，实际：" + text + "）", text != null && text.contains(needle));
    }

    private static void notContains(String label, String text, String needle) {
        check(label + "（不应包含「" + needle + "」，实际：" + text + "）",
                text == null || !text.contains(needle));
    }

    private static String error(Runnable body) {
        try {
            body.run();
            return null;
        } catch (Throwable t) {
            String message = t.getMessage();
            return message == null || message.isBlank() ? t.getClass().getSimpleName() : message;
        }
    }

    private static String expectError(String label, String needle, Runnable body) {
        String message = error(body);
        check(label + " 应抛出异常", message != null);
        if (message != null) {
            check(label + " 消息含「" + needle + "」，实际：" + message, message.contains(needle));
        }
        return message == null ? "" : message;
    }

    private static void expectConfigError(String label, String needle, List<Map<String, Object>> rows) {
        expectConfigError(label, needle, config(rows));
    }

    private static void expectConfigError(String label, String needle, Map<String, Object> cfg) {
        String message = error(() -> call(tool(cfg), "action", "buckets"));
        check(label + " 应在配置阶段失败", message != null && message.contains("S3 插件配置有误"));
        if (message != null) {
            check(label + " 消息含「" + needle + "」，实际：" + message, message.contains(needle));
        }
    }

    // ------------------------------------------------------------ tool config

    private static ObjectTool tool(Map<String, Object> config) {
        ObjectTool tool = new ObjectTool();
        tool.configure(config);
        return tool;
    }

    private static Map<String, Object> config(List<Map<String, Object>> rows) {
        Map<String, Object> cfg = new LinkedHashMap<>();
        cfg.put("instances", rows);
        cfg.put("allowHttpEndpoint", true);
        cfg.put("maxGetBytes", 1024);
        cfg.put("maxPutBytes", 1024);
        cfg.put("presignExpiresSeconds", 900);
        cfg.put("requestTimeoutSeconds", 5);
        return cfg;
    }

    private static Map<String, Object> instanceRow(String name, int port, String ak, String secret,
                                                   boolean allowWrite, String sessionToken) {
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("name", name);
        row.put("provider", "custom");
        row.put("region", "us-east-1");
        row.put("endpoint", "http://127.0.0.1:" + port);
        row.put("accessKeyId", ak);
        row.put("accessKeySecret", secret);
        if (sessionToken != null) {
            row.put("sessionToken", sessionToken);
        }
        row.put("allowWrite", allowWrite);
        return row;
    }

    private static Map<String, Object> row(String name, String provider, String region,
                                           String endpoint, String ak, String secret) {
        return row(name, provider, region, endpoint, ak, secret, null);
    }

    private static Map<String, Object> row(String name, String provider, String region,
                                           String endpoint, String ak, String secret, String style) {
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("name", name);
        row.put("provider", provider);
        row.put("region", region);
        if (endpoint != null) {
            row.put("endpoint", endpoint);
        }
        if (ak != null) {
            row.put("accessKeyId", ak);
        }
        if (secret != null) {
            row.put("accessKeySecret", secret);
        }
        if (style != null) {
            row.put("addressingStyle", style);
        }
        return row;
    }

    private static ObjectTool derived(String provider, String region, String style) {
        return derivedEndpoint(provider, region, null, style);
    }

    private static ObjectTool derivedEndpoint(String provider, String region, String endpoint) {
        return derivedEndpoint(provider, region, endpoint, null);
    }

    private static ObjectTool derivedEndpoint(String provider, String region, String endpoint, String style) {
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("name", "derive");
        row.put("provider", provider);
        row.put("region", region);
        if (endpoint != null) {
            row.put("endpoint", endpoint);
        }
        row.put("accessKeyId", "AKIDDERIVE");
        row.put("accessKeySecret", "deriveSecretKey");
        if (style != null) {
            row.put("addressingStyle", style);
        }
        Map<String, Object> cfg = new LinkedHashMap<>();
        cfg.put("instances", List.of(row));
        return tool(cfg);
    }

    private static String presignUrl(ObjectTool tool, String bucket, String key) {
        Map<String, Object> out = call(tool, "action", "presign", "bucket", bucket, "key", key);
        return (String) out.get("url");
    }

    private static String stripQuery(String url) {
        int index = url.indexOf('?');
        return index < 0 ? url : url.substring(0, index);
    }

    private static Map<String, String> queryOf(String url) {
        return Ref.queryMap(URI.create(url).getRawQuery());
    }

    private static Map<String, Object> call(ObjectTool tool, Object... kv) {
        Map<String, Object> args = new LinkedHashMap<>();
        for (int i = 0; i + 1 < kv.length; i += 2) {
            args.put(String.valueOf(kv[i]), kv[i + 1]);
        }
        try {
            Object out = tool.execute(args);
            if (!(out instanceof Map<?, ?> map)) {
                throw new IllegalStateException("返回结果不是 Map：" + out);
            }
            Map<String, Object> copy = new LinkedHashMap<>();
            map.forEach((k, v) -> copy.put(String.valueOf(k), v));
            return copy;
        } catch (RuntimeException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalStateException(e.getMessage(), e);
        }
    }

    // ------------------------------------------------------------- mock server

    private static final class Req {
        final String method;
        final String rawPath;
        final String rawQuery;
        final String authorization;
        final String date;
        final String payloadHash;
        final String contentType;
        final String copySource;
        final String metadataDirective;
        final String range;
        final String token;
        final String contentLength;
        final String transferEncoding;
        final byte[] body;

        Req(HttpExchange ex, byte[] body) {
            this.method = ex.getRequestMethod();
            this.rawPath = ex.getRequestURI().getRawPath();
            this.rawQuery = ex.getRequestURI().getRawQuery();
            this.authorization = header(ex, "Authorization");
            this.date = header(ex, "x-amz-date");
            this.payloadHash = header(ex, "x-amz-content-sha256");
            this.contentType = header(ex, "Content-Type");
            this.copySource = header(ex, "x-amz-copy-source");
            this.metadataDirective = header(ex, "x-amz-metadata-directive");
            this.range = header(ex, "Range");
            this.token = header(ex, "x-amz-security-token");
            this.contentLength = header(ex, "Content-Length");
            this.transferEncoding = header(ex, "Transfer-Encoding");
            this.body = body;
        }

        private static String header(HttpExchange ex, String name) {
            return ex.getRequestHeaders().getFirst(name);
        }
    }

    private static final class Obj {
        final byte[] data;
        final String contentType;
        final Map<String, String> meta;
        final String versionId;

        Obj(byte[] data, String contentType, Map<String, String> meta, String versionId) {
            this.data = data;
            this.contentType = contentType;
            this.meta = meta;
            this.versionId = versionId;
        }

        String etag() {
            return Fixtures.quote(Fixtures.md5(data));
        }
    }

    private static final class Srv {
        final String name;
        final String ak;
        final String secret;
        final String region;
        private final HttpServer server;
        private final List<Req> history = Collections.synchronizedList(new ArrayList<>());
        private final Map<String, Obj> objects = new LinkedHashMap<>();
        private final Set<String> buckets = new LinkedHashSet<>();
        final int port;
        private int requestId;

        Srv(String name, String ak, String secret, String region) throws IOException {
            this.name = name;
            this.ak = ak;
            this.secret = secret;
            this.region = region;
            this.server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            this.port = server.getAddress().getPort();
            server.createContext("/", this::handle);
            server.setExecutor(null);
            seed();
        }

        void start() {
            server.start();
        }

        void stop() {
            server.stop(0);
        }

        void reset() {
            history.clear();
        }

        int count() {
            return history.size();
        }

        Req last() {
            synchronized (history) {
                return history.isEmpty() ? null : history.get(history.size() - 1);
            }
        }

        private void seed() {
            buckets.add("demo-bucket");
            buckets.add("logs-bucket");
            buckets.add("src-bucket");
            buckets.add("empty-bucket");

            store("demo-bucket", "logs/app.log", Fixtures.APP_LOG.getBytes(StandardCharsets.UTF_8),
                    "text/plain; charset=utf-8", Map.of("owner", "platform", "env", "prod"), null);
            store("demo-bucket", "docs/report.json", Fixtures.REPORT.getBytes(StandardCharsets.UTF_8),
                    "application/json", Map.of(), "v-2026-10-20");
            store("demo-bucket", "docs/notes.txt", Fixtures.NOTES_CONTENT.getBytes(StandardCharsets.UTF_8),
                    "text/plain; charset=utf-8", Map.of(), null);
            store("demo-bucket", "images/logo.png", Fixtures.PNG, "image/png", Map.of(), null);
            store("demo-bucket", "archive/data.bin", Fixtures.BINARY, "application/octet-stream", Map.of(), null);
            store("demo-bucket", "readme.md", "# demo\n".getBytes(StandardCharsets.UTF_8),
                    "text/markdown; charset=utf-8", Map.of(), null);
            store("demo-bucket", "中文 空格+x.txt", Fixtures.UNICODE_KEY_CONTENT.getBytes(StandardCharsets.UTF_8),
                    "text/plain; charset=utf-8", Map.of(), null);
            store("logs-bucket", "access.log", "access\n".getBytes(StandardCharsets.UTF_8),
                    "text/plain; charset=utf-8", Map.of(), null);
        }

        private void store(String bucket, String key, byte[] data, String contentType,
                           Map<String, String> meta, String versionId) {
            objects.put(bucket + "/" + key, new Obj(data, contentType, meta, versionId));
        }

        private void handle(HttpExchange ex) throws IOException {
            byte[] body = readAll(ex.getRequestBody());
            Req req = new Req(ex, body);
            history.add(req);

            String failure = Ref.verify(ex, body, ak, secret, region);
            if (failure != null) {
                error(ex, 403, "SignatureDoesNotMatch", failure, nextRequestId());
                return;
            }
            route(ex, req);
        }

        private void route(HttpExchange ex, Req req) throws IOException {
            String decoded = Ref.pctDecode(req.rawPath == null || req.rawPath.isEmpty() ? "/" : req.rawPath);
            String[] segments = decoded.substring(1).split("/", -1);
            String bucket = segments.length > 0 && !segments[0].isEmpty() ? segments[0] : null;
            String key = null;
            if (segments.length > 1) {
                key = String.join("/", Arrays.copyOfRange(segments, 1, segments.length));
                if (key.isEmpty()) {
                    key = null;
                }
            }
            Map<String, String> query = Ref.queryMap(req.rawQuery);

            if ("wrong-region".equals(bucket)) {
                ex.getResponseHeaders().set("x-amz-bucket-region", "eu-west-1");
                error(ex, 301, "PermanentRedirect", "the bucket you are attempting to access must be addressed using the specified endpoint", nextRequestId());
                return;
            }
            if ("no-such".equals(bucket)) {
                error(ex, 404, "NoSuchBucket", "the specified bucket does not exist", nextRequestId());
                return;
            }
            if ("denied-bucket".equals(bucket)) {
                error(ex, 403, "AccessDenied", "access denied by bucket policy", nextRequestId());
                return;
            }
            if ("expired-bucket".equals(bucket)) {
                error(ex, 403, "InvalidAccessKeyId", "the access key id you provided does not exist", nextRequestId());
                return;
            }
            if ("skewed-bucket".equals(bucket)) {
                error(ex, 403, "RequestTimeTooSkewed", "the difference between the request time and the current time is too large", nextRequestId());
                return;
            }
            if ("boom-bucket".equals(bucket)) {
                error(ex, 500, "InternalError", "we encountered an internal error", nextRequestId());
                return;
            }
            if ("html-bucket".equals(bucket)) {
                html(ex, 400, "<html><head><title>502 Bad Gateway</title></head>"
                        + "<body><h1>502 Bad Gateway</h1></body></html>");
                return;
            }
            if ("secret-bucket".equals(bucket)) {
                error(ex, 400, "InvalidRequest", "bad request for " + ak + " / " + secret, nextRequestId());
                return;
            }
            if (bucket != null && !buckets.contains(bucket)) {
                error(ex, 404, "NoSuchBucket", "the specified bucket does not exist", nextRequestId());
                return;
            }

            if (key != null) {
                switch (key) {
                    case "denied.txt" -> {
                        error(ex, 403, "AccessDenied", "access denied", nextRequestId());
                        return;
                    }
                    case "boom.txt" -> {
                        error(ex, 500, "InternalError", "we encountered an internal error", nextRequestId());
                        return;
                    }
                    default -> {
                    }
                }
            }

            switch (req.method) {
                case "GET" -> {
                    if (bucket == null) {
                        listBuckets(ex);
                    } else if (key == null) {
                        listObjects(ex, bucket, query);
                    } else {
                        getObject(ex, bucket, key, req.range);
                    }
                }
                case "HEAD" -> {
                    if (key == null) {
                        error(ex, 400, "InvalidRequest", "HEAD requires a key", nextRequestId());
                    } else {
                        headObject(ex, bucket, key);
                    }
                }
                case "PUT" -> {
                    if (key == null) {
                        error(ex, 400, "InvalidRequest", "PUT requires a key", nextRequestId());
                    } else if (req.copySource != null) {
                        copyObject(ex, bucket, key, req.copySource, req.metadataDirective);
                    } else {
                        putObject(ex, bucket, key, req);
                    }
                }
                case "DELETE" -> {
                    if (key == null) {
                        error(ex, 400, "InvalidRequest", "DELETE requires a key", nextRequestId());
                    } else {
                        deleteObject(ex, bucket, key);
                    }
                }
                default -> error(ex, 400, "InvalidRequest", "unsupported method " + req.method, nextRequestId());
            }
        }

        private void listBuckets(HttpExchange ex) throws IOException {
            StringBuilder xml = new StringBuilder();
            xml.append("<?xml version=\"1.0\" encoding=\"UTF-8\"?>")
                    .append("<ListAllMyBucketsResult><Owner><ID>xj-test</ID></Owner><Buckets>");
            for (String bucket : buckets) {
                xml.append("<Bucket><Name>").append(xmlEscape(bucket))
                        .append("</Name><CreationDate>2026-01-01T00:00:00.000Z</CreationDate></Bucket>");
            }
            xml.append("</Buckets></ListAllMyBucketsResult>");
            xml(ex, 200, xml.toString());
        }

        private void listObjects(HttpExchange ex, String bucket, Map<String, String> query) throws IOException {
            String prefix = query.getOrDefault("prefix", "");
            String delimiter = query.get("delimiter");
            int maxKeys = Integer.parseInt(query.getOrDefault("max-keys", "1000"));
            String token = query.get("continuation-token");
            String startAfter = query.get("start-after");

            List<String> keys = new ArrayList<>();
            String bucketPrefix = bucket + "/";
            for (String full : objects.keySet()) {
                if (full.startsWith(bucketPrefix)) {
                    keys.add(full.substring(bucketPrefix.length()));
                }
            }
            keys.sort(String::compareTo);
            keys.removeIf(k -> !k.startsWith(prefix));

            String after = startAfter;
            if (token != null) {
                after = new String(Base64.getDecoder().decode(token), StandardCharsets.UTF_8);
            }
            if (after != null) {
                String boundary = after;
                keys.removeIf(k -> k.compareTo(boundary) <= 0);
            }

            List<String> contents = new ArrayList<>();
            LinkedHashSet<String> prefixes = new LinkedHashSet<>();
            List<String[]> entries = new ArrayList<>();
            for (String k : keys) {
                if (delimiter != null && !delimiter.isEmpty()) {
                    int index = k.indexOf(delimiter, Math.min(prefix.length(), k.length()));
                    if (index >= 0) {
                        String common = k.substring(0, index + delimiter.length());
                        if (prefixes.add(common)) {
                            entries.add(new String[]{common, "prefix"});
                        }
                        continue;
                    }
                }
                contents.add(k);
                entries.add(new String[]{k, "object"});
            }

            boolean truncated = entries.size() > maxKeys;
            List<String[]> page = truncated ? entries.subList(0, maxKeys) : entries;

            StringBuilder xml = new StringBuilder();
            xml.append("<?xml version=\"1.0\" encoding=\"UTF-8\"?>")
                    .append("<ListBucketResult><Name>").append(xmlEscape(bucket)).append("</Name>")
                    .append("<Prefix>").append(xmlEscape(prefix)).append("</Prefix>")
                    .append("<KeyCount>").append(page.size()).append("</KeyCount>")
                    .append("<MaxKeys>").append(maxKeys).append("</MaxKeys>")
                    .append("<IsTruncated>").append(truncated).append("</IsTruncated>");
            for (String[] entry : page) {
                if ("object".equals(entry[1])) {
                    Obj obj = objects.get(bucket + "/" + entry[0]);
                    xml.append("<Contents><Key>").append(xmlEscape(entry[0])).append("</Key>")
                            .append("<LastModified>").append(LAST_MODIFIED_ISO).append("</LastModified>")
                            .append("<ETag>").append(xmlEscape(obj.etag())).append("</ETag>")
                            .append("<Size>").append(obj.data.length).append("</Size>")
                            .append("<StorageClass>STANDARD</StorageClass></Contents>");
                } else {
                    xml.append("<CommonPrefixes><Prefix>").append(xmlEscape(entry[0]))
                            .append("</Prefix></CommonPrefixes>");
                }
            }
            if (truncated) {
                String[] lastEntry = page.get(page.size() - 1);
                String boundary = "prefix".equals(lastEntry[1])
                        ? lastEntry[0] + "\uffff"
                        : lastEntry[0];
                xml.append("<NextContinuationToken>")
                        .append(Base64.getEncoder().encodeToString(
                                boundary.getBytes(StandardCharsets.UTF_8)))
                        .append("</NextContinuationToken>");
            }
            xml.append("</ListBucketResult>");
            xml(ex, 200, xml.toString());
        }

        private void headObject(HttpExchange ex, String bucket, String key) throws IOException {
            Obj obj = objects.get(bucket + "/" + key);
            if (obj == null) {
                ex.getResponseHeaders().set("x-amz-request-id", nextRequestId());
                ex.sendResponseHeaders(404, -1);
                ex.close();
                return;
            }
            ex.getResponseHeaders().set("Content-Length", String.valueOf(obj.data.length));
            ex.getResponseHeaders().set("Content-Type", obj.contentType);
            ex.getResponseHeaders().set("ETag", obj.etag());
            ex.getResponseHeaders().set("Last-Modified", LAST_MODIFIED);
            ex.getResponseHeaders().set("x-amz-storage-class", "STANDARD");
            ex.getResponseHeaders().set("x-amz-request-id", nextRequestId());
            if (obj.versionId != null) {
                ex.getResponseHeaders().set("x-amz-version-id", obj.versionId);
            }
            for (Map.Entry<String, String> entry : obj.meta.entrySet()) {
                ex.getResponseHeaders().set("x-amz-meta-" + entry.getKey(), entry.getValue());
            }
            ex.sendResponseHeaders(200, -1);
            ex.close();
        }

        private void getObject(HttpExchange ex, String bucket, String key, String range) throws IOException {
            Obj obj = objects.get(bucket + "/" + key);
            if (obj == null) {
                error(ex, 404, "NoSuchKey", "the specified key does not exist", nextRequestId());
                return;
            }
            byte[] data = obj.data;
            if (range != null && range.startsWith("bytes=")) {
                String spec = range.substring("bytes=".length());
                int dash = spec.indexOf('-');
                int start = Integer.parseInt(spec.substring(0, dash));
                int end = Integer.parseInt(spec.substring(dash + 1));
                if (start >= data.length) {
                    error(ex, 416, "InvalidRange", "the requested range is not satisfiable", nextRequestId());
                    return;
                }
                end = Math.min(end, data.length - 1);
                byte[] slice = Arrays.copyOfRange(data, start, end + 1);
                ex.getResponseHeaders().set("Content-Range",
                        "bytes " + start + "-" + end + "/" + data.length);
                ex.getResponseHeaders().set("Content-Type", obj.contentType);
                ex.getResponseHeaders().set("ETag", obj.etag());
                ex.sendResponseHeaders(206, slice.length);
                try (OutputStream out = ex.getResponseBody()) {
                    out.write(slice);
                }
                return;
            }
            ex.getResponseHeaders().set("Content-Type", obj.contentType);
            ex.getResponseHeaders().set("ETag", obj.etag());
            ex.sendResponseHeaders(200, data.length);
            try (OutputStream out = ex.getResponseBody()) {
                out.write(data);
            }
        }

        private void putObject(HttpExchange ex, String bucket, String key, Req req) throws IOException {
            String contentType = req.contentType == null ? "application/octet-stream" : req.contentType;
            store(bucket, key, req.body, contentType, Map.of(), null);
            ex.getResponseHeaders().set("ETag", Fixtures.quote(Fixtures.md5(req.body)));
            ex.sendResponseHeaders(200, -1);
            ex.close();
        }

        private void copyObject(HttpExchange ex, String bucket, String destKey,
                                String copySource, String directive) throws IOException {
            String source = Ref.pctDecode(copySource);
            if (source.startsWith("/")) {
                source = source.substring(1);
            }
            Obj obj = objects.get(source);
            if (obj == null) {
                error(ex, 404, "NoSuchKey", "copy source not found: " + source, nextRequestId());
                return;
            }
            String contentType = "REPLACE".equalsIgnoreCase(directive)
                    ? "application/octet-stream" : obj.contentType;
            store(bucket, destKey, obj.data, contentType, Map.of(), null);
            String body = "<?xml version=\"1.0\" encoding=\"UTF-8\"?>"
                    + "<CopyObjectResult><ETag>" + xmlEscape(obj.etag()) + "</ETag>"
                    + "<LastModified>" + LAST_MODIFIED_ISO + "</LastModified></CopyObjectResult>";
            xml(ex, 200, body);
        }

        private void deleteObject(HttpExchange ex, String bucket, String key) throws IOException {
            Obj removed = objects.remove(bucket + "/" + key);
            if (removed == null) {
                error(ex, 404, "NoSuchKey", "the specified key does not exist", nextRequestId());
                return;
            }
            ex.sendResponseHeaders(204, -1);
            ex.close();
        }

        private String nextRequestId() {
            requestId++;
            return "req-" + name + "-" + requestId;
        }

        private void error(HttpExchange ex, int status, String code, String message, String requestId)
                throws IOException {
            ex.getResponseHeaders().set("x-amz-request-id", requestId);
            boolean head = "HEAD".equalsIgnoreCase(ex.getRequestMethod());
            String body = "<?xml version=\"1.0\" encoding=\"UTF-8\"?><Error><Code>" + code
                    + "</Code><Message>" + xmlEscape(message) + "</Message><RequestId>"
                    + requestId + "</RequestId></Error>";
            if (head) {
                ex.sendResponseHeaders(status, -1);
                ex.close();
                return;
            }
            xml(ex, status, body);
        }

        private void xml(HttpExchange ex, int status, String body) throws IOException {
            byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
            ex.getResponseHeaders().set("Content-Type", "application/xml");
            ex.sendResponseHeaders(status, bytes.length);
            try (OutputStream out = ex.getResponseBody()) {
                out.write(bytes);
            }
        }

        private void html(HttpExchange ex, int status, String body) throws IOException {
            byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
            ex.getResponseHeaders().set("Content-Type", "text/html; charset=utf-8");
            ex.sendResponseHeaders(status, bytes.length);
            try (OutputStream out = ex.getResponseBody()) {
                out.write(bytes);
            }
        }

        private static byte[] readAll(InputStream input) throws IOException {
            try (InputStream in = input; ByteArrayOutputStream out = new ByteArrayOutputStream()) {
                byte[] buffer = new byte[8192];
                int read;
                while ((read = in.read(buffer)) != -1) {
                    out.write(buffer, 0, read);
                }
                return out.toByteArray();
            }
        }
    }

    // --------------------------------------------------------- reference SigV4

    /**
     * 独立实现的 SigV4 参考校验器：只读取 HTTP 请求本身，不调用被测代码。
     */
    private static final class Ref {

        static String verify(HttpExchange ex, byte[] body, String ak, String secret, String region) {
            String authorization = ex.getRequestHeaders().getFirst("Authorization");
            if (authorization == null) {
                return "MissingAuthorization";
            }
            String prefix = "AWS4-HMAC-SHA256 ";
            if (!authorization.startsWith(prefix)) {
                return "UnsupportedAlgorithm";
            }
            Map<String, String> parts = new LinkedHashMap<>();
            for (String part : authorization.substring(prefix.length()).split(",")) {
                int index = part.indexOf('=');
                if (index > 0) {
                    parts.put(part.substring(0, index).trim(), part.substring(index + 1).trim());
                }
            }
            String credential = parts.get("Credential");
            if (credential == null) {
                return "MissingCredential";
            }
            String[] scope = credential.split("/");
            if (scope.length != 5) {
                return "BadCredentialScope:" + credential;
            }
            if (!scope[0].equals(ak)) {
                return "UnknownAccessKey:" + scope[0];
            }
            if (!"s3".equals(scope[3]) || !"aws4_request".equals(scope[4])) {
                return "BadServiceScope:" + credential;
            }
            if (!region.equals(scope[2])) {
                return "BadRegion:" + scope[2];
            }
            String signedHeaders = parts.get("SignedHeaders");
            String signature = parts.get("Signature");
            if (signedHeaders == null || signature == null) {
                return "MissingSignatureField";
            }
            String amzDate = ex.getRequestHeaders().getFirst("x-amz-date");
            if (amzDate == null || !amzDate.matches("\\d{8}T\\d{6}Z")) {
                return "BadAmzDate:" + amzDate;
            }
            if (!amzDate.startsWith(scope[1])) {
                return "ScopeDateMismatch";
            }
            String payloadHash = ex.getRequestHeaders().getFirst("x-amz-content-sha256");
            if (payloadHash == null) {
                return "MissingPayloadHash";
            }
            if (!payloadHash.equals(sha256Hex(body))) {
                return "PayloadHashMismatch";
            }
            List<String> names = Arrays.asList(signedHeaders.split(";"));
            if (!isSorted(signedHeaders)) {
                return "SignedHeadersNotSorted:" + signedHeaders;
            }
            if (!names.contains("host") || !names.contains("x-amz-date")) {
                return "SignedHeadersIncomplete:" + signedHeaders;
            }
            StringBuilder canonicalHeaders = new StringBuilder();
            for (String name : names) {
                List<String> values = ex.getRequestHeaders().get(name);
                if (values == null || values.isEmpty()) {
                    return "SignedHeaderMissing:" + name;
                }
                canonicalHeaders.append(name).append(':')
                        .append(String.join(",", values).trim().replaceAll("\\s+", " "))
                        .append('\n');
            }
            String canonicalUri = ex.getRequestURI().getRawPath();
            if (canonicalUri == null || canonicalUri.isEmpty()) {
                canonicalUri = "/";
            }
            String canonicalRequest = ex.getRequestMethod() + "\n" + canonicalUri + "\n"
                    + canonicalQuery(ex.getRequestURI().getRawQuery(), Set.of()) + "\n"
                    + canonicalHeaders + "\n" + signedHeaders + "\n" + payloadHash;
            String expected = sign(secret, scope[1], scope[2], amzDate, canonicalRequest);
            return expected.equals(signature) ? null : "SignatureMismatch";
        }

        static String presignFailure(String url, String method, String ak, String secret, String region) {
            if (url == null) {
                return "MissingUrl";
            }
            URI uri = URI.create(url);
            Map<String, String> query = queryMap(uri.getRawQuery());
            if (!"AWS4-HMAC-SHA256".equals(query.get("X-Amz-Algorithm"))) {
                return "BadAlgorithm";
            }
            String credential = query.get("X-Amz-Credential");
            if (credential == null) {
                return "MissingCredential";
            }
            String[] scope = credential.split("/");
            if (scope.length != 5 || !scope[0].equals(ak) || !scope[2].equals(region)
                    || !"s3".equals(scope[3])) {
                return "BadCredential:" + credential;
            }
            String amzDate = query.get("X-Amz-Date");
            if (amzDate == null || !amzDate.matches("\\d{8}T\\d{6}Z")) {
                return "BadAmzDate:" + amzDate;
            }
            if (!"host".equals(query.get("X-Amz-SignedHeaders"))) {
                return "BadSignedHeaders:" + query.get("X-Amz-SignedHeaders");
            }
            String signature = query.get("X-Amz-Signature");
            if (signature == null) {
                return "MissingSignature";
            }
            String canonicalUri = uri.getRawPath();
            if (canonicalUri == null || canonicalUri.isEmpty()) {
                canonicalUri = "/";
            }
            String canonicalRequest = method + "\n" + canonicalUri + "\n"
                    + canonicalQuery(uri.getRawQuery(), Set.of("X-Amz-Signature")) + "\n"
                    + "host:" + uri.getRawAuthority() + "\n\n" + "host\nUNSIGNED-PAYLOAD";
            String expected = sign(secret, scope[1], scope[2], amzDate, canonicalRequest);
            return expected.equals(signature) ? null : "SignatureMismatch";
        }

        private static String sign(String secret, String dateStamp, String region,
                                   String amzDate, String canonicalRequest) {
            String stringToSign = "AWS4-HMAC-SHA256\n" + amzDate + "\n"
                    + dateStamp + "/" + region + "/s3/aws4_request\n"
                    + sha256Hex(canonicalRequest.getBytes(StandardCharsets.UTF_8));
            byte[] key = hmac(("AWS4" + secret).getBytes(StandardCharsets.UTF_8), dateStamp);
            key = hmac(key, region);
            key = hmac(key, "s3");
            key = hmac(key, "aws4_request");
            return hex(hmac(key, stringToSign));
        }

        static String signedHeadersOf(String authorization) {
            if (authorization == null) {
                return "";
            }
            String marker = "SignedHeaders=";
            int start = authorization.indexOf(marker);
            if (start < 0) {
                return "";
            }
            start += marker.length();
            int end = authorization.indexOf(',', start);
            return end < 0 ? authorization.substring(start) : authorization.substring(start, end);
        }

        static boolean isSorted(String joined) {
            if (joined.isEmpty()) {
                return true;
            }
            List<String> names = new ArrayList<>(Arrays.asList(joined.split(";")));
            List<String> sorted = new ArrayList<>(names);
            Collections.sort(sorted);
            return sorted.equals(names);
        }

        static Map<String, String> queryMap(String rawQuery) {
            Map<String, String> out = new LinkedHashMap<>();
            if (rawQuery == null || rawQuery.isEmpty()) {
                return out;
            }
            for (String pair : rawQuery.split("&")) {
                if (pair.isEmpty()) {
                    continue;
                }
                int index = pair.indexOf('=');
                if (index < 0) {
                    out.put(pctDecode(pair), null);
                } else {
                    out.put(pctDecode(pair.substring(0, index)), pctDecode(pair.substring(index + 1)));
                }
            }
            return out;
        }

        static String canonicalQuery(String rawQuery, Set<String> exclude) {
            if (rawQuery == null || rawQuery.isEmpty()) {
                return "";
            }
            List<String[]> pairs = new ArrayList<>();
            for (String pair : rawQuery.split("&")) {
                if (pair.isEmpty()) {
                    continue;
                }
                int index = pair.indexOf('=');
                String key = pctDecode(index < 0 ? pair : pair.substring(0, index));
                String value = index < 0 ? null : pctDecode(pair.substring(index + 1));
                if (exclude.contains(key)) {
                    continue;
                }
                pairs.add(new String[]{pctEncode(key), value == null ? null : pctEncode(value)});
            }
            pairs.sort((a, b) -> {
                int compared = a[0].compareTo(b[0]);
                if (compared != 0) {
                    return compared;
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

        static String pctDecode(String value) {
            if (value == null) {
                return null;
            }
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            for (int i = 0; i < value.length(); i++) {
                char c = value.charAt(i);
                if (c == '%' && i + 2 < value.length()) {
                    out.write(Integer.parseInt(value.substring(i + 1, i + 3), 16));
                    i += 2;
                } else {
                    out.write(c);
                }
            }
            return new String(out.toByteArray(), StandardCharsets.UTF_8);
        }

        static String pctEncode(String value) {
            byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
            StringBuilder sb = new StringBuilder(bytes.length * 3);
            for (byte raw : bytes) {
                int c = raw & 0xff;
                if ((c >= 'A' && c <= 'Z') || (c >= 'a' && c <= 'z') || (c >= '0' && c <= '9')
                        || c == '-' || c == '_' || c == '.' || c == '~') {
                    sb.append((char) c);
                } else {
                    sb.append('%').append(Character.toUpperCase(Character.forDigit(c >> 4, 16)))
                            .append(Character.toUpperCase(Character.forDigit(c & 0xf, 16)));
                }
            }
            return sb.toString();
        }

        static String sha256Hex(byte[] data) {
            try {
                return hex(MessageDigest.getInstance("SHA-256").digest(data));
            } catch (Exception e) {
                throw new IllegalStateException(e);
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
                throw new IllegalStateException(e);
            }
        }

        private static String hex(byte[] bytes) {
            StringBuilder sb = new StringBuilder(bytes.length * 2);
            for (byte b : bytes) {
                sb.append(Character.forDigit((b >> 4) & 0xf, 16))
                        .append(Character.forDigit(b & 0xf, 16));
            }
            return sb.toString();
        }

        static String hexOf(byte[] bytes) {
            return hex(bytes);
        }
    }

    // ---------------------------------------------------------------- fixtures

    private static final class Fixtures {
        static final String APP_LOG;
        static final byte[] APP_LOG_BYTES;
        static final String REPORT = "{\"service\":\"rule-engine\",\"ok\":true}\n";
        static final String NOTES_CONTENT = "hello s3\n";
        static final String UNICODE_KEY_CONTENT = "unicode key ok\n";
        static final byte[] PNG = {(byte) 0x89, 'P', 'N', 'G', 0x0d, 0x0a, 0x1a, 0x0a, 1, 2, 3, 4};
        static final byte[] BINARY = {0, 1, 2, 3, (byte) 0xff, (byte) 0xfe, 7, 8};

        static {
            StringBuilder sb = new StringBuilder();
            for (int i = 1; i <= 100; i++) {
                sb.append(String.format(Locale.ROOT, "2026-10-20T08:00:00.000Z INFO line-%03d %s\n",
                        i, "x".repeat(20)));
            }
            APP_LOG = sb.toString();
            APP_LOG_BYTES = APP_LOG.getBytes(StandardCharsets.UTF_8);
        }

        static String md5(byte[] data) {
            try {
                return Ref.hexOf(MessageDigest.getInstance("MD5").digest(data));
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        }

        static String quote(String value) {
            return "\"" + value + "\"";
        }
    }

    private static String xmlEscape(String value) {
        if (value == null) {
            return "";
        }
        return value.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
    }
}
