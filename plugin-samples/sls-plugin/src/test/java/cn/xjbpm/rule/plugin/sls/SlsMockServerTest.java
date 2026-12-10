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
import com.sun.net.httpserver.Headers;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.zip.DeflaterOutputStream;
import java.util.zip.GZIPOutputStream;

/**
 * 本地 SLS mock server 测试。
 * <p>
 * 每个请求都用测试内独立实现的参考签名器重新计算并校验 Authorization，
 * 避免“插件自己签、自己验”的自证循环。
 */
public final class SlsMockServerTest {

    private static int passed;
    private static int failed;
    private static String lastMessage = "";

    public static void main(String[] args) throws Exception {
        Path logDir = Path.of("target", "sls-test-logs").toAbsolutePath();
        Files.createDirectories(logDir);

        MockServer alpha = new MockServer("ak-alpha", "sk-alpha", "alpha");
        MockServer beta = new MockServer("ak-beta", "sk-beta", "beta");
        alpha.start();
        beta.start();
        try {
            QueryTool tool = new QueryTool();
            Map<String, Object> config = new LinkedHashMap<>();
            config.put("instances", List.of(
                    instance("alpha", alpha.url(), "ak-alpha", "sk-alpha"),
                    instance("beta", beta.url(), "ak-beta", "sk-beta"),
                    instance("bad", alpha.url(), "ak-alpha", "wrong-secret")));
            config.put("defaultInstance", "alpha");
            config.put("allowTestEndpoint", true);
            config.put("requestTimeoutSeconds", 5);
            config.put("maxRangeHours", 24);
            config.put("inlineMaxLines", 50);
            config.put("inlineMaxChars", 20000);
            config.put("logStoreDir", logDir.toString());
            tool.configure(config);

            // ------------------------------------------------ 签名与项目列表

            Map<String, Object> projects = call(tool, Map.of("action", "projects"));
            assertEq(2L, projects.get("count"), "projects 数量");
            assertEq(2, projects.get("returned"), "projects 返回数");
            List<?> projectItems = (List<?>) projects.get("projects");
            assertEq("prod-hz", map(projectItems.get(0)).get("projectName"), "projects 第一项");
            Map<String, Object> byKeyword = call(tool, Map.of("action", "projects", "keyword", "dev"));
            assertEq(1, byKeyword.get("returned"), "projects 关键字过滤");
            Request first = alpha.requests.get(0);
            assertEq("GET", first.method, "projects 使用 GET");
            assertEq("/", first.path, "projects 路径为 /");
            assertEq(null, first.contentMd5, "GET 不带 Content-MD5");
            assertTrue(first.authorization.startsWith("LOG ak-alpha:"), "Authorization 前缀");
            assertEq("0.6.0", first.headers.getFirst("x-log-apiversion"), "apiversion 头");
            assertEq("0", first.headers.getFirst("x-log-bodyrawsize"), "GET bodyrawsize=0");
            assertEq(first.headers.getFirst("Date"), first.headers.getFirst("x-log-date"), "x-log-date 头");
            assertEq("hmac-sha1", first.headers.getFirst("x-log-signaturemethod"), "签名方法头");

            // ------------------------------------------------ Logstore 浏览

            Map<String, Object> stores = call(tool, Map.of("action", "logstores", "project", "demo"));
            assertEq(3L, stores.get("total"), "logstores total");
            assertEq(List.of("app-log", "error-log", "nginx-log"), stores.get("logstores"), "logstores 列表");
            Request storesRequest = last(alpha);
            assertEq("offset=0&size=100", storesRequest.query, "logstores 查询串排序");
            assertEq("/logstores", storesRequest.path, "logstores 路径");

            Map<String, Object> filtered = call(tool,
                    Map.of("action", "logstores", "project", "demo", "keyword", "err"));
            assertEq(List.of("error-log"), filtered.get("logstores"), "logstores 关键字过滤");
            assertEq("offset=0&size=500", last(alpha).query, "关键字过滤时扩大 size");

            Map<String, Object> detail = call(tool,
                    Map.of("action", "logstore_detail", "project", "demo", "logstore", "app-log"));
            assertEq(30L, detail.get("ttl"), "logstore ttl");
            assertEq(2L, detail.get("shardCount"), "logstore shardCount");
            assertEq("/logstores/app-log", last(alpha).path, "logstore_detail 路径");

            // ------------------------------------------------ 日志查询：内联 / 翻页 / 落盘

            Map<String, Object> small = call(tool, Map.of(
                    "action", "search", "project", "demo", "logstore", "app-log",
                    "query", "level: ERROR", "limit", 3));
            assertEq(3, small.get("returned"), "search 小结果返回数");
            assertEq(true, small.get("mayHaveMore"), "search 达到 limit 时提示可能还有更多");
            assertTrue(!small.containsKey("matchedCount"), "不输出语义错误的 matchedCount");
            assertTrue(small.containsKey("logs"), "search 小结果内联");
            assertEq(null, small.get("logId"), "search 小结果不落盘");
            Request smallPost = last(alpha);
            assertEq("POST", smallPost.method, "search 使用 POST");
            assertEq("/logstores/app-log/logs", smallPost.path, "search 路径");
            assertTrue(smallPost.contentType.equals("application/json"), "search Content-Type");
            assertTrue(smallPost.contentMd5 != null && smallPost.contentMd5.equals(md5Hex(smallPost.body)),
                    "Content-MD5 为大写十六进制且匹配 body");
            assertTrue(smallPost.authorization.startsWith("LOG ak-alpha:"), "POST Authorization 前缀");
            assertContains(smallPost.bodyText(), "\"line\":3", "search body line");
            assertContains(smallPost.bodyText(), "\"offset\":0", "search body offset");
            assertContains(smallPost.bodyText(), "\"reverse\":true", "search body reverse");
            assertContains(smallPost.bodyText(), "\"powerSql\":false", "search body powerSql");

            Map<String, Object> paged = call(tool, Map.of(
                    "action", "search", "project", "demo", "logstore", "app-log",
                    "query", "level: ERROR", "limit", 200));
            assertEq(150, paged.get("returned"), "search 翻页后返回数");
            assertEq(false, paged.get("mayHaveMore"), "最后一页未满时 mayHaveMore=false");
            List<Request> appPosts = alpha.postsFor("/logstores/app-log/logs");
            Request page1 = appPosts.get(appPosts.size() - 2);
            Request page2 = appPosts.get(appPosts.size() - 1);
            assertContains(page1.bodyText(), "\"offset\":0", "第一页 offset");
            assertContains(page2.bodyText(), "\"offset\":100", "第二页 offset");
            assertContains(page2.bodyText(), "\"line\":100", "第二页 line");
            assertTrue(paged.get("logId") != null, "150 行超过内联阈值落盘");
            assertEq(150, paged.get("totalLines"), "落盘 totalLines");

            Map<String, Object> partial = call(tool, Map.of(
                    "action", "search", "project", "demo", "logstore", "app-log",
                    "query", "level: ERROR", "limit", 120));
            assertEq(120, partial.get("returned"), "limit 120 跨页补足 120 条");
            assertEq(true, partial.get("mayHaveMore"), "limit 120 恰好达上限");
            List<Request> partialPosts = alpha.postsFor("/logstores/app-log/logs");
            assertContains(partialPosts.get(partialPosts.size() - 1).bodyText(), "\"offset\":100", "补页从 offset=100 继续");
            assertContains(partialPosts.get(partialPosts.size() - 1).bodyText(), "\"line\":20", "补页只取剩余 20 条");

            Map<String, Object> big = call(tool, Map.of(
                    "action", "search", "project", "demo", "logstore", "big",
                    "query", "*", "limit", 60));
            String logId = String.valueOf(big.get("logId"));
            assertTrue(logId.matches("[0-9a-f]{32}"), "logId 为 32 位 hex");
            assertEq(60, big.get("totalLines"), "大结果落盘行数");
            assertEq(5, ((List<?>) big.get("preview")).size(), "落盘 preview 5 行");
            assertTrue(big.get("next") != null, "落盘返回 next 提示");

            Map<String, Object> page = call(tool,
                    Map.of("action", "log_page", "logId", logId, "startLine", 55, "lineCount", 10));
            assertEq(6, page.get("returnedLines"), "log_page 剩余行数");
            assertEq(true, page.get("eof"), "log_page eof");
            assertEq(60, page.get("totalLines"), "log_page totalLines");

            Map<String, Object> firstPage = call(tool,
                    Map.of("action", "log_page", "logId", logId, "startLine", 1, "lineCount", 5));
            assertEq(5, firstPage.get("returnedLines"), "log_page 首页行数");
            assertEq(6, firstPage.get("nextStartLine"), "log_page nextStartLine");

            Map<String, Object> found = call(tool,
                    Map.of("action", "log_search", "logId", logId, "keyword", "needle", "contextLines", 1));
            assertTrue(((Number) found.get("totalMatches")).longValue() > 0, "log_search 命中");
            Map<String, Object> firstMatch = map(((List<?>) found.get("matches")).get(0));
            assertEq(2, ((List<?>) firstMatch.get("context")).size(), "log_search 上下文行数");

            Map<String, Object> noMatch = call(tool,
                    Map.of("action", "log_search", "logId", logId, "keyword", "not-there"));
            assertEq(0, noMatch.get("totalMatches"), "log_search 无命中");
            assertTrue(noMatch.get("hint") != null, "log_search 无命中提示");

            expectError("log_page 非法 logId", () -> tool.execute(
                    Map.of("action", "log_page", "logId", "../etc/passwd")), "logId");
            expectError("log_search 缺 keyword", () -> tool.execute(
                    Map.of("action", "log_search", "logId", logId)), "keyword");

            QueryTool brokenConfig = new QueryTool();
            brokenConfig.configure(Map.of("instances", List.of(), "logStoreDir", logDir.toString()));
            Map<String, Object> localPage = call(brokenConfig,
                    Map.of("action", "log_page", "logId", logId, "lineCount", 2));
            assertEq(2, localPage.get("returnedLines"), "配置为空时 log_page 仍可读本地文件");

            // ------------------------------------------------ 直方图

            Map<String, Object> histogram = call(tool, Map.of(
                    "action", "histogram", "project", "demo", "logstore", "app-log",
                    "query", "* | select count(*)", "from", "1h"));
            assertEq(2, histogram.get("bucketCount"), "histogram bucket 数");
            assertEq(true, histogram.get("incomplete"), "histogram incomplete");
            assertTrue(histogram.get("hint") != null, "histogram incomplete 提示");
            Request histogramRequest = last(alpha);
            assertContains(histogramRequest.query, "type=histogram", "histogram type 参数");
            assertContains(histogramRequest.query, "query=%2A%20%7C%20select%20count%28%2A%29",
                    "histogram query RFC3986 编码");
            assertTrue(histogramRequest.query.startsWith("from="), "histogram 参数按 key 排序");
            assertContains(alpha.lastStringToSign, "?from=", "histogram 待签串含 query");
            assertContains(alpha.lastStringToSign, "&query=* | select count(*)",
                    "待签串 query 用解码后的原始值");
            assertTrue(!alpha.lastStringToSign.contains("%2A"), "待签串不含百分号编码");
            assertEq(histogramRequest.headers.getFirst("Date"), histogramRequest.headers.getFirst("x-log-date"),
                    "x-log-date 与 Date 同值");

            // ------------------------------------------------ 保存查询

            Map<String, Object> saved = call(tool,
                    Map.of("action", "saved_searches", "project", "demo"));
            assertEq(2L, saved.get("total"), "saved_searches total");
            List<?> savedItems = (List<?>) saved.get("items");
            assertEq("错误日志", map(savedItems.get(0)).get("name"), "saved_searches 名称");
            assertEq("level: ERROR", map(savedItems.get(0)).get("query"), "saved_searches 语句");

            Map<String, Object> runSaved = call(tool, Map.of(
                    "action", "run_saved_search", "project", "demo", "name", "错误日志", "from", "1h", "limit", 5));
            assertEq("错误日志", runSaved.get("savedSearch"), "run_saved_search 名称");
            assertEq("level: ERROR", runSaved.get("resolvedQuery"), "run_saved_search 解析语句");
            assertEq("app-log", runSaved.get("resolvedLogstore"), "run_saved_search 解析 logstore");
            assertContains(last(alpha).bodyText(), "\"query\":\"level: ERROR\"", "run_saved_search 使用保存语句");
            assertContains(last(alpha).bodyText(), "\"topic\":\"web\"", "run_saved_search 使用保存 topic");

            Map<String, Object> runSavedWithLogstore = call(tool, Map.of(
                    "action", "run_saved_search", "project", "demo", "name", "接口耗时", "logstore", "nginx-log"));
            assertEq("nginx-log", runSavedWithLogstore.get("resolvedLogstore"), "run_saved_search 指定 logstore");

            expectError("保存查询不存在", () -> tool.execute(Map.of(
                    "action", "run_saved_search", "project", "demo", "name", "nope")), "未找到保存查询");
            expectError("保存查询 logstore 不匹配", () -> tool.execute(Map.of(
                    "action", "run_saved_search", "project", "demo", "name", "错误日志", "logstore", "nginx-log")),
                    "未找到保存查询");

            // ------------------------------------------------ 时间参数

            Map<String, Object> absolute = call(tool, Map.of(
                    "action", "search", "project", "demo", "logstore", "app-log",
                    "query", "*", "from", "1760000000", "to", "1760003600", "limit", 1));
            assertEq(1760000000L, absolute.get("from"), "epoch 秒 from");
            assertEq(1760003600L, absolute.get("to"), "epoch 秒 to");
            assertContains(last(alpha).bodyText(), "\"from\":1760000000", "body 使用 epoch 秒");

            long millis = 1760003600000L;
            Map<String, Object> milli = call(tool, Map.of(
                    "action", "search", "project", "demo", "logstore", "app-log",
                    "query", "*", "from", String.valueOf(millis - 3600000L), "to", String.valueOf(millis), "limit", 1));
            assertEq(1760003600L, milli.get("to"), "13 位毫秒自动转换");

            String isoFrom = "2026-10-20T00:00:00Z";
            String isoTo = "2026-10-20T01:00:00Z";
            Map<String, Object> iso = call(tool, Map.of(
                    "action", "search", "project", "demo", "logstore", "app-log",
                    "query", "*", "from", isoFrom, "to", isoTo, "limit", 1));
            assertEq(Instant.parse(isoFrom).getEpochSecond(), iso.get("from"), "ISO-8601 from");
            assertEq(Instant.parse(isoTo).getEpochSecond(), iso.get("to"), "ISO-8601 to");

            Map<String, Object> relative = call(tool, Map.of(
                    "action", "search", "project", "demo", "logstore", "app-log",
                    "query", "*", "from", "15m", "limit", 1));
            long now = Instant.now().getEpochSecond();
            long relativeFrom = (Long) relative.get("from");
            assertTrue(Math.abs(now - 900 - relativeFrom) <= 5, "15m 相对时间");

            // ------------------------------------------------ 错误映射与脱敏

            expectError("400 参数错误脱敏", () -> tool.execute(Map.of(
                    "action", "search", "project", "demo", "logstore", "err", "query", "*", "from", "1h")),
                    "400", "InvalidQueryString", "***", "req-400");
            assertTrue(!lastMessage.contains("sk-alpha"), "错误信息不含 Secret");
            assertTrue(!lastMessage.contains("ak-alpha"), "错误信息不含 AccessKey ID");

            expectError("401 签名错误", () -> tool.execute(Map.of(
                    "action", "projects", "instance", "bad")), "401", "SignatureNotMatch");
            expectError("401 RAM 拒绝", () -> tool.execute(Map.of(
                    "action", "logstore_detail", "project", "demo", "logstore", "ram-denied")),
                    "401", "签名已通过", "缺少 log:GetLogStore", "AliyunLogReadOnlyAccess",
                    "271084751847600466", "req-ram");
            assertTrue(!lastMessage.contains("sk-alpha") && !lastMessage.contains("ak-alpha"),
                    "RAM 拒绝的错误信息不含 AK/SK");
            expectError("403 权限不足", () -> tool.execute(Map.of(
                    "action", "logstores", "project", "demo", "instance", "beta")), "403", "RAM");
            expectError("404 资源不存在", () -> tool.execute(Map.of(
                    "action", "logstore_detail", "project", "demo", "logstore", "missing")),
                    "404", "ProjectNotExist");
            expectError("HTML 错误页", () -> tool.execute(Map.of(
                    "action", "logstore_detail", "project", "demo", "logstore", "html")),
                    "Bad Gateway");
            expectError("lz4 压缩", () -> tool.execute(Map.of(
                    "action", "logstore_detail", "project", "demo", "logstore", "lz4")),
                    "lz4");

            // ------------------------------------------------ 多实例隔离

            Map<String, Object> betaProjects = call(tool, Map.of("action", "projects", "instance", "beta"));
            assertEq("beta-project", map(((List<?>) betaProjects.get("projects")).get(0)).get("projectName"),
                    "beta 项目列表");
            assertTrue(beta.authorizations.stream().allMatch(auth -> auth != null && auth.startsWith("LOG ak-beta:")),
                    "beta 只收到自己的 AccessKey");
            assertTrue(beta.authorizations.stream().noneMatch(auth -> auth != null && auth.contains("ak-alpha")),
                    "beta 从未收到 alpha 的 AccessKey");

            Map<String, Object> betaSearch = call(tool, Map.of(
                    "action", "search", "project", "beta-project", "logstore", "beta-log",
                    "query", "*", "limit", 2, "instance", "beta"));
            assertEq(1, betaSearch.get("returned"), "beta 查询返回");
            assertEq("beta-project", betaSearch.get("project"), "beta 查询 project");

            // ------------------------------------------------ 参数校验：零请求

            int before = alpha.requests.size();
            expectError("project 路径穿越", () -> tool.execute(
                    Map.of("action", "logstores", "project", "../x", "instance", "alpha")), "project");
            expectError("logstore 路径穿越", () -> tool.execute(Map.of(
                    "action", "logstore_detail", "project", "demo", "logstore", "a/b", "instance", "alpha")),
                    "logstore");
            expectError("instance 不存在", () -> tool.execute(
                    Map.of("action", "projects", "instance", "nope")), "未找到实例");
            expectError("from 晚于 to", () -> tool.execute(Map.of(
                    "action", "search", "project", "demo", "logstore", "app-log",
                    "query", "*", "from", "1760003600", "to", "1760000000")), "from 必须早于 to");
            expectError("超出最大跨度", () -> tool.execute(Map.of(
                    "action", "search", "project", "demo", "logstore", "app-log",
                    "query", "*", "from", "48h")), "超过上限");
            expectError("时间格式错误", () -> tool.execute(Map.of(
                    "action", "histogram", "project", "demo", "logstore", "app-log",
                    "query", "*", "from", "yesterday")), "时间格式不正确");
            expectError("query 过长", () -> tool.execute(Map.of(
                    "action", "search", "project", "demo", "logstore", "app-log",
                    "query", "x".repeat(4097))), "4096");
            assertEq(before, alpha.requests.size(), "参数校验失败不发请求");

            // ------------------------------------------------ 配置校验

            QueryTool badEndpoint = new QueryTool();
            badEndpoint.configure(Map.of("allowTestEndpoint", true, "instances", List.of(
                    instance("x", "http://evil.example.com", "ak", "sk"))));
            expectError("测试端点不允许外部域名", () -> badEndpoint.execute(
                    Map.of("action", "projects", "instance", "x")), "测试 endpoint");

            QueryTool pathEndpoint = new QueryTool();
            pathEndpoint.configure(Map.of("instances", List.of(
                    instance("x", "https://cn-hangzhou.log.aliyuncs.com/evil", "ak", "sk"))));
            expectError("endpoint 带路径", () -> pathEndpoint.execute(
                    Map.of("action", "projects", "instance", "x")), "endpoint");

            QueryTool customHost = new QueryTool();
            customHost.configure(Map.of("instances", List.of(
                    instance("x", "logs.example.com", "ak", "sk"))));
            expectError("endpoint 非阿里云域名", () -> customHost.execute(
                    Map.of("action", "projects", "instance", "x")), "aliyuncs.com");

            QueryTool noRows = new QueryTool();
            noRows.configure(Map.of("instances", List.of()));
            expectError("未配置实例", () -> noRows.execute(Map.of("action", "projects")), "未配置");

            QueryTool tooMany = new QueryTool();
            List<Object> rows = new ArrayList<>();
            for (int i = 0; i < 11; i++) {
                rows.add(instance("i" + i, "cn-hangzhou.log.aliyuncs.com", "ak" + i, "sk" + i));
            }
            tooMany.configure(Map.of("instances", rows));
            expectError("实例超过 10 个", () -> tooMany.execute(Map.of("action", "projects")), "最多 10 个");

            QueryTool duplicate = new QueryTool();
            duplicate.configure(Map.of("instances", List.of(
                    instance("dup", "cn-hangzhou.log.aliyuncs.com", "ak1", "sk1"),
                    instance("dup", "cn-shanghai.log.aliyuncs.com", "ak2", "sk2"))));
            expectError("实例名重复", () -> duplicate.execute(Map.of("action", "projects")), "重复");

            QueryTool badDefault = new QueryTool();
            badDefault.configure(Map.of("defaultInstance", "ghost", "instances", List.of(
                    instance("real", "cn-hangzhou.log.aliyuncs.com", "ak", "sk"))));
            expectError("默认实例不存在", () -> badDefault.execute(Map.of("action", "projects")), "默认实例");

            QueryTool missingSecret = new QueryTool();
            Map<String, Object> row = instance("nosk", "cn-hangzhou.log.aliyuncs.com", "ak", "");
            missingSecret.configure(Map.of("instances", List.of(row)));
            expectError("缺少 Secret", () -> missingSecret.execute(
                    Map.of("action", "projects", "instance", "nosk")), "AccessKey Secret");

            expectError("缺少 action", () -> tool.execute(Map.of()), "action");
            expectError("未知 action", () -> tool.execute(Map.of("action", "explode")), "不支持的 action");

            assertEq(before, alpha.requests.size(), "配置错误不发请求");
        } finally {
            alpha.stop();
            beta.stop();
        }

        System.out.println("通过 " + passed + " 项，失败 " + failed + " 项");
        if (failed > 0) {
            System.exit(1);
        }
    }

