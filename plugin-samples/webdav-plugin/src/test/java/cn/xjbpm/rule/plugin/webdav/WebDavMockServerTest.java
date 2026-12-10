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

import com.sun.net.httpserver.Headers;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.URISyntaxException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Collectors;

/**
 * webdav-plugin 的本地 mock 测试。
 * <p>
 * 用 JDK 自带 HttpServer 模拟标准 WebDAV 端点（PROPFIND/GET Range/PUT/MKCOL/MOVE/COPY/DELETE），
 * 服务端逐请求校验 Basic 认证、Destination 头与 Overwrite 语义，工具侧行为不符合协议时会直接失败。
 * 运行方式：
 *
 * <pre>
 * javac -encoding UTF-8 --release 21 -cp src/main/java -d target/test-classes \
 *   src/main/java/cn/xjbpm/rule/plugin/api/PluginTool.java \
 *   src/main/java/cn/xjbpm/rule/plugin/webdav/ResourceTool.java \
 *   src/test/java/cn/xjbpm/rule/plugin/webdav/WebDavMockServerTest.java
 * java -Dstdout.encoding=UTF-8 -cp target/test-classes cn.xjbpm.rule.plugin.webdav.WebDavMockServerTest
 * </pre>
 */
public class WebDavMockServerTest {

    private static final String USER = "alice";
    private static final String PASS = "secret-pass-123";
    private static final String BASE = "/dav/files/alice";
    private static final String EXPECTED_AUTH = "Basic " + Base64.getEncoder()
            .encodeToString((USER + ":" + PASS).getBytes(StandardCharsets.UTF_8));

    private static int checks;
    private static final List<String> failures = new ArrayList<>();

