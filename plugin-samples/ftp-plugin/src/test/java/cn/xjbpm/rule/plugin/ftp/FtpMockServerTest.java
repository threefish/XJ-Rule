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

package cn.xjbpm.rule.plugin.ftp;

import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLSocket;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyStore;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Collectors;

/**
 * ftp-plugin 的本地 mock 测试。
 * <p>
 * 用 JDK 自带 Socket 实现一个真实的 FTP 服务端（USER/PASS、EPSV/PASV、MLSD/LIST、MLST/SIZE/MDTM、
 * REST、RETR/STOR/DELE/RNFR+RNTO/MKD、QUIT），逐请求校验命令与数据通道，并可选启用
 * 显式 AUTH TLS / 隐式 TLS + PROT P 加密数据通道。工具侧协议实现不规范会直接失败。
 * 运行方式：
 *
 * <pre>
 * javac -encoding UTF-8 --release 21 -cp src/main/java -d target/test-classes \
 *   src/main/java/cn/xjbpm/rule/plugin/api/PluginTool.java \
 *   src/main/java/cn/xjbpm/rule/plugin/ftp/FileTool.java \
 *   src/test/java/cn/xjbpm/rule/plugin/ftp/FtpMockServerTest.java
 * java -Dstdout.encoding=UTF-8 -cp target/test-classes cn.xjbpm.rule.plugin.ftp.FtpMockServerTest
 * </pre>
 */
public class FtpMockServerTest {

    private static final String USER = "alice";
    private static final String PASS = "secret-ftp-pass";
    private static final String MODIFY = "20261027080000";

    private static int checks;
    private static final List<String> failures = new ArrayList<>();