    // ---------------------------------------------------------------- mock server

    private static final class MockServer {

        private final String akId;
        private final String secret;
        private final String flavor;
        private final List<Request> requests = Collections.synchronizedList(new ArrayList<>());
        private final List<String> authorizations = Collections.synchronizedList(new ArrayList<>());
        private volatile String lastStringToSign;
        private HttpServer server;

        private MockServer(String akId, String secret, String flavor) {
            this.akId = akId;
            this.secret = secret;
            this.flavor = flavor;
        }

        private void start() throws IOException {
            server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.createContext("/", this::handle);
            server.start();
        }

        private String url() {
            return "http://127.0.0.1:" + server.getAddress().getPort();
        }

        private void stop() {
            server.stop(0);
        }

        private void handle(HttpExchange exchange) throws IOException {
            try {
                String method = exchange.getRequestMethod();
                byte[] body = exchange.getRequestBody().readAllBytes();
                Headers headers = exchange.getRequestHeaders();
                String authorization = headers.getFirst("Authorization");
                String path = exchange.getRequestURI().getRawPath();
                String query = exchange.getRequestURI().getRawQuery();
                Request record = new Request(method, path, query, body, headers, authorization);
                requests.add(record);
                authorizations.add(String.valueOf(authorization));

                Signed signed = referenceSignature(method, path, query, body, headers, secret);
                if (authorization == null || !authorization.equals("LOG " + akId + ":" + signed.signature())) {
                    respond(exchange, 401, "application/json",
                            "{\"errorCode\":\"SignatureNotMatch\",\"message\":\"signature mismatch\"}", null);
                    return;
                }
                lastStringToSign = signed.stringToSign();
                if ("POST".equals(method)) {
                    String md5 = headers.getFirst("Content-MD5");
                    if (md5 == null || !md5.equals(md5Hex(body))) {
                        respond(exchange, 401, "application/json",
                                "{\"errorCode\":\"SignatureNotMatch\",\"message\":\"content-md5 mismatch\"}", null);
                        return;
                    }
                } else if (headers.getFirst("Content-MD5") != null) {
                    respond(exchange, 401, "application/json",
                            "{\"errorCode\":\"SignatureNotMatch\",\"message\":\"unexpected content-md5\"}", null);
                    return;
                }

                dispatch(exchange, method, path, query, body);
            } catch (Exception e) {
                respond(exchange, 500, "text/plain", "mock error: " + e.getMessage(), null);
            } finally {
                exchange.close();
            }
        }