    public static void main(String[] args) throws Exception {
        Srv srv = new Srv();
        srv.start();
        Path artifacts = Files.createTempDirectory("webdav-artifacts-");
        try {
            run(srv, artifacts);
        } finally {
            srv.stop();
            deleteTree(artifacts);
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

    private static void run(Srv srv, Path artifacts) throws Exception {
        ResourceTool rw = tool(config(srv, true, null, artifacts));
        ResourceTool ro = tool(config(srv, false, null, artifacts));
        ResourceTool docs = tool(config(srv, true, "docs", artifacts));

        configValidation(srv);
        listAndStat(srv, rw, docs);
        getText(srv, rw);
        getBinaryArtifact(srv, rw, artifacts);
        writeGating(srv, rw, ro);
        writes(srv, rw);
        errorMappingAndRedaction(srv);
        multiInstance(srv, artifacts);
        pathSafety(srv, rw);
    }

    private static void configValidation(Srv srv) throws Exception {
        section("配置校验");
        int before = srv.count();

        expectConfigError("url 带查询参数", "查询参数", cfgWithUrl(srv, "https://dav.example.com/a?x=1"));
        expectConfigError("url 带用户名密码", "不能包含用户名密码",
                cfgWithUrl(srv, "https://bob:pw@dav.example.com/a"));
        expectConfigError("url 非 http(s)", "必须以 https:// 或 http:// 开头",
                cfgWithUrl(srv, "ftp://dav.example.com/a"));
        expectConfigError("url 缺主机", "缺少主机名", cfgWithUrl(srv, "https:///a"));
        expectConfigError("实例名非法", "实例名称",
                cfgRows(srv, row("bad.name", "https://dav.example.com/a", null, null)));
        expectConfigError("实例重复", "实例名称重复",
                cfgRows(srv,
                        row("same", "https://dav.example.com/a", null, null),
                        row("same", "https://dav.example.com/b", null, null)));
        expectConfigError("实例为空", "至少配置一行", cfgRows(srv));

        Map<String, Object> badDefault = config(srv, false, null, null);
        badDefault.put("defaultInstance", "nope");
        expectConfigError("defaultInstance 不存在", "不在 instances 中", badDefault);

        Map<String, Object> badTimeout = config(srv, false, null, null);
        badTimeout.put("requestTimeoutSeconds", 1);
        expectConfigError("超时越界", "requestTimeoutSeconds 必须在", badTimeout);

        Map<String, Object> httpDisabled = new LinkedHashMap<>();
        httpDisabled.put("instances", List.of(row("alpha",
                "http://127.0.0.1:" + srv.port() + BASE, null, null)));
        expectConfigError("http 未放行", "allowHttpEndpoint", httpDisabled);

        Map<String, Object> badBasePath = config(srv, false, "../etc", null);
        expectConfigError("basePath 含 ..", "不能包含 ..", badBasePath);

        check("配置错误不发出请求", before == srv.count());
    }

    private static void listAndStat(Srv srv, ResourceTool rw, ResourceTool docs) throws Exception {
        section("list / stat");

        Map<String, Object> root = call(rw, args("action", "list"));
        eq("根目录 path 为空", "", root.get("path"));
        eq("根目录总数", 7, root.get("total"));
        eq("默认返回全部", 7, root.get("count"));
        eq("默认无更多", false, root.get("hasMore"));
        check("无更多时不带 nextOffset", !root.containsKey("nextOffset"));
        List<Map<String, Object>> entries = list(root.get("entries"));
        Set<String> names = entries.stream().map(e -> String.valueOf(e.get("name")))
                .collect(Collectors.toCollection(LinkedHashSet::new));
        check("列出子目录 docs", names.contains("docs"));
        check("列出文本文件", names.contains("readme.txt"));
        check("列出带空格的文件", names.contains("report 2026.pdf"));
        check("列出中文文件", names.contains("报表.txt"));
        check("不包含自身", !names.contains(""));
        check("条目已排序", isSorted(entries.stream().map(e -> String.valueOf(e.get("name")))
                .collect(Collectors.toCollection(LinkedHashSet::new))));
        check("默认条目不含 path", entries.stream().noneMatch(e -> e.containsKey("path")));
        check("默认条目不含 etag", entries.stream().noneMatch(e -> e.containsKey("etag")));

        Map<String, Object> docsEntry = entries.stream()
                .filter(e -> "docs".equals(e.get("name"))).findFirst().orElseThrow();
        eq("docs 是目录", true, docsEntry.get("isDirectory"));
        check("目录条目无 size", !docsEntry.containsKey("size"));

        Map<String, Object> fileEntry = entries.stream()
                .filter(e -> "readme.txt".equals(e.get("name"))).findFirst().orElseThrow();
        eq("readme.txt 大小", 13L, fileEntry.get("size"));
        eq("readme.txt 目录标记", false, fileEntry.get("isDirectory"));
        check("默认条目不返回 contentType", !fileEntry.containsKey("contentType"));

        Map<String, Object> full = call(rw, args("action", "list", "detail", true));
        Map<String, Object> fullFile = list(full.get("entries")).stream()
                .filter(e -> "readme.txt".equals(e.get("name"))).findFirst().orElseThrow();
        eq("detail 返回 path", "readme.txt", fullFile.get("path"));
        eq("detail 返回 contentType", "text/plain; charset=utf-8", fullFile.get("contentType"));
        check("detail 返回 etag", fullFile.get("etag") != null);

        Map<String, Object> limited = call(rw, args("action", "list", "maxEntries", 2));
        eq("maxEntries 生效", 2, ((List<?>) limited.get("entries")).size());
        eq("分页标记", true, limited.get("hasMore"));
        eq("nextOffset", 2, limited.get("nextOffset"));
        eq("总数不随分页变化", 7, limited.get("total"));

        int offset = 0;
        int pages = 0;
        Set<String> paged = new LinkedHashSet<>();
        while (true) {
            Map<String, Object> page = call(rw, args("action", "list", "path", "bulk",
                    "offset", offset, "maxEntries", 3));
            eq("bulk 总数", 7, page.get("total"));
            eq("bulk 回显 offset", offset, page.get("offset"));
            list(page.get("entries")).forEach(e -> paged.add(String.valueOf(e.get("name"))));
            pages++;
            if (!Boolean.TRUE.equals(page.get("hasMore"))) {
                check("末页不带 nextOffset", !page.containsKey("nextOffset"));
                break;
            }
            eq("nextOffset 连续", offset + 3, page.get("nextOffset"));
            offset = (int) page.get("nextOffset");
        }
        eq("分页覆盖全部条目", 7, paged.size());
        eq("共 3 页", 3, pages);

        Map<String, Object> beyond = call(rw, args("action", "list", "path", "bulk", "offset", 99));
        eq("offset 越界返回空页", 0, ((List<?>) beyond.get("entries")).size());
        eq("offset 越界无更多", false, beyond.get("hasMore"));
        eq("offset 越界回显实际 offset", 7, beyond.get("offset"));

        Map<String, Object> sub = call(rw, args("action", "list", "path", "docs", "detail", true));
        List<Map<String, Object>> subEntries = list(sub.get("entries"));
        eq("子目录返回 1 条", 1, subEntries.size());
        eq("子目录条目可直接作为 path", "docs/a.md", subEntries.get(0).get("path"));

        Map<String, Object> docsRoot = call(docs, args("action", "list", "detail", true));
        List<Map<String, Object>> docsEntries = list(docsRoot.get("entries"));
        check("basePath 默认目录生效", docsEntries.stream()
                .anyMatch(e -> "a.md".equals(e.get("path"))));

        Map<String, Object> stat = call(rw, args("action", "stat", "path", "readme.txt"));
        eq("stat 大小", 13L, stat.get("size"));
        eq("stat 路径", "readme.txt", stat.get("path"));

        Map<String, Object> rootStat = call(rw, args("action", "stat"));
        eq("stat 根目录是目录", true, rootStat.get("isDirectory"));

        expectError("stat 不存在", "资源不存在",
                () -> rw.execute(args("action", "stat", "path", "nope.txt")));

        String auth = srv.lastAuthorization();
        eq("使用 Basic 认证", EXPECTED_AUTH, auth);
        eq("未泄漏其它实例凭据", 1, srv.distinctAuthorizations());

        check("list 使用 PROPFIND", srv.seen("PROPFIND " + BASE + "/"));
        check("stat 使用 PROPFIND", srv.seen("PROPFIND " + BASE + "/readme.txt"));
    }

    private static void getText(Srv srv, ResourceTool rw) throws Exception {
        section("get 文本读取");

        Map<String, Object> text = call(rw, args("action", "get", "path", "readme.txt"));
        eq("文本内容", "hello webdav\n", text.get("text"));
        eq("文本字节数", 13, text.get("bytes"));
        eq("文本未截断", false, text.get("truncated"));
        eq("文本编码", "utf-8", text.get("encoding"));

        Map<String, Object> page1 = call(rw, args("action", "get", "path", "app.log"));
        eq("单次读取上限", 1024, page1.get("bytes"));
        eq("大文件截断", true, page1.get("truncated"));
        eq("nextOffset", 1024, page1.get("nextOffset"));
        eq("大文件总大小", 5000L, page1.get("totalSize"));

        Map<String, Object> page2 = call(rw, args("action", "get", "path", "app.log", "offset", 1024));
        eq("第二段从 1024 开始", 1024, page2.get("offset"));
        String expected = fixtureLog().substring(1024, 2048);
        eq("第二段内容", expected, page2.get("text"));

        Map<String, Object> chinese = call(rw, args("action", "get", "path", "报表.txt"));
        eq("中文文件内容", "中文内容", chinese.get("text"));

        Map<String, Object> end = call(rw, args("action", "get", "path", "readme.txt", "offset", 13));
        eq("offset 等于大小返回空文本", "", end.get("text"));
        eq("未截断", false, end.get("truncated"));

        expectError("offset 越界", "超出文件大小",
                () -> rw.execute(args("action", "get", "path", "readme.txt", "offset", 99)));
        expectError("offset 为负", "offset 必须在",
                () -> rw.execute(args("action", "get", "path", "readme.txt", "offset", -1)));

        check("Range 请求已发出", srv.seenRange());
    }

    private static void getBinaryArtifact(Srv srv, ResourceTool rw, Path artifacts) throws Exception {
        section("get 二进制落盘为插件产出文件");

        Map<String, Object> bin = call(rw, args("action", "get", "path", "report 2026.pdf"));
        eq("下载标记", true, bin.get("downloaded"));
        eq("文件名含空格", "report 2026.pdf", bin.get("fileName"));
        eq("MIME", "application/pdf", bin.get("mimeType"));
        eq("大小", 300L, bin.get("size"));
        Path saved = artifacts.resolve("report 2026.pdf");
        check("二进制已写入产出目录", Files.isRegularFile(saved));
        check("二进制内容一致", Files.isRegularFile(saved)
                && Arrays.equals(Files.readAllBytes(saved), pdfBytes()));

        Map<String, Object> attachedText = call(rw, args("action", "get", "path", "readme.txt", "attach", true));
        eq("attach=true 也下载", true, attachedText.get("downloaded"));
        check("文本附件已写入", Files.isRegularFile(artifacts.resolve("readme.txt")));

        Map<String, Object> unknown = call(rw, args("action", "get", "path", "readme.txt", "asText", true));
        check("asText 强制文本", unknown.get("text") instanceof String);

        expectError("目录不能当文件读", "目标是目录",
                () -> rw.execute(args("action", "get", "path", "docs")));

        check("GET 已发出", srv.seenGet(BASE + "/report 2026.pdf"));
    }

    private static void writeGating(Srv srv, ResourceTool rw, ResourceTool ro) throws Exception {
        section("写入门禁");

        int before = srv.count();
        expectError("只读实例 put 拒绝", "未开启写入",
                () -> call(ro, args("action", "put", "path", "x.txt", "content", "a", "confirm", true)));
        expectError("只读实例 mkdir 拒绝", "未开启写入",
                () -> call(ro, args("action", "mkdir", "path", "x", "confirm", true)));
        expectError("只读实例 move 拒绝", "未开启写入",
                () -> call(ro, args("action", "move", "path", "a.txt", "destPath", "b.txt", "confirm", true)));
        expectError("只读实例 delete 拒绝", "未开启写入",
                () -> call(ro, args("action", "delete", "path", "a.txt", "confirm", true)));
        eq("只读实例零请求", before, srv.count());

        before = srv.count();
        expectError("缺少 confirm", "confirm=true",
                () -> call(rw, args("action", "put", "path", "x.txt", "content", "a")));
        expectError("缺少 confirm 2", "confirm=true",
                () -> call(rw, args("action", "mkdir", "path", "x")));
        eq("未确认零请求", before, srv.count());

        before = srv.count();
        Map<String, Object> dry = call(rw, args("action", "delete", "paths", List.of("readme.txt", "nope.txt"),
                "dryRun", true));
        eq("dryRun 列出目标", true, dry.get("dryRun"));
        eq("dryRun 计划条数", 2, ((List<?>) dry.get("planned")).size());
        check("dryRun 附带提示", dry.get("note") != null);
        eq("dryRun 零请求", before, srv.count());

        before = srv.count();
        Map<String, Object> dryMove = call(rw, args("action", "move",
                "items", List.of(Map.of("path", "app.log", "destPath", "app-renamed.log")),
                "dryRun", true));
        eq("move dryRun 不需要 confirm 与 allowWrite", 1, dryMove.get("total"));
        eq("move dryRun 未执行", 0, dryMove.get("succeeded"));
        eq("move dryRun 零请求", before, srv.count());

        before = srv.count();
        Map<String, Object> dryReadOnly = call(ro, args("action", "move",
                "items", List.of(Map.of("path", "app.log", "destPath", "app-renamed.log")),
                "dryRun", true));
        eq("只读实例也可预览", 1, dryReadOnly.get("total"));
        eq("只读实例预览零请求", before, srv.count());
    }

    private static void writes(Srv srv, ResourceTool rw) throws Exception {
        section("写操作");

        Map<String, Object> created = call(rw, args("action", "mkdir", "path", "upload", "confirm", true));
        eq("mkdir 成功", true, created.get("created"));
        check("服务端已建目录", srv.isDir(BASE + "/upload"));

        Map<String, Object> putOut = call(rw, args("action", "put", "path", "upload/note.txt",
                "content", "hello 世界", "confirm", true));
        eq("put 返回字节数", 12, putOut.get("bytes"));
        eq("put 状态", 201, putOut.get("status"));
        eq("服务端内容", "hello 世界",
                new String(srv.content(BASE + "/upload/note.txt"), StandardCharsets.UTF_8));

        Map<String, Object> putAgain = call(rw, args("action", "put", "path", "upload/note.txt",
                "content", "v2", "confirm", true));
        eq("覆盖写入状态", 204, putAgain.get("status"));
        eq("覆盖后内容", "v2", new String(srv.content(BASE + "/upload/note.txt"), StandardCharsets.UTF_8));

        expectError("put 超过上限", "超过上限",
                () -> call(rw, args("action", "put", "path", "upload/big.txt",
                        "content", "x".repeat(2048), "confirm", true)));
        expectError("put 缺 content", "需要 content",
                () -> call(rw, args("action", "put", "path", "upload/empty.txt", "confirm", true)));

        Map<String, Object> moved = call(rw, args("action", "move", "path", "readme.txt",
                "destPath", "docs/moved.txt", "confirm", true));
        eq("move 成功条数", 1, moved.get("succeeded"));
        eq("move 失败条数", 0, moved.get("failed"));
        eq("move 总条数", 1, moved.get("total"));
        eq("move action", "move", moved.get("action"));
        Map<String, Object> movedItem = list(moved.get("items")).get(0);
        eq("move 源", "readme.txt", movedItem.get("path"));
        eq("move 目标", "docs/moved.txt", movedItem.get("destPath"));
        eq("move 状态码", 201, movedItem.get("status"));
        check("服务端已移动", srv.content(BASE + "/docs/moved.txt") != null
                && srv.content(BASE + "/readme.txt") == null);
        eq("Destination 使用绝对地址",
                "http://127.0.0.1:" + srv.port() + BASE + "/docs/moved.txt", srv.lastDestination());

        Map<String, Object> copied = call(rw, args("action", "copy", "path", "app.log",
                "destPath", "docs/copied.log", "overwrite", false, "confirm", true));
        eq("copy 成功条数", 1, copied.get("succeeded"));
        eq("copy action", "copy", copied.get("action"));
        eq("复制的文件大小", 5000L, (long) srv.content(BASE + "/docs/copied.log").length);

        expectError("copy 到自身", "源路径与目标路径相同",
                () -> call(rw, args("action", "copy", "path", "app.log", "destPath", "app.log", "confirm", true)));
        Map<String, Object> conflict = call(rw, args("action", "copy", "path", "app.log", "destPath", "docs/a.md",
                "overwrite", false, "confirm", true));
        eq("412 计入失败", 1, conflict.get("failed"));
        eq("412 成功条数", 0, conflict.get("succeeded"));
        Map<String, Object> conflictItem = list(conflict.get("items")).get(0);
        eq("412 状态码", 412, conflictItem.get("status"));
        contains("412 提示不覆盖", String.valueOf(conflictItem.get("error")), "overwrite=false");

        List<Map<String, Object>> renames = new ArrayList<>();
        for (int i = 1; i <= 7; i++) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("path", "bulk/[P" + i + "].txt");
            item.put("destPath", "bulk/" + String.format("%02d", i) + "-课.txt");
            renames.add(item);
        }

        int beforeBatch = srv.count();
        Map<String, Object> preview = call(rw, args("action", "move", "items", renames, "dryRun", true));
        eq("批量预览条数", 7, preview.get("total"));
        eq("批量预览成功数", 0, preview.get("succeeded"));
        check("批量预览状态均为 planned", list(preview.get("items")).stream()
                .allMatch(row -> "planned".equals(row.get("status"))));
        eq("批量预览零请求", beforeBatch, srv.count());

        expectError("批内目标重复", "批内目标路径重复", () -> call(rw, args("action", "move",
                "items", List.of(
                        Map.of("path", "bulk/[P1].txt", "destPath", "bulk/x.txt"),
                        Map.of("path", "bulk/[P2].txt", "destPath", "bulk/x.txt")),
                "dryRun", true)));
        expectError("批内源重复", "批内源路径重复", () -> call(rw, args("action", "move",
                "items", List.of(
                        Map.of("path", "bulk/[P1].txt", "destPath", "bulk/x.txt"),
                        Map.of("path", "bulk/[P1].txt", "destPath", "bulk/y.txt")),
                "dryRun", true)));
        expectError("批量超过 50 条", "单次最多 50 条", () -> {
            List<Map<String, Object>> tooMany = new ArrayList<>();
            for (int i = 0; i < 51; i++) {
                tooMany.add(Map.of("path", "bulk/a" + i + ".txt", "destPath", "bulk/b" + i + ".txt"));
            }
            return call(rw, args("action", "move", "items", tooMany, "dryRun", true));
        });
        expectError("批量缺 destPath", "缺少 destPath", () -> call(rw, args("action", "move",
                "items", List.of(Map.of("path", "bulk/[P1].txt")), "dryRun", true)));
        eq("非法批量零请求", beforeBatch, srv.count());

        beforeBatch = srv.count();
        Map<String, Object> batch = call(rw, args("action", "move", "items", renames, "confirm", true));
        eq("批量改名成功数", 7, batch.get("succeeded"));
        eq("批量改名失败数", 0, batch.get("failed"));
        eq("批量改名请求数", 7, srv.count() - beforeBatch);
        check("批量改名已落盘", srv.content(BASE + "/bulk/01-课.txt") != null
                && srv.content(BASE + "/bulk/[P1].txt") == null
                && srv.content(BASE + "/bulk/07-课.txt") != null);

        Map<String, Object> mixed = call(rw, args("action", "move", "items", List.of(
                Map.of("path", "bulk/03-课.txt", "destPath", "bulk/03-renamed.txt"),
                Map.of("path", "bulk/nope.txt", "destPath", "bulk/99-x.txt"),
                Map.of("path", "bulk/04-课.txt", "destPath", "bulk/04-renamed.txt")), "confirm", true));
        eq("单条失败不中断", 2, mixed.get("succeeded"));
        eq("单条失败计数", 1, mixed.get("failed"));
        List<Map<String, Object>> mixedItems = list(mixed.get("items"));
        eq("结果顺序与输入一致", "bulk/nope.txt", mixedItems.get(1).get("path"));
        eq("失败条目 404", 404, mixedItems.get(1).get("status"));
        check("失败后续条目仍执行", srv.content(BASE + "/bulk/04-renamed.txt") != null);

        Map<String, Object> noOverwrite = call(rw, args("action", "move", "items", List.of(
                Map.of("path", "bulk/05-课.txt", "destPath", "bulk/06-课.txt")), "confirm", true));
        eq("批量默认不覆盖", 1, noOverwrite.get("failed"));
        eq("批量默认不覆盖状态", 412, list(noOverwrite.get("items")).get(0).get("status"));

        Map<String, Object> deleted = call(rw, args("action", "delete",
                "paths", List.of("app.log", "nope.txt"), "confirm", true));
        List<?> deletedList = (List<?>) deleted.get("deleted");
        eq("删除成功条数", 1, deletedList.size());
        eq("删除路径", "app.log", deletedList.get(0));
        check("服务端已删除", srv.content(BASE + "/app.log") == null);
        List<Map<String, Object>> failed = list(deleted.get("failed"));
        eq("404 计入失败", 1, failed.size());
        eq("失败状态码", 404, failed.get(0).get("status"));

        String quotaError = expectError("507 存储不足", "存储空间不足",
                () -> call(rw, args("action", "put", "path", "upload/quota.bin",
                        "content", "x", "confirm", true)));
        check("507 提示已脱敏", !quotaError.contains(PASS));
        eq("507 未写入文件", null, srv.content(BASE + "/upload/quota.bin"));
    }

    private static void errorMappingAndRedaction(Srv srv) throws Exception {
        section("错误映射与脱敏");

        ResourceTool wrongPass = tool(configWith(srv, true, "docs", null, "wrong-password"));
        String unauthorized = expectError("密码错误", "认证失败",
                () -> wrongPass.execute(args("action", "list")));
        notContains("401 不泄漏密码", unauthorized, "wrong-password");

        ResourceTool rw = tool(config(srv, true, null, null));
        String boom = expectError("500 携带服务端说明", "服务端说明",
                () -> rw.execute(args("action", "get", "path", "boom.txt")));
        contains("错误信息已脱敏", boom, "***");
        notContains("错误信息不含密码", boom, PASS);

        expectError("未知实例", "未知实例",
                () -> rw.execute(args("action", "list", "instance", "missing")));
        expectError("未知 action", "不支持的 action",
                () -> rw.execute(args("action", "chmod")));
        expectError("未知 URL 资源", "资源不存在",
                () -> rw.execute(args("action", "list", "path", "missing-dir")));
    }

    private static void multiInstance(Srv srv, Path artifacts) throws Exception {
        section("多实例与默认实例");

        Map<String, Object> cfg = config(srv, true, null, artifacts);
        cfg.put("instances", List.of(
                row("rw", "http://127.0.0.1:" + srv.port() + BASE, true, null),
                row("ro", "http://127.0.0.1:" + srv.port() + BASE, false, null)));
        cfg.put("defaultInstance", "rw");
        ResourceTool multi = tool(cfg);

        eq("默认实例生效", "rw", call(multi, args("action", "list")).get("instance"));
        eq("显式实例生效", "ro", call(multi, args("action", "list", "instance", "ro")).get("instance"));

        Map<String, Object> noDefault = config(srv, true, null, artifacts);
        noDefault.put("instances", List.of(
                row("a", "http://127.0.0.1:" + srv.port() + BASE, false, null),
                row("b", "http://127.0.0.1:" + srv.port() + BASE, false, null)));
        ResourceTool ambiguous = tool(noDefault);
        String message = expectError("多实例未指定", "instance 必填",
                () -> ambiguous.execute(args("action", "list")));
        contains("提示可用实例", message, "a、b");
    }

    private static void pathSafety(Srv srv, ResourceTool rw) {
        section("路径安全");

        int before = srv.count();
        expectError("拒绝 ..", "不能包含 ..",
                () -> rw.execute(args("action", "get", "path", "../etc/passwd")));
        expectError("拒绝嵌入 ..", "不能包含 ..",
                () -> rw.execute(args("action", "list", "path", "docs/../../etc")));
        expectError("拒绝控制字符", "控制字符",
                () -> rw.execute(args("action", "list", "path", "a\u0001b")));
        expectError("拒绝超长路径", "字符上限",
                () -> rw.execute(args("action", "list", "path", "a".repeat(3000))));
        expectError("delete 缺路径", "需要 path 或 paths",
                () -> rw.execute(args("action", "delete", "confirm", true)));
        expectError("delete 超过 20 个", "最多删除",
                () -> rw.execute(args("action", "delete", "confirm", true, "dryRun", true,
                        "paths", List.of("a1", "a2", "a3", "a4", "a5", "a6", "a7", "a8", "a9", "a10",
                                "a11", "a12", "a13", "a14", "a15", "a16", "a17", "a18", "a19", "a20", "a21"))));
        eq("非法路径零请求", before, srv.count());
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

    private static String error(Call body) {
        try {
            body.run();
            return null;
        } catch (Throwable t) {
            String message = t.getMessage();
            return message == null || message.isBlank() ? t.getClass().getSimpleName() : message;
        }
    }

    private static String expectError(String label, String needle, Call body) {
        String message = error(body);
        check(label + " 应抛出异常", message != null);
        if (message != null) {
            check(label + " 消息含「" + needle + "」，实际：" + message, message.contains(needle));
        }
        return message == null ? "" : message;
    }

    private static void expectConfigError(String label, String needle, Map<String, Object> config) throws Exception {
        String message = error(() -> tool(config).execute(args("action", "list")));
        check(label + " 应在配置阶段失败", message != null && message.contains("WebDAV 插件配置有误"));
        if (message != null) {
            check(label + " 消息含「" + needle + "」，实际：" + message, message.contains(needle));
        }
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> list(Object raw) {
        return raw == null ? List.of() : (List<Map<String, Object>>) raw;
    }

    private static boolean isSorted(Set<String> paths) {
        List<String> ordered = new ArrayList<>(paths);
        List<String> sorted = new ArrayList<>(ordered);
        sorted.sort(String::compareTo);
        return ordered.equals(sorted);
    }

    private static Map<String, Object> call(ResourceTool tool, Map<String, Object> args) throws Exception {
        Object out = tool.execute(args);
        check("返回 Map", out instanceof Map);
        @SuppressWarnings("unchecked")
        Map<String, Object> map = (Map<String, Object>) out;
        return map;
    }

    // ------------------------------------------------------------ tool config

    private static ResourceTool tool(Map<String, Object> config) {
        ResourceTool tool = new ResourceTool();
        tool.configure(config);
        return tool;
    }

    private static Map<String, Object> config(Srv srv, boolean allowWrite, String basePath, Path artifacts) {
        return configWith(srv, allowWrite, basePath, artifacts, PASS);
    }

    private static Map<String, Object> configWith(Srv srv, boolean allowWrite, String basePath,
                                                  Path artifacts, String password) {
        Map<String, Object> cfg = new LinkedHashMap<>();
        cfg.put("instances", List.of(row("alpha", "http://127.0.0.1:" + srv.port() + BASE,
                allowWrite, basePath, password)));
        cfg.put("allowHttpEndpoint", true);
        cfg.put("maxGetBytes", 1024);
        cfg.put("maxPutBytes", 1024);
        cfg.put("maxDownloadBytes", 1024 * 1024);
        cfg.put("requestTimeoutSeconds", 5);
        cfg.put("debug", true);
        if (artifacts != null) {
            cfg.put("__artifactDir", artifacts.toString());
        }
        return cfg;
    }

    private static Map<String, Object> cfgWithUrl(Srv srv, String url) {
        Map<String, Object> cfg = new LinkedHashMap<>();
        cfg.put("instances", List.of(row("alpha", url, false, null)));
        cfg.put("allowHttpEndpoint", true);
        return cfg;
    }

    private static Map<String, Object> cfgRows(Srv srv, Map<String, Object>... rows) {
        Map<String, Object> cfg = new LinkedHashMap<>();
        cfg.put("instances", List.of(rows));
        cfg.put("allowHttpEndpoint", true);
        return cfg;
    }

    private static Map<String, Object> row(String name, String url, Boolean allowWrite, String basePath) {
        return row(name, url, allowWrite, basePath, PASS);
    }

    private static Map<String, Object> row(String name, String url, Boolean allowWrite,
                                           String basePath, String password) {
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("name", name);
        row.put("url", url);
        row.put("username", USER);
        row.put("password", password);
        if (basePath != null) {
            row.put("basePath", basePath);
        }
        row.put("allowWrite", allowWrite);
        return row;
    }

    private static Map<String, Object> args(Object... pairs) {
        Map<String, Object> out = new LinkedHashMap<>();
        for (int i = 0; i + 1 < pairs.length; i += 2) {
            if (pairs[i + 1] != null) {
                out.put(String.valueOf(pairs[i]), pairs[i + 1]);
            }
        }
        return out;
    }

    @FunctionalInterface
    private interface Call {
        Object run() throws Exception;
    }

    // --------------------------------------------------------------- fixtures

    private static String fixtureLog() {
        StringBuilder sb = new StringBuilder(5000);
        int line = 0;
        while (sb.length() < 5000) {
            sb.append("2026-10-27 08:00:00 INFO request-").append(line++).append(" handled\n");
        }
        return sb.substring(0, 5000);
    }

    private static byte[] pdfBytes() {
        byte[] data = new byte[300];
        for (int i = 0; i < data.length; i++) {
            data[i] = (byte) (i % 251);
        }
        return data;
    }

    private static void deleteTree(Path root) {
        try (var walk = Files.walk(root)) {
            walk.sorted((a, b) -> b.getNameCount() - a.getNameCount())
                    .forEach(path -> {
                        try {
                            Files.deleteIfExists(path);
                        } catch (IOException ignored) {
                            // 清理尽力而为
                        }
                    });
        } catch (IOException ignored) {
            // 清理尽力而为
        }
    }

    // ----------------------------------------------------------------- server

    private static final class Srv {
        private final HttpServer server;
        private final java.util.concurrent.ExecutorService pool = Executors.newFixedThreadPool(4);
        private final Map<String, Node> nodes = new LinkedHashMap<>();
        private final List<String> requests = new ArrayList<>();
        private final Set<String> auths = new LinkedHashSet<>();
        private final AtomicInteger count = new AtomicInteger();
        private volatile String lastDestination;
        private volatile boolean sawRange;

        Srv() throws IOException {
            server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.setExecutor(pool);
            server.createContext("/", this::handle);
            seed();
        }

        private void seed() {
            nodes.put(BASE, Node.dir(BASE));
            nodes.put(BASE + "/docs", Node.dir(BASE + "/docs"));
            nodes.put(BASE + "/docs/a.md", Node.file(BASE + "/docs/a.md",
                    "markdown content".getBytes(StandardCharsets.UTF_8), "text/markdown"));
            nodes.put(BASE + "/readme.txt", Node.file(BASE + "/readme.txt",
                    "hello webdav\n".getBytes(StandardCharsets.UTF_8), "text/plain; charset=utf-8"));
            nodes.put(BASE + "/app.log", Node.file(BASE + "/app.log",
                    fixtureLog().getBytes(StandardCharsets.UTF_8), "text/plain; charset=utf-8"));
            nodes.put(BASE + "/report 2026.pdf", Node.file(BASE + "/report 2026.pdf",
                    pdfBytes(), "application/pdf"));
            nodes.put(BASE + "/报表.txt", Node.file(BASE + "/报表.txt",
                    "中文内容".getBytes(StandardCharsets.UTF_8), "text/plain; charset=utf-8"));
            nodes.put(BASE + "/boom.txt", Node.failing(BASE + "/boom.txt",
                    "boom".getBytes(StandardCharsets.UTF_8), "text/plain"));
            nodes.put(BASE + "/bulk", Node.dir(BASE + "/bulk"));
            for (int i = 1; i <= 7; i++) {
                String path = BASE + "/bulk/[P" + i + "].txt";
                nodes.put(path, Node.file(path, ("p" + i).getBytes(StandardCharsets.UTF_8), "text/plain"));
            }
        }

        void start() {
            server.start();
        }

        void stop() {
            server.stop(0);
            pool.shutdownNow();
        }

        int port() {
            return server.getAddress().getPort();
        }

        int count() {
            return count.get();
        }

        String lastAuthorization() {
            synchronized (auths) {
                return auths.isEmpty() ? null : auths.iterator().next();
            }
        }

        int distinctAuthorizations() {
            synchronized (auths) {
                return auths.size();
            }
        }

        synchronized boolean seen(String request) {
            return requests.contains(request);
        }

        synchronized boolean seenGet(String path) {
            return requests.contains("GET " + path);
        }

        synchronized boolean seenRange() {
            return sawRange;
        }

        synchronized String lastDestination() {
            return lastDestination;
        }

        synchronized boolean isDir(String path) {
            Node node = nodes.get(path);
            return node != null && node.dir;
        }

        synchronized byte[] content(String path) {
            Node node = nodes.get(path);
            return node == null ? null : node.data;
        }

        private void handle(HttpExchange exchange) throws IOException {
            count.incrementAndGet();
            String method = exchange.getRequestMethod();
            String path = exchange.getRequestURI().getPath();
            byte[] body = exchange.getRequestBody().readAllBytes();
            String auth = exchange.getRequestHeaders().getFirst("Authorization");
            String destination = exchange.getRequestHeaders().getFirst("Destination");
            if (auth != null) {
                synchronized (auths) {
                    auths.add(auth);
                }
            }
            synchronized (this) {
                requests.add(method + " " + path);
                lastDestination = destination;
            }

            if (!EXPECTED_AUTH.equals(auth)) {
                sendXml(exchange, 401, "<?xml version=\"1.0\" encoding=\"utf-8\"?>"
                        + "<d:error xmlns:d=\"DAV:\"><d:message>unauthorized</d:message></d:error>");
                return;
            }

            String key = normalize(path);
            switch (method) {
                case "PROPFIND" -> propfind(exchange, key);
                case "GET" -> get(exchange, key);
                case "PUT" -> put(exchange, key, body);
                case "MKCOL" -> mkcol(exchange, key);
                case "MOVE" -> moveCopy(exchange, key, false);
                case "COPY" -> moveCopy(exchange, key, true);
                case "DELETE" -> delete(exchange, key);
                default -> send(exchange, 405, "text/plain; charset=utf-8",
                        "method not allowed".getBytes(StandardCharsets.UTF_8));
            }
        }

        private void propfind(HttpExchange exchange, String key) throws IOException {
            Node node;
            synchronized (this) {
                node = nodes.get(key);
            }
            if (node == null) {
                sendXml(exchange, 404, errorXml("not found"));
                return;
            }
            if (node.fail) {
                sendXml(exchange, 500, errorXml("upstream failed with password \"" + PASS + "\""));
                return;
            }
            String depth = exchange.getRequestHeaders().getFirst("Depth");
            List<Node> out = new ArrayList<>();
            out.add(node);
            if ("1".equals(depth)) {
                synchronized (this) {
                    for (Node child : nodes.values()) {
                        if (!child.path.equals(node.path) && parentOf(child.path).equals(node.path)) {
                            out.add(child);
                        }
                    }
                }
            }
            sendXml(exchange, 207, multistatus(out));
        }

        private void get(HttpExchange exchange, String key) throws IOException {
            Node node;
            synchronized (this) {
                node = nodes.get(key);
            }
            if (node == null) {
                sendXml(exchange, 404, errorXml("not found"));
                return;
            }
            if (node.fail) {
                sendXml(exchange, 500, errorXml("upstream failed with password \"" + PASS + "\""));
                return;
            }
            if (node.dir) {
                send(exchange, 405, "text/plain; charset=utf-8",
                        "is a directory".getBytes(StandardCharsets.UTF_8));
                return;
            }
            byte[] data = node.data;
            String range = exchange.getRequestHeaders().getFirst("Range");
            if (range != null) {
                sawRange = true;
                int start = 0;
                int end = data.length - 1;
                if (range.startsWith("bytes=")) {
                    String spec = range.substring("bytes=".length()).trim();
                    int dash = spec.indexOf('-');
                    try {
                        start = Integer.parseInt(spec.substring(0, dash).trim());
                        String endText = dash + 1 < spec.length() ? spec.substring(dash + 1).trim() : "";
                        if (!endText.isEmpty()) {
                            end = Integer.parseInt(endText);
                        }
                    } catch (RuntimeException ignored) {
                        start = 0;
                        end = data.length - 1;
                    }
                }
                if (start >= data.length) {
                    exchange.getResponseHeaders().set("Content-Range", "bytes */" + data.length);
                    send(exchange, 416, "text/plain; charset=utf-8", new byte[0]);
                    return;
                }
                end = Math.min(end, data.length - 1);
                byte[] part = Arrays.copyOfRange(data, start, end + 1);
                exchange.getResponseHeaders().set("Content-Range",
                        "bytes " + start + "-" + end + "/" + data.length);
                send(exchange, 206, node.contentType, part);
                return;
            }
            send(exchange, 200, node.contentType, data);
        }

        private void put(HttpExchange exchange, String key, byte[] body) throws IOException {
            if (key.endsWith("/quota.bin")) {
                sendXml(exchange, 507, errorXml("insufficient storage"));
                return;
            }
            boolean created;
            synchronized (this) {
                Node parent = nodes.get(parentOf(key));
                if (parent == null || !parent.dir) {
                    sendXml(exchange, 409, errorXml("conflict"));
                    return;
                }
                created = !nodes.containsKey(key);
                String type = exchange.getRequestHeaders().getFirst("Content-Type");
                nodes.put(key, Node.file(key, body, type == null ? "application/octet-stream" : type));
            }
            send(exchange, created ? 201 : 204, null, null);
        }

        private void mkcol(HttpExchange exchange, String key) throws IOException {
            synchronized (this) {
                if (nodes.containsKey(key)) {
                    sendXml(exchange, 405, errorXml("already exists"));
                    return;
                }
                Node parent = nodes.get(parentOf(key));
                if (parent == null || !parent.dir) {
                    sendXml(exchange, 409, errorXml("conflict"));
                    return;
                }
                nodes.put(key, Node.dir(key));
            }
            send(exchange, 201, null, null);
        }

        private void moveCopy(HttpExchange exchange, String key, boolean copy) throws IOException {
            String destination = exchange.getRequestHeaders().getFirst("Destination");
            if (destination == null) {
                sendXml(exchange, 400, errorXml("missing destination"));
                return;
            }
            String destKey = normalize(URI.create(destination).getPath());
            String overwrite = exchange.getRequestHeaders().getFirst("Overwrite");
            synchronized (this) {
                Node source = nodes.get(key);
                if (source == null) {
                    sendXml(exchange, 404, errorXml("not found"));
                    return;
                }
                Node parent = nodes.get(parentOf(destKey));
                if (parent == null || !parent.dir) {
                    sendXml(exchange, 409, errorXml("conflict"));
                    return;
                }
                boolean existed = nodes.containsKey(destKey);
                if (existed && "F".equalsIgnoreCase(overwrite)) {
                    sendXml(exchange, 412, errorXml("precondition failed"));
                    return;
                }
                if (existed) {
                    removeTree(destKey);
                }
                copyTree(key, destKey);
                if (!copy) {
                    removeTree(key);
                }
            }
            send(exchange, 201, null, null);
        }

        private void delete(HttpExchange exchange, String key) throws IOException {
            boolean existed;
            synchronized (this) {
                existed = nodes.containsKey(key);
                if (existed) {
                    removeTree(key);
                }
            }
            if (!existed) {
                sendXml(exchange, 404, errorXml("not found"));
                return;
            }
            send(exchange, 204, null, null);
        }

        private void copyTree(String from, String to) {
            List<String> keys = new ArrayList<>(nodes.keySet());
            for (String key : keys) {
                if (key.equals(from) || key.startsWith(from + "/")) {
                    Node node = nodes.get(key);
                    String target = to + key.substring(from.length());
                    nodes.put(target, new Node(target, node.dir, node.data, node.contentType, node.fail));
                }
            }
        }

        private void removeTree(String key) {
            List<String> keys = new ArrayList<>(nodes.keySet());
            for (String candidate : keys) {
                if (candidate.equals(key) || candidate.startsWith(key + "/")) {
                    nodes.remove(candidate);
                }
            }
        }

        private String multistatus(List<Node> entries) {
            StringBuilder sb = new StringBuilder("<?xml version=\"1.0\" encoding=\"utf-8\"?>");
            sb.append("<d:multistatus xmlns:d=\"DAV:\">");
            for (Node node : entries) {
                sb.append("<d:response><d:href>").append(xmlEscape(encodedHref(node.path)))
                        .append(node.dir ? "/" : "").append("</d:href>")
                        .append("<d:propstat><d:prop>");
                if (node.dir) {
                    sb.append("<d:displayname>").append(xmlEscape(nameOf(node.path))).append("</d:displayname>");
                    sb.append("<d:resourcetype><d:collection/></d:resourcetype>");
                } else {
                    sb.append("<d:resourcetype/>");
                    sb.append("<d:getcontentlength>").append(node.data.length).append("</d:getcontentlength>");
                    sb.append("<d:getcontenttype>").append(xmlEscape(node.contentType)).append("</d:getcontenttype>");
                    sb.append("<d:getetag>\"").append(Integer.toHexString(Arrays.hashCode(node.data)))
                            .append("\"</d:getetag>");
                }
                sb.append("<d:getlastmodified>Tue, 20 Oct 2026 08:00:00 GMT</d:getlastmodified>");
                sb.append("</d:prop><d:status>HTTP/1.1 200 OK</d:status></d:propstat></d:response>");
            }
            sb.append("</d:multistatus>");
            return sb.toString();
        }

        private static String errorXml(String message) {
            return "<?xml version=\"1.0\" encoding=\"utf-8\"?>"
                    + "<d:error xmlns:d=\"DAV:\"><d:message>" + xmlEscape(message) + "</d:message></d:error>";
        }

        private static String encodedHref(String path) {
            try {
                return new URI(null, null, path, null).getRawPath();
            } catch (URISyntaxException e) {
                return path;
            }
        }

        private static String nameOf(String path) {
            int slash = path.lastIndexOf('/');
            return slash >= 0 ? path.substring(slash + 1) : path;
        }

        private static String parentOf(String path) {
            int slash = path.lastIndexOf('/');
            if (slash <= 0) {
                return "/";
            }
            return path.substring(0, slash);
        }

        private static String normalize(String path) {
            String value = path == null || path.isEmpty() ? "/" : path;
            while (value.length() > 1 && value.endsWith("/")) {
                value = value.substring(0, value.length() - 1);
            }
            return value;
        }

        private static String xmlEscape(String value) {
            return value == null ? "" : value.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
        }

        private static void sendXml(HttpExchange exchange, int status, String xml) throws IOException {
            send(exchange, status, "application/xml; charset=utf-8", xml.getBytes(StandardCharsets.UTF_8));
        }

        private static void send(HttpExchange exchange, int status, String contentType, byte[] body) throws IOException {
            Headers headers = exchange.getResponseHeaders();
            if (contentType != null) {
                headers.set("Content-Type", contentType);
            }
            headers.set("DAV", "1,2");
            if (status == 204 || body == null) {
                exchange.sendResponseHeaders(status, -1);
                exchange.close();
                return;
            }
            exchange.sendResponseHeaders(status, body.length);
            try (var output = exchange.getResponseBody()) {
                output.write(body);
            }
        }

        private static final class Node {
            final String path;
            final boolean dir;
            final byte[] data;
            final String contentType;
            final boolean fail;

            Node(String path, boolean dir, byte[] data, String contentType, boolean fail) {
                this.path = path;
                this.dir = dir;
                this.data = data;
                this.contentType = contentType;
                this.fail = fail;
            }

            static Node dir(String path) {
                return new Node(path, true, null, "httpd/unix-directory", false);
            }

            static Node file(String path, byte[] data, String contentType) {
                return new Node(path, false, data, contentType, false);
            }

            static Node failing(String path, byte[] data, String contentType) {
                return new Node(path, false, data, contentType, true);
            }
        }
    }
}