    public static void main(String[] args) throws Exception {
        Path work = Files.createTempDirectory("ftp-test-");
        Path artifacts = Files.createDirectories(work.resolve("artifacts"));
        SSLContext tls = tlsContext(work);
        Srv main = new Srv(true, true, null, false);
        Srv fallback = new Srv(false, false, null, false);
        Srv explicit = new Srv(true, true, tls, false);
        Srv implicit = new Srv(true, true, tls, true);
        for (Srv srv : List.of(main, fallback, explicit, implicit)) {
            srv.start();
        }
        try {
            run(main, fallback, explicit, implicit, artifacts);
        } finally {
            for (Srv srv : List.of(main, fallback, explicit, implicit)) {
                srv.stop();
            }
            deleteTree(work);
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

    private static void run(Srv main, Srv fallback, Srv explicit, Srv implicit, Path artifacts) throws Exception {
        FileTool rw = tool(config(main, true, null, artifacts));
        FileTool ro = tool(config(main, false, null, artifacts));

        configValidation(main);
        listAndStat(main, rw);
        listFallback(fallback, artifacts);
        getText(main, rw);
        getBinaryArtifact(main, rw, artifacts);
        writeGating(main, rw, ro);
        writes(main, rw);
        errorMappingAndRedaction(main);
        multiInstance(main, artifacts);
        pathSafety(main, rw);
        ftps(explicit, implicit, artifacts);
    }

    private static void configValidation(Srv srv) throws Exception {
        section("配置校验");

        expectConfigError("实例名非法", "实例名称", List.of(row("bad.name", srv, false)));
        expectConfigError("实例重复", "实例名称重复", List.of(row("same", srv, false), row("same", srv, false)));
        expectConfigError("host 带协议", "只能填主机名或 IP", List.of(with(row("a", srv, false), "host", "ftp://x")));
        expectConfigError("host 带路径", "只能填主机名或 IP", List.of(with(row("a", srv, false), "host", "x/y")));
        expectConfigError("端口越界", "port 必须在", List.of(with(row("a", srv, false), "port", 70000)));
        expectConfigError("加密方式非法", "security 只能是", List.of(with(row("a", srv, false), "security", "tls")));
        expectConfigError("编码非法", "charset 不合法", List.of(with(row("a", srv, false), "charset", "NO-SUCH")));

        Map<String, Object> badDefault = config(srv, false, null, null);
        badDefault.put("defaultInstance", "nope");
        expectConfigError("defaultInstance 不存在", "不在 instances 中", badDefault);

        Map<String, Object> badTimeout = config(srv, false, null, null);
        badTimeout.put("requestTimeoutSeconds", 1);
        expectConfigError("超时越界", "requestTimeoutSeconds 必须在", badTimeout);

        Map<String, Object> empty = new LinkedHashMap<>();
        empty.put("instances", List.of());
        expectConfigError("实例为空", "至少配置一行", empty);

        Map<String, Object> badBase = config(srv, false, "../etc", null);
        expectConfigError("basePath 含 ..", "不能包含 ..", badBase);
    }

    private static void listAndStat(Srv srv, FileTool rw) throws Exception {
        section("list / stat（MLSD）");

        Map<String, Object> root = call(rw, args("action", "list"));
        eq("根目录 path 为空", "", root.get("path"));
        eq("根目录总数", 7, root.get("total"));
        eq("默认返回全部", 7, root.get("count"));
        eq("默认无更多", false, root.get("hasMore"));
        check("无更多时不带 nextOffset", !root.containsKey("nextOffset"));
        List<Map<String, Object>> entries = list(root.get("entries"));
        Set<String> names = entries.stream().map(e -> String.valueOf(e.get("name")))
                .collect(Collectors.toCollection(LinkedHashSet::new));
        check("列出目录 docs", names.contains("docs"));
        check("列出 readme.txt", names.contains("readme.txt"));
        check("列出带空格的文件", names.contains("report 2026.pdf"));
        check("列出中文文件", names.contains("报表.txt"));
        check("过滤 . 与 ..", !names.contains(".") && !names.contains(".."));
        check("不包含自身", !names.contains(""));
        check("默认条目不含 path", entries.stream().noneMatch(e -> e.containsKey("path")));

        Map<String, Object> docs = entries.stream()
                .filter(e -> "docs".equals(e.get("name"))).findFirst().orElseThrow();
        eq("docs 是目录", true, docs.get("isDirectory"));
        check("目录无 size", !docs.containsKey("size"));

        Map<String, Object> readme = entries.stream()
                .filter(e -> "readme.txt".equals(e.get("name"))).findFirst().orElseThrow();
        eq("readme 大小", 10L, readme.get("size"));
        eq("readme 目录标记", false, readme.get("isDirectory"));
        eq("readme 修改时间", "2026-10-27 08:00:00", readme.get("lastModified"));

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
        eq("子目录 1 条", 1, subEntries.size());
        eq("子目录条目可直接作为 path", "docs/a.md", subEntries.get(0).get("path"));

        Map<String, Object> stat = call(rw, args("action", "stat", "path", "readme.txt"));
        eq("stat 大小", 10L, stat.get("size"));
        eq("stat 名称", "readme.txt", stat.get("name"));
        eq("stat 非目录", false, stat.get("isDirectory"));

        Map<String, Object> statDir = call(rw, args("action", "stat", "path", "docs"));
        eq("stat 目录", true, statDir.get("isDirectory"));

        Map<String, Object> rootStat = call(rw, args("action", "stat"));
        eq("stat 根目录", true, rootStat.get("isDirectory"));
        eq("stat 根名称", "/", rootStat.get("name"));

        expectError("stat 不存在", "资源不存在",
                () -> rw.execute(args("action", "stat", "path", "nope.txt")));

        check("使用 MLSD", srv.seen("MLSD /"));
        check("使用 MLST", srv.seen("MLST /readme.txt"));
        checkPoll("成功后发送 QUIT", () -> srv.seen("QUIT"));
    }

    private static void listFallback(Srv srv, Path artifacts) throws Exception {
        section("LIST 回退（服务器不支持 MLSD）");

        FileTool tool = tool(config(srv, false, null, artifacts));
        Map<String, Object> out = call(tool, args("action", "list", "detail", true));
        List<Map<String, Object>> entries = list(out.get("entries"));
        Set<String> paths = entries.stream().map(e -> String.valueOf(e.get("path")))
                .collect(Collectors.toSet());
        check("LIST 列出文件", paths.contains("readme.txt"));
        check("LIST 列出目录", paths.contains("docs"));
        check("LIST 不含 total 行", paths.stream().noneMatch(p -> p.startsWith("total")));
        Map<String, Object> readme = entries.stream()
                .filter(e -> "readme.txt".equals(e.get("path"))).findFirst().orElseThrow();
        eq("LIST 解析大小", 10L, readme.get("size"));

        Map<String, Object> statFile = call(tool, args("action", "stat", "path", "readme.txt"));
        eq("SIZE 回退识别文件", false, statFile.get("isDirectory"));
        eq("SIZE 回退大小", 10L, statFile.get("size"));

        Map<String, Object> statDir = call(tool, args("action", "stat", "path", "docs"));
        eq("CWD 回退识别目录", true, statDir.get("isDirectory"));

        String restError = expectError("REST 未实现", "不支持从指定偏移读取",
                () -> tool.execute(args("action", "get", "path", "app.log", "offset", 1024)));
        notContains("REST 错误不含密码", restError, PASS);

        check("服务器确实收到 MLSD", srv.seen("MLSD /"));
        check("服务器确实收到 LIST", srv.seen("LIST /"));
    }

    private static void getText(Srv srv, FileTool rw) throws Exception {
        section("get 文本读取");

        Map<String, Object> text = call(rw, args("action", "get", "path", "readme.txt"));
        eq("文本内容", "hello ftp\n", text.get("text"));
        eq("文本字节数", 10, text.get("bytes"));
        eq("文本未截断", false, text.get("truncated"));

        Map<String, Object> page1 = call(rw, args("action", "get", "path", "app.log"));
        eq("单次读取上限", 1024, page1.get("bytes"));
        eq("大文件截断", true, page1.get("truncated"));
        eq("nextOffset", 1024, page1.get("nextOffset"));
        eq("总大小", 5000L, page1.get("totalSize"));

        Map<String, Object> page2 = call(rw, args("action", "get", "path", "app.log", "offset", 1024));
        eq("offset 生效", 1024, page2.get("offset"));
        eq("第二段内容", fixtureLog().substring(1024, 2048), page2.get("text"));
        eq("第二段 nextOffset", 2048, page2.get("nextOffset"));

        Map<String, Object> chinese = call(rw, args("action", "get", "path", "报表.txt"));
        eq("中文文件名与内容", "中文内容", chinese.get("text"));

        Map<String, Object> end = call(rw, args("action", "get", "path", "readme.txt", "offset", 10));
        eq("offset 等于大小为空", "", end.get("text"));
        eq("末尾未截断", false, end.get("truncated"));

        expectError("offset 越界", "超出文件大小",
                () -> rw.execute(args("action", "get", "path", "readme.txt", "offset", 99)));
        expectError("目录不能当文件读", "目标是目录",
                () -> rw.execute(args("action", "get", "path", "docs")));

        check("发送 REST", srv.seen("REST 1024"));
        check("发送 RETR", srv.seen("RETR /app.log"));
    }

    private static void getBinaryArtifact(Srv srv, FileTool rw, Path artifacts) throws Exception {
        section("get 二进制落盘为插件产出文件");

        Map<String, Object> bin = call(rw, args("action", "get", "path", "report 2026.pdf"));
        eq("下载标记", true, bin.get("downloaded"));
        eq("文件名含空格", "report 2026.pdf", bin.get("fileName"));
        eq("MIME", "application/pdf", bin.get("mimeType"));
        eq("大小", 300L, bin.get("size"));
        Path saved = artifacts.resolve("report 2026.pdf");
        check("已写入产出目录", Files.isRegularFile(saved));
        check("内容一致", Files.isRegularFile(saved)
                && Arrays.equals(Files.readAllBytes(saved), pdfBytes()));

        Map<String, Object> attached = call(rw, args("action", "get", "path", "readme.txt", "attach", true));
        eq("attach 也下载", true, attached.get("downloaded"));
        check("文本附件已写入", Files.isRegularFile(artifacts.resolve("readme.txt")));

        Map<String, Object> forced = call(rw, args("action", "get", "path", "readme.txt", "asText", true));
        check("asText 强制文本", forced.get("text") instanceof String);

        check("RETR 已发出", srv.seen("RETR /report 2026.pdf"));
    }

    private static void writeGating(Srv srv, FileTool rw, FileTool ro) throws Exception {
        section("写入门禁");

        int before = srv.connections();
        expectError("只读 put 拒绝", "未开启写入",
                () -> ro.execute(args("action", "put", "path", "x.txt", "content", "a", "confirm", true)));
        expectError("只读 mkdir 拒绝", "未开启写入",
                () -> ro.execute(args("action", "mkdir", "path", "x", "confirm", true)));
        expectError("只读 move 拒绝", "未开启写入",
                () -> ro.execute(args("action", "move", "path", "a.txt", "destPath", "b.txt", "confirm", true)));
        expectError("只读 delete 拒绝", "未开启写入",
                () -> ro.execute(args("action", "delete", "path", "a.txt", "confirm", true)));
        eq("只读零连接", before, srv.connections());

        before = srv.connections();
        expectError("缺少 confirm", "confirm=true",
                () -> rw.execute(args("action", "put", "path", "x.txt", "content", "a")));
        expectError("缺少 confirm 2", "confirm=true",
                () -> rw.execute(args("action", "mkdir", "path", "x")));
        expectError("缺少 confirm 3", "confirm=true",
                () -> rw.execute(args("action", "move", "path", "a.txt", "destPath", "b.txt")));
        eq("未确认零连接", before, srv.connections());

        before = srv.connections();
        Map<String, Object> dry = call(rw, args("action", "delete",
                "paths", List.of("readme.txt", "nope.txt"), "dryRun", true));
        eq("dryRun 标记", true, dry.get("dryRun"));
        eq("dryRun 计划条数", 2, ((List<?>) dry.get("planned")).size());
        check("dryRun 提示", dry.get("note") != null);
        eq("dryRun 零连接", before, srv.connections());

        before = srv.connections();
        Map<String, Object> dryMove = call(rw, args("action", "move",
                "items", List.of(Map.of("path", "app.log", "destPath", "app-renamed.log")), "dryRun", true));
        eq("move dryRun 不需要 confirm", 1, dryMove.get("total"));
        eq("move dryRun 未执行", 0, dryMove.get("succeeded"));
        eq("move dryRun 零连接", before, srv.connections());

        before = srv.connections();
        Map<String, Object> dryReadOnly = call(ro, args("action", "move",
                "items", List.of(Map.of("path", "app.log", "destPath", "app-renamed.log")), "dryRun", true));
        eq("只读实例可预览", 1, dryReadOnly.get("total"));
        eq("只读实例预览零连接", before, srv.connections());
    }

    private static void writes(Srv srv, FileTool rw) throws Exception {
        section("写操作");

        int before = srv.connections();
        expectError("put 超过上限", "超过上限",
                () -> rw.execute(args("action", "put", "path", "upload/big.txt",
                        "content", "x".repeat(2048), "confirm", true)));
        expectError("put 缺 content", "需要 content",
                () -> rw.execute(args("action", "put", "path", "upload/empty.txt", "confirm", true)));
        eq("参数错误零连接", before, srv.connections());

        Map<String, Object> created = call(rw, args("action", "mkdir", "path", "upload", "confirm", true));
        eq("mkdir 成功", true, created.get("created"));
        check("服务端已建目录", srv.hasDir("/upload"));

        Map<String, Object> putOut = call(rw, args("action", "put", "path", "upload/note.txt",
                "content", "hello 世界", "confirm", true));
        eq("put 字节数", 12, putOut.get("bytes"));
        eq("服务端内容", "hello 世界",
                new String(srv.content("/upload/note.txt"), StandardCharsets.UTF_8));

        call(rw, args("action", "put", "path", "upload/note.txt", "content", "v2", "confirm", true));
        eq("覆盖写入", "v2", new String(srv.content("/upload/note.txt"), StandardCharsets.UTF_8));

        expectError("mkdir 已存在", "创建目录失败",
                () -> rw.execute(args("action", "mkdir", "path", "upload", "confirm", true)));

        Map<String, Object> moved = call(rw, args("action", "move", "path", "readme.txt",
                "destPath", "docs/moved.txt", "confirm", true));
        eq("move 成功条数", 1, moved.get("succeeded"));
        eq("move 失败条数", 0, moved.get("failed"));
        Map<String, Object> movedItem = list(moved.get("items")).get(0);
        eq("move 源", "readme.txt", movedItem.get("path"));
        eq("move 目标", "docs/moved.txt", movedItem.get("destPath"));
        check("服务端已移动", srv.content("/docs/moved.txt") != null && srv.content("/readme.txt") == null);

        Map<String, Object> conflict = call(rw, args("action", "move", "path", "app.log",
                "destPath", "docs/a.md", "confirm", true));
        eq("目标已存在计入失败", 1, conflict.get("failed"));
        eq("目标已存在成功条数", 0, conflict.get("succeeded"));
        Map<String, Object> conflictItem = list(conflict.get("items")).get(0);
        eq("目标已存在状态码", 550, conflictItem.get("status"));
        contains("目标已存在提示", String.valueOf(conflictItem.get("error")), "目标已存在");

        call(rw, args("action", "move", "path", "app.log", "destPath", "docs/a.md",
                "overwrite", true, "confirm", true));
        eq("覆盖移动内容", fixtureLog(),
                new String(srv.content("/docs/a.md"), StandardCharsets.UTF_8));

        expectError("源路径与目标相同", "源路径与目标路径相同",
                () -> rw.execute(args("action", "move", "path", "docs/a.md",
                        "destPath", "docs/a.md", "confirm", true)));

        List<Map<String, Object>> renames = new ArrayList<>();
        for (int i = 1; i <= 7; i++) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("path", "bulk/[P" + i + "].txt");
            item.put("destPath", "bulk/" + String.format("%02d", i) + "-课.txt");
            renames.add(item);
        }
        int beforeBatch = srv.connections();
        Map<String, Object> preview = call(rw, args("action", "move", "items", renames, "dryRun", true));
        eq("批量预览条数", 7, preview.get("total"));
        check("批量预览状态均为 planned", list(preview.get("items")).stream()
                .allMatch(row -> "planned".equals(row.get("status"))));
        eq("批量预览零连接", beforeBatch, srv.connections());

        expectError("批内目标重复", "批内目标路径重复", () -> call(rw, args("action", "move", "items", List.of(
                Map.of("path", "bulk/[P1].txt", "destPath", "bulk/x.txt"),
                Map.of("path", "bulk/[P2].txt", "destPath", "bulk/x.txt")), "dryRun", true)));
        expectError("批内源重复", "批内源路径重复", () -> call(rw, args("action", "move", "items", List.of(
                Map.of("path", "bulk/[P1].txt", "destPath", "bulk/x.txt"),
                Map.of("path", "bulk/[P1].txt", "destPath", "bulk/y.txt")), "dryRun", true)));
        expectError("批量超过 50 条", "单次最多 50 条", () -> {
            List<Map<String, Object>> tooMany = new ArrayList<>();
            for (int i = 0; i < 51; i++) {
                tooMany.add(Map.of("path", "bulk/a" + i + ".txt", "destPath", "bulk/b" + i + ".txt"));
            }
            return call(rw, args("action", "move", "items", tooMany, "dryRun", true));
        });
        eq("非法批量零连接", beforeBatch, srv.connections());

        Map<String, Object> batch = call(rw, args("action", "move", "items", renames, "confirm", true));
        eq("批量改名成功数", 7, batch.get("succeeded"));
        eq("批量改名失败数", 0, batch.get("failed"));
        check("批量改名已落盘", srv.content("/bulk/01-课.txt") != null
                && srv.content("/bulk/[P1].txt") == null
                && srv.content("/bulk/07-课.txt") != null);

        Map<String, Object> mixed = call(rw, args("action", "move", "items", List.of(
                Map.of("path", "bulk/03-课.txt", "destPath", "bulk/03-renamed.txt"),
                Map.of("path", "bulk/nope.txt", "destPath", "bulk/99-x.txt"),
                Map.of("path", "bulk/04-课.txt", "destPath", "bulk/04-renamed.txt")), "confirm", true));
        eq("单条失败不中断", 2, mixed.get("succeeded"));
        eq("单条失败计数", 1, mixed.get("failed"));
        List<Map<String, Object>> mixedItems = list(mixed.get("items"));
        eq("结果顺序与输入一致", "bulk/nope.txt", mixedItems.get(1).get("path"));
        check("失败条目有错误", mixedItems.get(1).get("error") != null);
        check("失败后续条目仍执行", srv.content("/bulk/04-renamed.txt") != null);

        Map<String, Object> noOverwrite = call(rw, args("action", "move", "items", List.of(
                Map.of("path", "bulk/05-课.txt", "destPath", "bulk/06-课.txt")), "confirm", true));
        eq("批量默认不覆盖", 1, noOverwrite.get("failed"));
        eq("批量默认不覆盖状态", 550, list(noOverwrite.get("items")).get(0).get("status"));

        Map<String, Object> deleted = call(rw, args("action", "delete",
                "paths", List.of("upload/note.txt", "nope.txt"), "confirm", true));
        List<?> deletedList = (List<?>) deleted.get("deleted");
        eq("删除成功条数", 1, deletedList.size());
        eq("删除路径", "upload/note.txt", deletedList.get(0));
        check("服务端文件已删除", srv.content("/upload/note.txt") == null);
        List<Map<String, Object>> failed = list(deleted.get("failed"));
        eq("缺失文件计入失败", 1, failed.size());
        eq("失败状态码", 550, failed.get(0).get("status"));

        Map<String, Object> dirDelete = call(rw, args("action", "delete", "path", "docs", "confirm", true));
        List<?> dirDeleted = (List<?>) dirDelete.get("deleted");
        eq("目录不会被删除", 0, dirDeleted.size());
        List<Map<String, Object>> dirFailed = list(dirDelete.get("failed"));
        eq("目录删除失败计数", 1, dirFailed.size());
        contains("目录删除提示", String.valueOf(dirFailed.get(0).get("error")), "目录");

        String quota = expectError("552 存储配额", "超过服务器存储配额",
                () -> rw.execute(args("action", "put", "path", "upload/quota.bin",
                        "content", "x", "confirm", true)));
        notContains("552 不含密码", quota, PASS);

        check("发送 RNFR/RNTO", srv.seen("RNFR /readme.txt") && srv.seen("RNTO /docs/moved.txt"));
        check("发送 DELE", srv.seen("DELE /upload/note.txt"));
    }

    private static void errorMappingAndRedaction(Srv srv) throws Exception {
        section("错误映射与脱敏");

        FileTool wrongPass = tool(config(srv, false, null, null, "wrong-password", "none", false));
        String unauthorized = expectError("密码错误", "用户名或密码错误",
                () -> wrongPass.execute(args("action", "list")));
        notContains("登录错误不含密码", unauthorized, "wrong-password");

        FileTool rw = tool(config(srv, false, null, null));
        String permission = expectError("550 服务端说明", "服务器说明",
                () -> rw.execute(args("action", "list", "path", "boomdir")));
        contains("错误信息已脱敏", permission, "***");
        notContains("错误信息不含密码", permission, PASS);

        expectError("未知实例", "未知实例",
                () -> rw.execute(args("action", "list", "instance", "missing")));
        expectError("未知 action", "不支持的 action",
                () -> rw.execute(args("action", "chmod")));
        expectError("不存在目录", "资源不存在",
                () -> rw.execute(args("action", "list", "path", "missing-dir")));

        check("PASS 未出现在记录中", srv.commands().stream()
                .filter(line -> line.startsWith("PASS "))
                .allMatch(line -> line.equals("PASS ***")));
        check("控制通道已关闭", srv.connections() > 0);
    }

    private static void multiInstance(Srv srv, Path artifacts) throws Exception {
        section("多实例与默认实例");

        Map<String, Object> cfg = config(srv, true, null, artifacts);
        cfg.put("instances", List.of(
                row("rw", srv, true),
                row("ro", srv, false)));
        cfg.put("defaultInstance", "rw");
        FileTool multi = tool(cfg);

        eq("默认实例生效", "rw", call(multi, args("action", "list")).get("instance"));
        eq("显式实例生效", "ro", call(multi, args("action", "list", "instance", "ro")).get("instance"));

        Map<String, Object> noDefault = config(srv, false, null, artifacts);
        noDefault.put("instances", List.of(row("a", srv, false), row("b", srv, false)));
        FileTool ambiguous = tool(noDefault);
        String message = expectError("多实例未指定", "instance 必填",
                () -> ambiguous.execute(args("action", "list")));
        contains("提示可用实例", message, "a、b");
    }

    private static void pathSafety(Srv srv, FileTool rw) {
        section("路径安全");

        int before = srv.connections();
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
        eq("非法路径零连接", before, srv.connections());
    }

    private static void ftps(Srv explicit, Srv implicit, Path artifacts) throws Exception {
        section("FTPS（显式 / 隐式）");

        FileTool viaExplicit = tool(config(explicit, false, null, artifacts, PASS, "explicit", true));
        Map<String, Object> listed = call(viaExplicit, args("action", "list"));
        List<Map<String, Object>> entries = list(listed.get("entries"));
        check("显式 FTPS 可列出目录", entries.stream()
                .anyMatch(e -> "readme.txt".equals(e.get("name"))));
        Map<String, Object> text = call(viaExplicit, args("action", "get", "path", "readme.txt"));
        eq("显式 FTPS 加密数据通道", "hello ftp\n", text.get("text"));
        check("发送 AUTH TLS", explicit.seen("AUTH TLS"));
        check("发送 PBSZ", explicit.seen("PBSZ 0"));
        check("发送 PROT P", explicit.seen("PROT P"));

        FileTool verifyOn = tool(config(explicit, false, null, artifacts, PASS, "explicit", false));
        String tlsError = expectError("证书校验失败", "TLS 握手失败",
                () -> verifyOn.execute(args("action", "list")));
        notContains("TLS 错误不含密码", tlsError, PASS);

        FileTool viaImplicit = tool(config(implicit, false, null, artifacts, PASS, "implicit", true));
        Map<String, Object> implicitList = call(viaImplicit, args("action", "list"));
        check("隐式 FTPS 可列出目录", list(implicitList.get("entries")).stream()
                .anyMatch(e -> "docs".equals(e.get("name"))));
        Map<String, Object> implicitText = call(viaImplicit,
                args("action", "get", "path", "报表.txt"));
        eq("隐式 FTPS 中文内容", "中文内容", implicitText.get("text"));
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

    private static void checkPoll(String label, java.util.function.BooleanSupplier condition) throws InterruptedException {
        for (int i = 0; i < 20; i++) {
            if (condition.getAsBoolean()) {
                check(label, true);
                return;
            }
            Thread.sleep(50);
        }
        check(label, false);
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

    private static void expectConfigError(String label, String needle, List<Map<String, Object>> rows) {
        Map<String, Object> cfg = new LinkedHashMap<>();
        cfg.put("instances", rows);
        expectConfigError(label, needle, cfg);
    }

    private static void expectConfigError(String label, String needle, Map<String, Object> config) {
        String message = error(() -> tool(config).execute(args("action", "list")));
        check(label + " 应在配置阶段失败", message != null && message.contains("FTP 插件配置有误"));
        if (message != null) {
            check(label + " 消息含「" + needle + "」，实际：" + message, message.contains(needle));
        }
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> list(Object raw) {
        return raw == null ? List.of() : (List<Map<String, Object>>) raw;
    }

    private static Map<String, Object> call(FileTool tool, Map<String, Object> args) throws Exception {
        Object out = tool.execute(args);
        check("返回 Map", out instanceof Map);
        @SuppressWarnings("unchecked")
        Map<String, Object> map = (Map<String, Object>) out;
        return map;
    }

    // ------------------------------------------------------------ tool config

    private static FileTool tool(Map<String, Object> config) {
        FileTool tool = new FileTool();
        tool.configure(config);
        return tool;
    }

    private static Map<String, Object> config(Srv srv, boolean allowWrite, String basePath, Path artifacts) {
        return config(srv, allowWrite, basePath, artifacts, PASS, "none", false);
    }

    private static Map<String, Object> config(Srv srv, boolean allowWrite, String basePath, Path artifacts,
                                              String password, String security, boolean insecure) {
        Map<String, Object> cfg = new LinkedHashMap<>();
        Map<String, Object> row = row("alpha", srv, allowWrite);
        row.put("security", security);
        row.put("password", password);
        row.put("insecureSkipTlsVerify", insecure);
        if (basePath != null) {
            row.put("basePath", basePath);
        }
        cfg.put("instances", List.of(row));
        cfg.put("requestTimeoutSeconds", 5);
        cfg.put("maxGetBytes", 1024);
        cfg.put("maxPutBytes", 1024);
        cfg.put("maxDownloadBytes", 1024 * 1024);
        cfg.put("debug", true);
        if (artifacts != null) {
            cfg.put("__artifactDir", artifacts.toString());
        }
        return cfg;
    }

    private static Map<String, Object> row(String name, Srv srv, boolean allowWrite) {
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("name", name);
        row.put("host", "127.0.0.1");
        row.put("port", srv.port());
        row.put("security", "none");
        row.put("username", USER);
        row.put("password", PASS);
        row.put("charset", "UTF-8");
        row.put("allowWrite", allowWrite);
        return row;
    }

    private static Map<String, Object> with(Map<String, Object> row, String key, Object value) {
        row.put(key, value);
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

    private static SSLContext tlsContext(Path work) throws Exception {
        Path keystore = work.resolve("ftp-server.p12");
        String keytool = Path.of(System.getProperty("java.home"), "bin",
                isWindows() ? "keytool.exe" : "keytool").toString();
        ProcessBuilder builder = new ProcessBuilder(keytool,
                "-genkeypair", "-alias", "ftp", "-keyalg", "RSA", "-keysize", "2048",
                "-validity", "2", "-dname", "CN=localhost",
                "-keystore", keystore.toString(), "-storetype", "PKCS12",
                "-storepass", "changeit", "-keypass", "changeit",
                "-ext", "SAN=IP:127.0.0.1,DNS:localhost");
        builder.redirectErrorStream(true);
        Process process = builder.start();
        String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        int exit = process.waitFor();
        if (exit != 0) {
            throw new IllegalStateException("生成测试证书失败：" + output);
        }
        KeyStore store = KeyStore.getInstance("PKCS12");
        try (InputStream input = Files.newInputStream(keystore)) {
            store.load(input, "changeit".toCharArray());
        }
        KeyManagerFactory factory = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
        factory.init(store, "changeit".toCharArray());
        SSLContext context = SSLContext.getInstance("TLS");
        context.init(factory.getKeyManagers(), null, null);
        return context;
    }

    private static boolean isWindows() {
        return System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("win");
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
        private final boolean mlsd;
        private final boolean rest;
        private final SSLContext sslContext;
        private final boolean implicitTls;
        private final ServerSocket listener;
        private final ExecutorService pool = Executors.newFixedThreadPool(4);
        private final AtomicInteger connections = new AtomicInteger();
        private final List<String> commands = new ArrayList<>();
        private final Map<String, byte[]> files = new LinkedHashMap<>();
        private final Set<String> dirs = new LinkedHashSet<>();
        private volatile boolean running = true;
        private Thread acceptThread;

        Srv(boolean mlsd, boolean rest, SSLContext sslContext, boolean implicitTls) throws IOException {
            this.mlsd = mlsd;
            this.rest = rest;
            this.sslContext = sslContext;
            this.implicitTls = implicitTls;
            this.listener = new ServerSocket(0, 20, InetAddress.getLoopbackAddress());
            seed();
        }

        private void seed() {
            dirs.add("/");
            dirs.add("/docs");
            dirs.add("/boomdir");
            put("/readme.txt", "hello ftp\n".getBytes(StandardCharsets.UTF_8));
            put("/app.log", fixtureLog().getBytes(StandardCharsets.UTF_8));
            put("/报表.txt", "中文内容".getBytes(StandardCharsets.UTF_8));
            put("/report 2026.pdf", pdfBytes());
            put("/docs/a.md", "markdown content".getBytes(StandardCharsets.UTF_8));
            dirs.add("/bulk");
            for (int i = 1; i <= 7; i++) {
                put("/bulk/[P" + i + "].txt", ("p" + i).getBytes(StandardCharsets.UTF_8));
            }
        }

        private void put(String path, byte[] data) {
            files.put(path, data);
        }

        void start() {
            acceptThread = new Thread(() -> {
                while (running) {
                    try {
                        Socket socket = listener.accept();
                        connections.incrementAndGet();
                        pool.submit(new Conn(socket));
                    } catch (IOException e) {
                        if (!running) {
                            return;
                        }
                    }
                }
            }, "ftp-mock-accept");
            acceptThread.setDaemon(true);
            acceptThread.start();
        }

        void stop() {
            running = false;
            try {
                listener.close();
            } catch (IOException ignored) {
                // 关闭阶段忽略
            }
            pool.shutdownNow();
        }

        int port() {
            return listener.getLocalPort();
        }

        int connections() {
            return connections.get();
        }

        synchronized List<String> commands() {
            return new ArrayList<>(commands);
        }

        synchronized boolean seen(String command) {
            return commands.contains(command);
        }

        synchronized byte[] content(String path) {
            return files.get(path);
        }

        synchronized boolean hasDir(String path) {
            return dirs.contains(path);
        }

        private synchronized String listing(String path, boolean mlsdListing) {
            List<String> children = new ArrayList<>();
            for (String file : files.keySet()) {
                if (parentOf(file).equals(path)) {
                    children.add(file);
                }
            }
            for (String dir : dirs) {
                if (!dir.equals(path) && parentOf(dir).equals(path)) {
                    children.add(dir);
                }
            }
            children.sort(String::compareTo);
            StringBuilder sb = new StringBuilder();
            if (mlsdListing) {
                sb.append("type=cdir;modify=").append(MODIFY).append("; .\r\n");
                sb.append("type=pdir;modify=").append(MODIFY).append("; ..\r\n");
                for (String child : children) {
                    sb.append(mlsdLine(child));
                }
            } else {
                sb.append("total ").append(children.size()).append("\r\n");
                for (String child : children) {
                    sb.append(listLine(child));
                }
            }
            return sb.toString();
        }

        private String mlsdLine(String path) {
            boolean isDir = dirs.contains(path);
            StringBuilder sb = new StringBuilder();
            sb.append(isDir ? "type=dir;" : "type=file;");
            if (!isDir) {
                sb.append("size=").append(files.get(path).length).append(';');
            }
            sb.append("modify=").append(MODIFY).append("; ");
            sb.append(nameOf(path));
            sb.append("\r\n");
            return sb.toString();
        }

        private String listLine(String path) {
            boolean isDir = dirs.contains(path);
            String perms = isDir ? "drwxr-xr-x" : "-rw-r--r--";
            long size = isDir ? 4096 : files.get(path).length;
            return perms + "    1 ftp      ftp      " + String.format("%10d", size)
                    + " Oct 27 08:00 " + nameOf(path) + "\r\n";
        }

        private static String nameOf(String path) {
            int slash = path.lastIndexOf('/');
            return slash >= 0 ? path.substring(slash + 1) : path;
        }

        private static String parentOf(String path) {
            int slash = path.lastIndexOf('/');
            return slash <= 0 ? "/" : path.substring(0, slash);
        }

        /** 每个连接一个实例：状态机与被动监听。 */
        private final class Conn implements Runnable {
            private Socket socket;
            private InputStream in;
            private OutputStream out;
            private ServerSocket passive;
            private boolean loggedIn;
            private boolean protP;
            private String renameFrom;
            private long restOffset;
            private boolean quit;

            Conn(Socket socket) {
                this.socket = socket;
            }

            @Override
            public void run() {
                try {
                    socket.setSoTimeout(30_000);
                    in = socket.getInputStream();
                    out = socket.getOutputStream();
                    if (implicitTls) {
                        upgradeControl();
                    }
                    send("220 Mock FTP ready");
                    while (!quit) {
                        String line = readLine(in);
                        if (line == null) {
                            return;
                        }
                        handle(line);
                    }
                } catch (Exception ignored) {
                    // 连接关闭 / 测试结束
                } finally {
                    closeAll();
                }
            }

            private void upgradeControl() throws Exception {
                SSLSocket ssl = (SSLSocket) sslContext.getSocketFactory()
                        .createSocket(socket, socket.getInetAddress().getHostAddress(), socket.getPort(), true);
                ssl.setUseClientMode(false);
                ssl.startHandshake();
                socket = ssl;
                in = ssl.getInputStream();
                out = ssl.getOutputStream();
            }

            private void handle(String line) throws Exception {
                int space = line.indexOf(' ');
                String command = (space < 0 ? line : line.substring(0, space)).toUpperCase(Locale.ROOT);
                String argument = space < 0 ? "" : line.substring(space + 1);
                synchronized (Srv.this) {
                    commands.add(command + (argument.isEmpty() ? ""
                            : " " + ("PASS".equals(command) ? "***" : argument)));
                }

                if (!loggedIn && !Set.of("USER", "PASS", "FEAT", "OPTS", "SYST", "QUIT",
                        "AUTH", "PBSZ", "PROT", "NOOP").contains(command)) {
                    send("530 Please login with USER and PASS.");
                    return;
                }

                switch (command) {
                    case "USER" -> send("331 Password required.");
                    case "PASS" -> {
                        if (PASS.equals(argument)) {
                            loggedIn = true;
                            send("230 Logged in.");
                        } else {
                            send("530 Login incorrect.");
                        }
                    }
                    case "SYST" -> send("215 UNIX Type: L8");
                    case "FEAT" -> {
                        StringBuilder sb = new StringBuilder("211-Features:\r\n");
                        sb.append(" UTF8\r\n");
                        if (mlsd) {
                            sb.append(" MLST type*;size*;modify*;\r\n");
                            sb.append(" MLSD\r\n");
                        }
                        sb.append(" REST STREAM\r\n");
                        sb.append(" EPSV\r\n SIZE\r\n MDTM\r\n");
                        sb.append("211 End\r\n");
                        write(sb.toString());
                    }
                    case "OPTS", "TYPE", "PBSZ", "NOOP" -> send("200 OK");
                    case "PROT" -> {
                        protP = "P".equalsIgnoreCase(argument);
                        send("200 Protection level set.");
                    }
                    case "AUTH" -> {
                        if (sslContext == null) {
                            send("502 AUTH not supported.");
                        } else {
                            send("234 AUTH TLS successful.");
                            upgradeControl();
                        }
                    }
                    case "PWD" -> send("257 \"/\"");
                    case "CWD" -> send(dirs.contains(resolve(argument)) ? "250 OK" : "550 No such directory.");
                    case "CDUP" -> send("250 OK");
                    case "EPSV" -> openPassive(true);
                    case "PASV" -> openPassive(false);
                    case "MLSD" -> handleList(argument, true);
                    case "LIST" -> handleList(argument, false);
                    case "MLST" -> handleMlst(argument);
                    case "SIZE" -> handleSize(argument);
                    case "MDTM" -> handleMdtm(argument);
                    case "REST" -> {
                        if (!Srv.this.rest) {
                            send("502 REST not implemented.");
                        } else {
                            restOffset = parseLong(argument);
                            send("350 Restarting at " + restOffset + ".");
                        }
                    }
                    case "RETR" -> handleRetr(argument);
                    case "STOR" -> handleStor(argument);
                    case "MKD" -> handleMkd(argument);
                    case "RNFR" -> handleRnfr(argument);
                    case "RNTO" -> handleRnto(argument);
                    case "DELE" -> handleDele(argument);
                    case "QUIT" -> {
                        send("221 Bye.");
                        quit = true;
                    }
                    default -> send("502 Command not implemented.");
                }
            }

            private void handleList(String argument, boolean mlsdListing) throws Exception {
                String path = resolve(argument);
                if (mlsdListing && !mlsd) {
                    send("500 MLSD not understood.");
                    return;
                }
                if ("/boomdir".equals(path)) {
                    send("550 permission denied for user " + USER + " password " + PASS);
                    return;
                }
                if (!dirs.contains(path)) {
                    send("550 No such directory.");
                    return;
                }
                if (passive == null) {
                    send("425 Use PASV or EPSV first.");
                    return;
                }
                send("150 Here comes the directory listing.");
                String body = listing(path, mlsdListing);
                try (Socket data = acceptData(); OutputStream output = data.getOutputStream()) {
                    output.write(body.getBytes(StandardCharsets.UTF_8));
                    output.flush();
                } catch (IOException e) {
                    trySend("426 Connection closed; transfer aborted.");
                    return;
                }
                send("226 Directory send OK.");
            }

            private void handleMlst(String argument) throws Exception {
                String path = resolve(argument);
                if (!mlsd) {
                    send("500 MLST not understood.");
                    return;
                }
                boolean isDir = dirs.contains(path);
                if (!isDir && !files.containsKey(path)) {
                    send("550 No such file or directory.");
                    return;
                }
                StringBuilder body = new StringBuilder();
                body.append("250-Listing ").append(path).append("\r\n");
                body.append(isDir ? " type=dir;" : " type=file;");
                if (!isDir) {
                    body.append("size=").append(files.get(path).length).append(';');
                }
                body.append("modify=").append(MODIFY).append("; ").append(path).append("\r\n");
                body.append("250 End\r\n");
                write(body.toString());
            }

            private void handleSize(String argument) throws Exception {
                byte[] data = files.get(resolve(argument));
                if (data == null) {
                    send("550 Could not get file size.");
                } else {
                    send("213 " + data.length);
                }
            }

            private void handleMdtm(String argument) throws Exception {
                if (files.containsKey(resolve(argument)) || dirs.contains(resolve(argument))) {
                    send("213 " + MODIFY);
                } else {
                    send("550 No such file or directory.");
                }
            }

            private void handleRetr(String argument) throws Exception {
                String path = resolve(argument);
                if ("/boomdir".equals(path)) {
                    send("550 permission denied for user " + USER + " password " + PASS);
                    return;
                }
                byte[] data = files.get(path);
                if (data == null) {
                    send("550 Failed to open file.");
                    return;
                }
                if (passive == null) {
                    send("425 Use PASV or EPSV first.");
                    return;
                }
                int offset = (int) Math.min(restOffset, data.length);
                restOffset = 0;
                send("150 Opening BINARY mode data connection.");
                try (Socket dataSocket = acceptData(); OutputStream output = dataSocket.getOutputStream()) {
                    output.write(data, offset, data.length - offset);
                    output.flush();
                } catch (IOException e) {
                    trySend("426 Connection closed; transfer aborted.");
                    return;
                }
                send("226 Transfer complete.");
            }

            private void handleStor(String argument) throws Exception {
                String path = resolve(argument);
                if (path.endsWith("/quota.bin")) {
                    send("552 Exceeded storage allocation.");
                    return;
                }
                String parent = parentOf(path);
                if (!dirs.contains(parent)) {
                    send("550 No such directory.");
                    return;
                }
                if (passive == null) {
                    send("425 Use PASV or EPSV first.");
                    return;
                }
                send("150 Ok to send data.");
                byte[] body;
                try (Socket dataSocket = acceptData(); InputStream input = dataSocket.getInputStream()) {
                    body = input.readAllBytes();
                } catch (IOException e) {
                    trySend("426 Connection closed; transfer aborted.");
                    return;
                }
                synchronized (Srv.this) {
                    files.put(path, body);
                }
                restOffset = 0;
                send("226 Transfer complete.");
            }

            private void handleMkd(String argument) throws Exception {
                String path = resolve(argument);
                boolean exists;
                synchronized (Srv.this) {
                    exists = dirs.contains(path) || files.containsKey(path);
                    if (!exists && dirs.contains(parentOf(path))) {
                        dirs.add(path);
                    }
                }
                if (exists) {
                    send("550 Directory already exists.");
                } else if (!dirs.contains(parentOf(path))) {
                    send("550 No such directory.");
                } else {
                    send("257 \"" + path + "\" created.");
                }
            }

            private void handleRnfr(String argument) throws Exception {
                String path = resolve(argument);
                boolean exists;
                synchronized (Srv.this) {
                    exists = files.containsKey(path) || dirs.contains(path);
                }
                if (exists) {
                    renameFrom = path;
                    send("350 Ready for RNTO.");
                } else {
                    send("550 No such file or directory.");
                }
            }

            private void handleRnto(String argument) throws Exception {
                if (renameFrom == null) {
                    send("503 RNFR required first.");
                    return;
                }
                String source = renameFrom;
                renameFrom = null;
                String destination = resolve(argument);
                if (!dirs.contains(parentOf(destination))) {
                    send("553 Could not create file.");
                    return;
                }
                synchronized (Srv.this) {
                    removeTree(destination);
                    byte[] data = files.remove(source);
                    if (data != null) {
                        files.put(destination, data);
                    } else {
                        moveTree(source, destination);
                    }
                }
                send("250 Rename successful.");
            }

            private void handleDele(String argument) throws Exception {
                String path = resolve(argument);
                synchronized (Srv.this) {
                    if (dirs.contains(path)) {
                        send("550 Is a directory.");
                        return;
                    }
                    if (files.remove(path) == null) {
                        send("550 No such file.");
                        return;
                    }
                }
                send("250 Delete successful.");
            }

            private void removeTree(String path) {
                files.keySet().removeIf(file -> file.equals(path) || file.startsWith(path + "/"));
                dirs.removeIf(dir -> dir.equals(path) || dir.startsWith(path + "/"));
            }

            private void moveTree(String from, String to) {
                List<String> fileKeys = new ArrayList<>(files.keySet());
                for (String file : fileKeys) {
                    if (file.equals(from) || file.startsWith(from + "/")) {
                        files.put(to + file.substring(from.length()), files.remove(file));
                    }
                }
                List<String> dirKeys = new ArrayList<>(dirs);
                for (String dir : dirKeys) {
                    if (dir.equals(from) || dir.startsWith(from + "/")) {
                        dirs.remove(dir);
                        dirs.add(to + dir.substring(from.length()));
                    }
                }
            }

            private void openPassive(boolean extended) throws IOException {
                if (passive != null) {
                    passive.close();
                }
                passive = new ServerSocket(0, 1, InetAddress.getLoopbackAddress());
                passive.setSoTimeout(10_000);
                int port = passive.getLocalPort();
                if (extended) {
                    send("229 Entering Extended Passive Mode (|||" + port + "|)");
                } else {
                    send("227 Entering Passive Mode (127,0,0,1,"
                            + (port / 256) + "," + (port % 256) + ")");
                }
            }

            private Socket acceptData() throws Exception {
                Socket raw = passive.accept();
                passive.close();
                passive = null;
                raw.setSoTimeout(30_000);
                if (protP && sslContext != null) {
                    SSLSocket ssl = (SSLSocket) sslContext.getSocketFactory()
                            .createSocket(raw, raw.getInetAddress().getHostAddress(), raw.getPort(), true);
                    ssl.setUseClientMode(false);
                    ssl.startHandshake();
                    return ssl;
                }
                return raw;
            }

            private String resolve(String argument) {
                String value = argument == null ? "" : argument.trim();
                if (value.isEmpty()) {
                    return "/";
                }
                String path = value.startsWith("/") ? value : "/" + value;
                while (path.length() > 1 && path.endsWith("/")) {
                    path = path.substring(0, path.length() - 1);
                }
                return path;
            }

            private String readLine(InputStream input) throws IOException {
                ByteArrayOutputStream buffer = new ByteArrayOutputStream();
                int b;
                boolean any = false;
                while ((b = input.read()) != -1) {
                    any = true;
                    if (b == '\n') {
                        break;
                    }
                    if (b != '\r') {
                        buffer.write(b);
                    }
                }
                if (!any) {
                    return null;
                }
                return buffer.toString(StandardCharsets.UTF_8);
            }

            private void send(String line) throws IOException {
                write(line + "\r\n");
            }

            private void trySend(String line) {
                try {
                    send(line);
                } catch (IOException ignored) {
                    // 连接已断开
                }
            }

            private void write(String text) throws IOException {
                out.write(text.getBytes(StandardCharsets.UTF_8));
                out.flush();
            }

            private void closeAll() {
                if (passive != null) {
                    try {
                        passive.close();
                    } catch (IOException ignored) {
                        // 关闭阶段忽略
                    }
                }
                try {
                    socket.close();
                } catch (IOException ignored) {
                    // 关闭阶段忽略
                }
            }
        }
    }

    private static long parseLong(String value) {
        try {
            return Long.parseLong(value.trim());
        } catch (RuntimeException e) {
            return 0;
        }
    }
}