        private void dispatch(HttpExchange exchange, String method, String path, String query, byte[] body)
                throws IOException {
            if ("GET".equals(method) && "/".equals(path)) {
                if ("beta".equals(flavor)) {
                    respond(exchange, 200, "application/json",
                            "{\"count\":1,\"total\":1,\"projects\":[{\"projectName\":\"beta-project\",\"region\":\"cn-shanghai\"}]}",
                            null);
                } else {
                    respond(exchange, 200, "application/json",
                            "{\"count\":2,\"total\":2,\"projects\":["
                                    + "{\"projectName\":\"prod-hz\",\"projectId\":\"p1\",\"region\":\"cn-hangzhou\",\"status\":\"Normal\"},"
                                    + "{\"projectName\":\"dev-hz\",\"projectId\":\"p2\",\"region\":\"cn-hangzhou\"}]}",
                            null);
                }
                return;
            }
            if ("GET".equals(method) && "/logstores".equals(path)) {
                if ("beta".equals(flavor)) {
                    respond(exchange, 403, "application/json",
                            "{\"errorCode\":\"Forbidden\",\"message\":\"no logstore read permission\"}", null);
                } else {
                    respond(exchange, 200, "application/json",
                            "{\"count\":3,\"total\":3,\"logstores\":[\"app-log\",\"error-log\",\"nginx-log\"]}", null);
                }
                return;
            }
            // 真实 SLS：签名通过但 RAM 无权限时也是 401，附 accessDeniedDetail
            if ("GET".equals(method) && "/logstores/ram-denied".equals(path)) {
                respond(exchange, 401, "application/json",
                        "{\"errorCode\":\"Unauthorized\",\"errorMessage\":\"denied by sts or ram, "
                                + "action: log:GetLogStore, resource: acs:log:cn-hangzhou:123:project/demo/logstore/ram-denied\","
                                + "\"accessDeniedDetail\":{\"AuthAction\":\"log:GetLogStore\","
                                + "\"AuthPrincipalDisplayName\":\"271084751847600466\","
                                + "\"AuthPrincipalOwnerId\":\"1526565267726025\"}}",
                        Map.of("x-log-requestid", "req-ram"));
                return;
            }
            if ("GET".equals(method) && "/logstores/app-log".equals(path) && query != null
                    && query.contains("type=histogram")) {
                respond(exchange, 200, "application/json",
                        "[{\"from\":1699999200,\"to\":1700002800,\"count\":83,\"progress\":\"Complete\"},"
                                + "{\"from\":1700002800,\"to\":1700006400,\"count\":32,\"progress\":\"Incomplete\"}]",
                        null);
                return;
            }
            if ("GET".equals(method) && "/logstores/app-log".equals(path)) {
                // 代理场景：用标准 Content-Encoding 压缩，验证解压兼容
                String detail = "{\"logstoreName\":\"app-log\",\"ttl\":30,\"shardCount\":2,\"createTime\":1690000000,"
                        + "\"lastModifyTime\":1695000000,\"autoSplit\":true,\"maxSplitShard\":64}";
                respond(exchange, 200, "application/json", gzip(detail.getBytes(StandardCharsets.UTF_8)),
                        Map.of("Content-Encoding", "gzip"));
                return;
            }
            if ("GET".equals(method) && "/logstores/missing".equals(path)) {
                respond(exchange, 404, "application/json",
                        "{\"errorCode\":\"ProjectNotExist\",\"message\":\"Project does not exist.\"}", null);
                return;
            }
            if ("GET".equals(method) && "/logstores/html".equals(path)) {
                respond(exchange, 502, "text/html",
                        "<html><head><title>Bad Gateway</title></head><body>proxy error</body></html>", null);
                return;
            }
            if ("GET".equals(method) && "/logstores/lz4".equals(path)) {
                respond(exchange, 200, "application/json", "lz4-binary", Map.of("Content-Encoding", "lz4"));
                return;
            }
            if ("GET".equals(method) && "/savedsearches".equals(path)) {
                respond(exchange, 200, "application/json",
                        "{\"total\":2,\"count\":2,\"savedsearchItems\":["
                                + "{\"savedsearchName\":\"错误日志\",\"searchQuery\":\"level: ERROR\",\"logstore\":\"app-log\","
                                + "\"topic\":\"web\",\"displayName\":\"错误日志\"},"
                                + "{\"savedsearchName\":\"接口耗时\",\"searchQuery\":\"* | select avg(latency)\","
                                + "\"logstore\":\"nginx-log\",\"topic\":\"access\"}]}",
                        null);
                return;
            }
            if ("POST".equals(method) && path.endsWith("/logs")) {
                search(exchange, path, body);
                return;
            }
            respond(exchange, 404, "application/json",
                    "{\"errorCode\":\"NotFound\",\"message\":\"mock route not found: " + path + "\"}", null);
        }

        private void search(HttpExchange exchange, String path, byte[] body) throws IOException {
            String logstore = path.substring("/logstores/".length(), path.length() - "/logs".length());
            String bodyText = new String(body, StandardCharsets.UTF_8);
            if ("err".equals(logstore)) {
                respond(exchange, 400, "application/json",
                        "{\"errorCode\":\"InvalidQueryString\",\"message\":\"bad query for ak-alpha / sk-alpha\"}",
                        Map.of("x-log-requestid", "req-400"));
                return;
            }
            if ("unauthorized".equals(logstore)) {
                respond(exchange, 401, "application/json",
                        "{\"errorCode\":\"Unauthorized\",\"message\":\"invalid access key\"}", null);
                return;
            }
            if ("lz4".equals(logstore)) {
                respond(exchange, 200, "application/json", "lz4-binary", Map.of("Content-Encoding", "lz4"));
                return;
            }
            int offset = intField(bodyText, "offset", 0);
            int line = intField(bodyText, "line", 100);
            int total = "big".equals(logstore) ? 60 : "beta-log".equals(logstore) ? 1 : 150;
            boolean sql = bodyText.contains("|");
            StringBuilder rows = new StringBuilder();
            for (int i = offset; i < Math.min(offset + line, total); i++) {
                if (rows.length() > 0) {
                    rows.append(',');
                }
                String message = "big".equals(logstore)
                        ? (i % 10 == 0 ? "needle row " + i + " " : "row " + i + " ") + "x".repeat(700)
                        : "row " + i + " error detail";
                rows.append("{\"__time__\":").append(1700000000 + i)
                        .append(",\"level\":\"ERROR\",\"message\":\"").append(message).append("\"}");
            }
            String json = "{\"data\":[" + rows + "],\"meta\":{\"count\":" + (total - offset > 0 ? Math.min(line, total - offset) : 0)
                    + ",\"progress\":\"Complete\",\"hasSQL\":" + sql
                    + ",\"processedRows\":" + total + ",\"elapsedMillisecond\":12}}";
            byte[] raw = json.getBytes(StandardCharsets.UTF_8);
            // 真实 SLS：响应体是 zlib，压缩标志在 x-log-compresstype
            respond(exchange, 200, "application/json", deflate(raw), Map.of(
                    "x-log-compresstype", "gzip",
                    "x-log-requestid", "req-search"));
        }

        private Request last() {
            return requests.get(requests.size() - 1);
        }

        private List<Request> postsFor(String path) {
            List<Request> result = new ArrayList<>();
            synchronized (requests) {
                for (Request request : requests) {
                    if ("POST".equals(request.method) && request.path.equals(path)) {
                        result.add(request);
                    }
                }
            }
            return result;
        }
    }

    private static final class Request {
        final String method;
        final String path;
        final String query;
        final byte[] body;
        final Headers headers;
        final String authorization;
        final String contentType;
        final String contentMd5;

        private Request(String method, String path, String query, byte[] body, Headers headers,
                        String authorization) {
            this.method = method;
            this.path = path;
            this.query = query;
            this.body = body;
            this.headers = headers;
            this.authorization = authorization;
            this.contentType = headers.getFirst("Content-Type");
            this.contentMd5 = headers.getFirst("Content-MD5");
        }

        private String bodyText() {
            return new String(body, StandardCharsets.UTF_8);
        }
    }

    // ---------------------------------------------------------------- reference signer

    private static final record Signed(String signature, String stringToSign) {
    }

    /**
     * 独立实现 SLS Signature V1（参考 aliyun-log-python-sdk）。
     * 关键点：待签串里的 query 用解码后的原始值，x-log-date 不参与签名。
     */
    private static Signed referenceSignature(String verb, String path, String query, byte[] body,
                                             Headers headers, String secret) throws Exception {
        String date = headers.getFirst("Date");
        String contentType = headers.getFirst("Content-Type");
        String contentMd5 = body.length == 0 ? "" : md5Hex(body);
        TreeMap<String, String> logHeaders = new TreeMap<>();
        for (Map.Entry<String, List<String>> entry : headers.entrySet()) {
            String name = entry.getKey().toLowerCase(Locale.ROOT);
            if (name.equals("x-log-date")) {
                continue;
            }
            if ((name.startsWith("x-log-") || name.startsWith("x-acs-")) && !entry.getValue().isEmpty()) {
                logHeaders.put(name, entry.getValue().get(0).trim());
            }
        }
        StringBuilder canonicalHeaders = new StringBuilder();
        for (Map.Entry<String, String> entry : logHeaders.entrySet()) {
            if (canonicalHeaders.length() > 0) {
                canonicalHeaders.append('\n');
            }
            canonicalHeaders.append(entry.getKey()).append(':').append(entry.getValue());
        }
        String canonicalQuery = canonicalQuery(query);
        String resource = path + (canonicalQuery.isEmpty() ? "" : "?" + canonicalQuery);
        String stringToSign = verb + "\n"
                + contentMd5 + "\n"
                + (contentType == null ? "" : contentType) + "\n"
                + (date == null ? "" : date) + "\n"
                + canonicalHeaders + "\n"
                + resource;
        Mac mac = Mac.getInstance("HmacSHA1");
        mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA1"));
        String signature = java.util.Base64.getEncoder()
                .encodeToString(mac.doFinal(stringToSign.getBytes(StandardCharsets.UTF_8)));
        return new Signed(signature, stringToSign);
    }

    private static String canonicalQuery(String rawQuery) {
        if (rawQuery == null || rawQuery.isEmpty()) {
            return "";
        }
        TreeMap<String, String> params = new TreeMap<>();
        for (String pair : rawQuery.split("&")) {
            if (pair.isEmpty()) {
                continue;
            }
            int eq = pair.indexOf('=');
            String key = eq < 0 ? pair : pair.substring(0, eq);
            String value = eq < 0 ? "" : pair.substring(eq + 1);
            params.put(java.net.URLDecoder.decode(key, StandardCharsets.UTF_8),
                    java.net.URLDecoder.decode(value, StandardCharsets.UTF_8));
        }
        StringBuilder builder = new StringBuilder();
        for (Map.Entry<String, String> entry : params.entrySet()) {
            if (builder.length() > 0) {
                builder.append('&');
            }
            builder.append(entry.getKey()).append('=').append(entry.getValue());
        }
        return builder.toString();
    }

    // ---------------------------------------------------------------- helpers

    private static Map<String, Object> instance(String name, String url, String akId, String akSecret) {
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("_id", "id-" + name);
        row.put("name", name);
        row.put("endpoint", url);
        row.put("accessKeyId", akId);
        row.put("accessKeySecret", akSecret);
        return row;
    }

    private static void respond(HttpExchange exchange, int status, String contentType, String body,
                                Map<String, String> headers) throws IOException {
        respond(exchange, status, contentType, body.getBytes(StandardCharsets.UTF_8), headers);
    }

    private static void respond(HttpExchange exchange, int status, String contentType, byte[] body,
                                Map<String, String> headers) throws IOException {
        if (headers != null) {
            for (Map.Entry<String, String> header : headers.entrySet()) {
                exchange.getResponseHeaders().add(header.getKey(), header.getValue());
            }
        }
        exchange.getResponseHeaders().add("Content-Type", contentType);
        exchange.sendResponseHeaders(status, body.length);
        try (OutputStream output = exchange.getResponseBody()) {
            output.write(body);
        }
    }

    private static int intField(String json, String name, int fallback) {
        String needle = "\"" + name + "\":";
        int index = json.indexOf(needle);
        if (index < 0) {
            return fallback;
        }
        int start = index + needle.length();
        int end = start;
        while (end < json.length() && Character.isDigit(json.charAt(end))) {
            end++;
        }
        return end == start ? fallback : Integer.parseInt(json.substring(start, end));
    }

    private static byte[] deflate(byte[] raw) throws IOException {
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        try (DeflaterOutputStream deflater = new DeflaterOutputStream(output)) {
            deflater.write(raw);
        }
        return output.toByteArray();
    }

    private static byte[] gzip(byte[] raw) throws IOException {
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        try (GZIPOutputStream gzip = new GZIPOutputStream(output)) {
            gzip.write(raw);
        }
        return output.toByteArray();
    }

    private static String md5Hex(byte[] body) throws Exception {
        byte[] digest = MessageDigest.getInstance("MD5").digest(body);
        StringBuilder builder = new StringBuilder(32);
        char[] upper = "0123456789ABCDEF".toCharArray();
        for (byte value : digest) {
            int unsigned = value & 0xff;
            builder.append(upper[unsigned >> 4]).append(upper[unsigned & 0x0f]);
        }
        return builder.toString();
    }

    private static Request last(MockServer server) {
        return server.last();
    }

    private static Map<String, Object> map(Object value) {
        if (value instanceof Map<?, ?> source) {
            Map<String, Object> result = new LinkedHashMap<>();
            for (Map.Entry<?, ?> entry : source.entrySet()) {
                result.put(String.valueOf(entry.getKey()), entry.getValue());
            }
            return result;
        }
        return new LinkedHashMap<>();
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> call(PluginTool tool, Map<String, Object> args) throws Exception {
        return (Map<String, Object>) tool.execute(args);
    }

    private interface CheckedAction {
        Object run() throws Exception;
    }

    private static void expectError(String name, CheckedAction action, String... fragments) {
        try {
            action.run();
            fail(name + "：预期失败但成功");
        } catch (Exception e) {
            String message = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
            lastMessage = message;
            for (String fragment : fragments) {
                if (!message.contains(fragment)) {
                    fail(name + "：错误信息缺少「" + fragment + "」-> " + message);
                    return;
                }
            }
            ok(name);
        }
    }

    private static void assertEq(Object expected, Object actual, String name) {
        if (expected == null ? actual == null : expected.equals(actual)) {
            ok(name);
        } else {
            fail(name + "：期望 [" + expected + "]，实际 [" + actual + "]");
        }
    }

    private static void assertTrue(boolean condition, String name) {
        if (condition) {
            ok(name);
        } else {
            fail(name + "：条件不成立");
        }
    }

    private static void assertContains(String haystack, String needle, String name) {
        if (haystack != null && haystack.contains(needle)) {
            ok(name);
        } else {
            fail(name + "：[" + haystack + "] 不包含 [" + needle + "]");
        }
    }

    private static void ok(String name) {
        passed++;
        System.out.println("[PASS] " + name);
    }

    private static void fail(String message) {
        failed++;
        System.out.println("[FAIL] " + message);
    }
}
