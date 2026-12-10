package cn.xjbpm.rule.plugin.rancher;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URLDecoder;
import java.util.Base64;
import java.util.TreeMap;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

public final class RancherMockServerTest {
    private static final Instant START = Instant.parse("2026-11-26T00:00:00Z");
    private static final List<String> SOURCE = buildSource();
    private static int passed;
    private static int failed;

    public static void main(String[] args) throws Exception {
        Path root = Files.createTempDirectory("rancher-mock-test");
        MockRancher server = new MockRancher();
        server.start();
        try {
            run(server, root);
        } finally {
            server.stop();
            deleteTree(root);
        }
        System.out.println();
        System.out.println("通过 " + passed + " 项，失败 " + failed + " 项");
        if (failed > 0) {
            System.exit(1);
        }
    }

    private static void run(MockRancher server, Path root) throws Exception {
        Path cache = root.resolve("cache");
        Path artifacts = root.resolve("artifacts");
        Files.createDirectories(artifacts);
        server.byteCap = 512 * 1024;
        QueryTool query = tool(server, cache, artifacts, 4 * 1024 * 1024);

        server.reset();
        Map<String, Object> quick = call(query, Map.of("action", "logs", "podNames", List.of("demo/app")));
        assertEq(0, server.acceptRejected.get(), "logs 未被 Rancher 代理以 406 拒绝");
        assertEq("application/json", server.lastAccept, "logs 使用 Rancher 代理接受的 Accept");
        assertEq(true, quick.get("partial"), "512KB 网关限制被标记为部分结果");
        assertEq(false, quick.get("apiVisibleComplete"), "触顶时不声称 API 可见范围完整");
        assertTrue(intOf(quick.get("totalLines")) < SOURCE.size() + 1, "快速拉取确实被 512KB 截断");

        server.byteCap = Integer.MAX_VALUE;
        Map<String, Object> fullQuick = call(query, Map.of("action", "logs", "podNames", List.of("demo/app")));
        String quickId = String.valueOf(fullQuick.get("logId"));
        assertEq(SOURCE.size() + 1, intOf(fullQuick.get("totalLines")), "流式快速拉取保留全部行");
        Path quickFile = cache.resolve(quickId + ".log");
        List<String> quickLines = Files.readAllLines(quickFile, StandardCharsets.UTF_8);
        assertEq(SOURCE, quickLines.subList(1, quickLines.size()), "流式落盘与模拟源逐行一致");
        assertEq(sha256(SOURCE), sha256(quickLines.subList(1, quickLines.size())), "流式落盘 SHA-256 与模拟源一致");

        Map<String, Object> collected = call(query, Map.of(
                "action", "log_collect", "podName", "demo/app",
                "startTime", START.toString(), "endTime", START.plusSeconds(180).toString()));
        assertEq(false, collected.get("continue"), "三分钟任务一次调用完成");
        assertEq("READY", collected.get("state"), "无缺口任务状态 READY");
        assertEq(true, collected.get("apiVisibleComplete"), "API 当前可见范围完整");
        assertEq(true, collected.get("sourceRotationUnknown"), "始终声明历史轮转未知");
        assertEq(SOURCE.size(), intOf(collected.get("totalLines")), "分片续采覆盖全部 3221 行");
        String jobId = String.valueOf(collected.get("jobId"));
        assertTrue(jobId.matches("[0-9a-f]{32}"), "jobId 为高熵 ID");
        assertTrue(Files.isRegularFile(cache.resolve("jobs").resolve(jobId).resolve("captured.idx")), "最终行索引已生成");
        assertTrue(Files.isRegularFile(cache.resolve("jobs").resolve(jobId).resolve("checkpoint.json")), "检查点已落库");

        Map<String, Object> page = call(query, Map.of(
                "action", "log_page", "logId", jobId, "startLine", 100, "lineCount", 145));
        assertEq(145, intOf(page.get("returned")), "请求 145 行返回 145 行");
        assertEq(244, intOf(page.get("endLine")), "log_page 行号连续推进");

        List<Map<String, Object>> allMatches = new ArrayList<>();
        int afterLine = 0;
        while (true) {
            Map<String, Object> search = call(query, Map.of(
                    "action", "log_search", "logId", jobId, "keyword", "ERROR",
                    "maxMatches", 5, "afterLine", afterLine, "contextLines", 0));
            assertEq(13, intOf(search.get("totalMatches")), "搜索完整统计 13 个命中");
            for (Object item : list(search.get("matches"))) {
                allMatches.add(map(item));
            }
            if (!Boolean.TRUE.equals(search.get("hasMore"))) {
                break;
            }
            afterLine = intOf(search.get("nextAfterLine"));
        }
        assertEq(13, allMatches.size(), "游标可遍历全部命中且不重复");
        assertEq(13, allMatches.stream().map(m -> m.get("line")).distinct().count(), "搜索游标无重复行");
        assertTrue(allMatches.stream().anyMatch(m -> intOf(m.get("totalChars")) > 4000), "搜索包含超长命中");
        assertTrue(allMatches.stream().anyMatch(m -> Boolean.TRUE.equals(m.get("truncated"))), "超长命中明确标记截断");

        Map<String, Object> longMatch = allMatches.stream()
                .filter(m -> intOf(m.get("totalChars")) > 4000).findFirst().orElseThrow();
        int longLine = intOf(longMatch.get("line"));
        String expectedLong = lineById(jobId, cache, longLine);
        StringBuilder reconstructed = new StringBuilder();
        int charOffset = 0;
        while (true) {
            Map<String, Object> slice = call(query, Map.of(
                    "action", "log_line", "logId", jobId, "lineNumber", longLine,
                    "charOffset", charOffset, "maxChars", 997));
            reconstructed.append(String.valueOf(slice.get("chars")));
            if (!Boolean.TRUE.equals(slice.get("hasMore"))) {
                break;
            }
            charOffset = intOf(slice.get("nextCharOffset"));
        }
        assertEq(expectedLong, reconstructed.toString(), "UTF-8 超长行按字符片段无损重组");

        Map<String, Object> exported = call(query, Map.of(
                "action", "log_export", "jobId", jobId, "keywords", List.of("ERROR"),
                "contextLines", 0, "fileName", "keylogs.txt"));
        assertEq(13, intOf(exported.get("matchedLines")), "导出覆盖全部关键命中");
        assertEq(13, intOf(exported.get("exportedLines")), "导出不截断超长行");
        Path exportFile = artifacts.resolve("keylogs.txt");
        String exportText = Files.readString(exportFile, StandardCharsets.UTF_8);
        assertContains(exportText, "apiVisibleComplete: true", "导出文件头包含覆盖率");
        for (String line : SOURCE) {
            if (line.contains("ERROR")) {
                assertContains(exportText, line, "导出包含完整关键日志原文");
            }
        }
        assertFalse(exportText.contains(cache.toString()), "导出不泄露缓存绝对路径");
        expectError("导出必须指定选择条件", () -> query.execute(Map.of("action", "log_export", "logId", jobId)), "至少提供");
        expectError("导出文件名拒绝路径穿越", () -> query.execute(Map.of(
                "action", "log_export", "logId", jobId, "all", true, "fileName", "../bad.txt")), "安全文件名");

        Path manifestPath = cache.resolve("jobs").resolve(jobId).resolve("manifest.json");
        String manifest = Files.readString(manifestPath, StandardCharsets.UTF_8);
        Files.writeString(manifestPath, manifest.replace("\"state\":\"READY\"", "\"state\":\"COLLECTING\""), StandardCharsets.UTF_8);
        server.uid = "uid-rebuilt";
        Map<String, Object> rebuilt = call(query, Map.of("action", "log_collect", "jobId", jobId));
        assertEq("FAILED", rebuilt.get("state"), "Pod 重建后终止任务");
        assertContains(String.valueOf(rebuilt.get("failure")), "身份已变化", "Pod 重建错误原因明确");
        server.uid = "uid-original";

        query.configure(config(server, cache, artifacts, 64 * 1024));
        Map<String, Object> limited = call(query, Map.of(
                "action", "log_collect", "podName", "demo/app",
                "startTime", START.toString(), "endTime", START.plusSeconds(60).toString()));
        assertEq("PARTIAL", limited.get("state"), "字节触顶形成部分结果");
        assertEq(false, limited.get("apiVisibleComplete"), "字节缺口不声称完整");
        assertContains(String.valueOf(limited.get("gaps")), "BYTE_LIMIT", "字节触顶记录明确缺口");

        query.configure(config(server, cache, artifacts, 4 * 1024 * 1024));
        server.dropAfter = 1024;
        Map<String, Object> dropped = call(query, Map.of(
                "action", "log_collect", "podName", "demo/app",
                "startTime", START.toString(), "endTime", START.plusSeconds(10).toString()));
        assertEq("PARTIAL", dropped.get("state"), "断流形成部分结果");
        assertContains(String.valueOf(dropped.get("gaps")), "INCOMPLETE_STREAM", "断流记录明确缺口");
        server.dropAfter = -1;

        server.reset();
        Map<String, Object> pulled = call(query, Map.of(
                "action", "file_pull", "podName", "demo/app", "container", "app",
                "path", "/var/log/app.log", "timeoutSeconds", "30"));
        assertEq(true, pulled.get("success"), "file_pull 流式拉取成功");
        assertEq(1, server.execRequests.get(), "file_pull 只建立一次 exec 连接");
        assertContains(String.valueOf(server.lastExecUri), "command=cat", "file_pull 使用只读 cat");
        assertEq(false, pulled.get("truncated"), "file_pull 不受 512KB exec 上限影响");
        String pullId = String.valueOf(pulled.get("logId"));
        assertEq(SOURCE.size(), intOf(pulled.get("totalLines")), "file_pull 行数完整");
        Path pullFile = cache.resolve(pullId + ".log");
        List<String> pullLines = Files.readAllLines(pullFile, StandardCharsets.UTF_8);
        assertEq(SOURCE, pullLines, "file_pull 原文逐行一致且无额外头行");
        assertEq(sha256(SOURCE), sha256(pullLines), "file_pull SHA-256 与模拟源一致");

        Map<String, Object> fullExport = call(query, Map.of(
                "action", "log_export", "logId", pullId, "all", true,
                "lineNumbers", false, "fileName", "order-all.txt"));
        assertEq(SOURCE.size(), intOf(fullExport.get("exportedLines")), "全量导出覆盖所有原始行");
        String allText = Files.readString(artifacts.resolve("order-all.txt"), StandardCharsets.UTF_8);
        assertTrue(allText.contains(String.join("\n", SOURCE)), "订单相关原始日志组装为单个 TXT");
        assertFalse(allText.contains(cache.toString()), "file_pull 导出不泄露缓存绝对路径");

        Map<String, Object> noExecConfig = config(server, cache, artifacts, 4 * 1024 * 1024);
        noExecConfig.put("allowExec", false);
        QueryTool noExec = new QueryTool();
        noExec.configure(noExecConfig);
        expectError("file_pull 默认禁用", () -> noExec.execute(Map.of(
                "action", "file_pull", "podName", "demo/app", "path", "/var/log/app.log")), "已禁用");

        runVolumeTest(server, root);
    }

    private static void runVolumeTest(MockRancher server, Path root) throws Exception {
        Path cache = root.resolve("volume-cache");
        Path artifacts = root.resolve("volume-artifacts");
        Files.createDirectories(cache);
        Files.createDirectories(artifacts);
        String logId = "a".repeat(32);
        Path logPath = cache.resolve(logId + ".log");
        byte[] chunk = "x".repeat(8192).getBytes(StandardCharsets.UTF_8);
        try (OutputStream output = Files.newOutputStream(logPath)) {
            for (int line = 0; line < 48; line++) {
                for (int written = 0; written < 1_000_000; written += chunk.length) {
                    output.write(chunk, 0, Math.min(chunk.length, 1_000_000 - written));
                }
                output.write('\n');
            }
        }
        String manifest = "{\"logId\":\"" + logId + "\",\"pod\":\"demo/app\",\"requestedRange\":{},"
                + "\"capturedFileComplete\":true,\"apiVisibleComplete\":true,\"partial\":false,"
                + "\"sourceRotationUnknown\":true,\"gaps\":[],\"deduplicated\":0}";
        Files.writeString(cache.resolve(logId + ".json"), manifest, StandardCharsets.UTF_8);
        QueryTool query = tool(server, cache, artifacts, 4 * 1024 * 1024);
        Map<String, Object> exported = call(query, Map.of(
                "action", "log_export", "logId", logId, "all", true, "fileName", "large.txt"));
        assertEq(2, intOf(exported.get("volumeCount")), "超过 45MB 自动分卷");
        for (Object item : list(exported.get("volumes"))) {
            Path volume = artifacts.resolve(String.valueOf(map(item).get("fileName")));
            assertTrue(Files.size(volume) <= 45L * 1024 * 1024, "每个分卷不超过 45MB");
        }
    }

    private static Map<String, Object> config(MockRancher server, Path cache, Path artifacts, int byteLimit) {
        Map<String, Object> config = new LinkedHashMap<>();
        config.put("serverUrl", server.baseUrl());
        config.put("token", "test-token");
        config.put("defaultProjectId", "local:p-test");
        config.put("requestTimeoutSeconds", 10);
        config.put("fetchLogLines", 20000);
        config.put("inlineLogLines", 20);
        config.put("logByteLimit", byteLimit);
        config.put("allowExec", true);
        config.put("__cacheDir", cache.toString());
        config.put("__artifactDir", artifacts.toString());
        return config;
    }

    private static QueryTool tool(MockRancher server, Path cache, Path artifacts, int byteLimit) {
        QueryTool query = new QueryTool();
        query.configure(config(server, cache, artifacts, byteLimit));
        return query;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> call(QueryTool query, Map<String, Object> args) throws Exception {
        return (Map<String, Object>) query.execute(args);
    }

    private static List<String> buildSource() {
        List<String> lines = new ArrayList<>();
        for (int i = 0; i < 3221; i++) {
            String timestamp = START.plusSeconds(i * 180L / 3220).toString();
            String filler = "业务追踪内容abcdefghijklmnopqrstuvwxyz0123456789".repeat(4);
            if (i == 100 || i == 600 || i == 1200 || i == 1800 || i == 2400 || i == 3000) {
                String level = i <= 1200 ? "ERROR" : "WARN";
                lines.add(timestamp + " " + level + " 超长异常订单=ORDER-" + i + " 中文内容"
                        + "异常堆栈".repeat(1300) + " END-" + i);
            } else {
                boolean error = i % 350 == 0;
                lines.add(timestamp + (error ? " ERROR" : " INFO") + " request=" + i + " " + filler);
            }
        }
        List<String> swapped = new ArrayList<>(lines);
        swap(swapped, 200, 3200);
        return List.copyOf(swapped);
    }

    private static void swap(List<String> values, int left, int right) {
        String temp = values.get(left);
        values.set(left, values.get(right));
        values.set(right, temp);
    }

    private static String lineById(String logId, Path cache, int lineNumber) throws IOException {
        List<String> lines = Files.readAllLines(cache.resolve("jobs").resolve(logId).resolve("captured.log"), StandardCharsets.UTF_8);
        return lines.get(lineNumber - 1);
    }

    private static String sha256(List<String> lines) throws Exception {
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        for (String line : lines) {
            digest.update((line + "\n").getBytes(StandardCharsets.UTF_8));
        }
        StringBuilder value = new StringBuilder();
        for (byte current : digest.digest()) {
            value.append(String.format("%02x", current & 0xff));
        }
        return value.toString();
    }

    private static final class MockRancher {
        private ServerSocket server;
        private volatile boolean running;
        private volatile int byteCap = Integer.MAX_VALUE;
        private volatile int dropAfter = -1;
        private volatile String uid = "uid-original";
        private volatile String lastAccept;
        private volatile String lastExecUri;
        private final AtomicInteger logRequests = new AtomicInteger();
        private final AtomicInteger acceptRejected = new AtomicInteger();
        private final AtomicInteger execRequests = new AtomicInteger();

        private void start() throws IOException {
            server = new ServerSocket(0, 50, InetAddress.getLoopbackAddress());
            running = true;
            Thread acceptor = new Thread(this::acceptLoop, "rancher-mock-acceptor");
            acceptor.setDaemon(true);
            acceptor.start();
        }

        private void stop() {
            running = false;
            if (server != null) {
                try {
                    server.close();
                } catch (IOException ignored) {
                }
            }
        }

        private String baseUrl() {
            return "http://127.0.0.1:" + server.getLocalPort();
        }

        private void reset() {
            logRequests.set(0);
            acceptRejected.set(0);
            execRequests.set(0);
            lastAccept = null;
            lastExecUri = null;
        }

        private void acceptLoop() {
            while (running) {
                try {
                    Socket socket = server.accept();
                    Thread worker = new Thread(() -> handleSocket(socket), "rancher-mock-worker");
                    worker.setDaemon(true);
                    worker.start();
                } catch (IOException e) {
                    if (running) {
                        e.printStackTrace();
                    }
                    return;
                }
            }
        }

        private void handleSocket(Socket socket) {
            try (socket;
                 BufferedReader reader = new BufferedReader(
                         new InputStreamReader(socket.getInputStream(), StandardCharsets.ISO_8859_1));
                 OutputStream output = socket.getOutputStream()) {
                socket.setSoTimeout(10_000);
                String requestLine = reader.readLine();
                if (requestLine == null) {
                    return;
                }
                String[] parts = requestLine.split(" ", 3);
                if (parts.length < 2) {
                    return;
                }
                Map<String, String> headers = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
                while (true) {
                    String line = reader.readLine();
                    if (line == null || line.isEmpty()) {
                        break;
                    }
                    int colon = line.indexOf(':');
                    if (colon > 0) {
                        headers.put(line.substring(0, colon).trim(), line.substring(colon + 1).trim());
                    }
                }
                String target = parts[1];
                int queryStart = target.indexOf('?');
                String path = queryStart < 0 ? target : target.substring(0, queryStart);
                String rawQuery = queryStart < 0 ? "" : target.substring(queryStart + 1);
                handle(path, rawQuery, headers, output);
            } catch (IOException e) {
                if (running) {
                    e.printStackTrace();
                }
            }
        }

        private void handle(String path, String rawQuery, Map<String, String> headers, OutputStream output)
                throws IOException {
            if (path.endsWith("/pods") && path.contains("/v3/project/")) {
                sendJson(output, "{\"data\":[{\"name\":\"app\",\"namespaceId\":\"demo\","
                        + "\"containers\":[{\"name\":\"app\"}]}]}", 200);
            } else if (path.equals("/k8s/clusters/local/api/v1/namespaces/demo/pods/app")) {
                sendJson(output, "{\"metadata\":{\"uid\":\"" + uid + "\","
                        + "\"creationTimestamp\":\"2026-11-25T00:00:00Z\"},"
                        + "\"status\":{\"containerStatuses\":[{\"name\":\"app\",\"restartCount\":0,"
                        + "\"containerID\":\"containerd://original\"}]}}", 200);
            } else if (path.endsWith("/log")) {
                sendLog(headers, rawQuery, output);
            } else if (path.endsWith("/exec")) {
                sendExec(headers, rawQuery, output);
            } else {
                sendJson(output, "{\"message\":\"not found\"}", 404);
            }
        }

        private void sendLog(Map<String, String> headers, String rawQuery, OutputStream output) throws IOException {
            logRequests.incrementAndGet();
            String accept = headers.get("Accept");
            lastAccept = accept;
            if (accept != null && accept.contains("text/plain")) {
                acceptRejected.incrementAndGet();
                sendJson(output, "{\"message\":\"only the following media types are accepted: "
                        + "application/json, application/yaml, application/vnd.kubernetes.protobuf\"}", 406);
                return;
            }
            Map<String, String> query = new LinkedHashMap<>();
            for (String pair : rawQuery.split("&")) {
                if (pair.isEmpty()) {
                    continue;
                }
                String[] parts = pair.split("=", 2);
                query.put(URLDecoder.decode(parts[0], StandardCharsets.UTF_8),
                        parts.length > 1 ? URLDecoder.decode(parts[1], StandardCharsets.UTF_8) : "");
            }
            Instant since = Instant.parse(query.getOrDefault("sinceTime", START.toString()));
            int tailLines = Integer.parseInt(query.getOrDefault("tailLines", "20000"));
            int limitBytes = Integer.parseInt(query.getOrDefault("limitBytes", String.valueOf(Integer.MAX_VALUE)));
            List<String> visible = new ArrayList<>();
            for (String line : SOURCE) {
                if (!Instant.parse(line.substring(0, line.indexOf(' '))).isBefore(since)) {
                    visible.add(line);
                }
            }
            if (visible.size() > tailLines) {
                visible = new ArrayList<>(visible.subList(visible.size() - tailLines, visible.size()));
            }
            byte[] body = String.join("\n", visible).concat(visible.isEmpty() ? "" : "\n").getBytes(StandardCharsets.UTF_8);
            int cap = Math.min(byteCap, limitBytes);
            boolean truncated = body.length > cap;
            byte[] sent = truncated ? java.util.Arrays.copyOf(body, cap) : body;
            if (dropAfter > 0) {
                sendHeader(output, 200, "OK", "text/plain; charset=utf-8", body.length + 1024L);
                output.write(sent, 0, Math.min(dropAfter, sent.length));
                output.flush();
                return;
            }
            sendHeader(output, 200, "OK", "text/plain; charset=utf-8", sent.length);
            output.write(sent);
            output.flush();
        }

        private void sendExec(Map<String, String> headers, String rawQuery, OutputStream output) throws IOException {
            execRequests.incrementAndGet();
            lastExecUri = rawQuery.isEmpty() ? "/exec" : "/exec?" + rawQuery;
            String key = headers.get("Sec-WebSocket-Key");
            String protocol = headers.get("Sec-WebSocket-Protocol");
            if (key == null || protocol == null || !protocol.contains("v4.channel.k8s.io")) {
                sendJson(output, "{\"message\":\"unsupported websocket handshake\"}", 400);
                return;
            }
            try {
                String handshake = "HTTP/1.1 101 Switching Protocols\r\n"
                        + "Upgrade: websocket\r\n"
                        + "Connection: Upgrade\r\n"
                        + "Sec-WebSocket-Accept: " + websocketAccept(key) + "\r\n"
                        + "Sec-WebSocket-Protocol: v4.channel.k8s.io\r\n\r\n";
                output.write(handshake.getBytes(StandardCharsets.US_ASCII));
                byte[] body = String.join("\n", SOURCE).concat("\n").getBytes(StandardCharsets.UTF_8);
                int offset = 0;
                while (offset < body.length) {
                    int length = Math.min(8191, body.length - offset);
                    byte[] frame = new byte[length + 1];
                    frame[0] = 1;
                    System.arraycopy(body, offset, frame, 1, length);
                    writeFrame(output, 0x2, frame);
                    offset += length;
                }
                byte[] status = "{\"status\":\"Success\"}".getBytes(StandardCharsets.UTF_8);
                byte[] statusFrame = new byte[status.length + 1];
                statusFrame[0] = 3;
                System.arraycopy(status, 0, statusFrame, 1, status.length);
                writeFrame(output, 0x2, statusFrame);
                writeFrame(output, 0x8, new byte[]{3, (byte) 0xe8});
                output.flush();
            } catch (Exception e) {
                throw new IOException("模拟 exec WebSocket 失败", e);
            }
        }

        private static String websocketAccept(String key) throws Exception {
            byte[] digest = MessageDigest.getInstance("SHA-1").digest(
                    (key + "258EAFA5-E914-47DA-95CA-C5AB0DC85B11").getBytes(StandardCharsets.US_ASCII));
            return Base64.getEncoder().encodeToString(digest);
        }

        private static void writeFrame(OutputStream output, int opcode, byte[] payload) throws IOException {
            output.write(opcode | 0x80);
            int length = payload.length;
            if (length <= 125) {
                output.write(length);
            } else if (length <= 65535) {
                output.write(126);
                output.write(length >>> 8);
                output.write(length);
            } else {
                output.write(127);
                for (int shift = 56; shift >= 0; shift -= 8) {
                    output.write(length >>> shift);
                }
            }
            output.write(payload);
            output.flush();
        }

        private static void sendJson(OutputStream output, String json, int status) throws IOException {
            byte[] body = json.getBytes(StandardCharsets.UTF_8);
            sendHeader(output, status, status == 200 ? "OK" : "ERROR", "application/json; charset=utf-8", body.length);
            output.write(body);
            output.flush();
        }

        private static void sendHeader(OutputStream output, int status, String reason, String contentType, long length)
                throws IOException {
            String header = "HTTP/1.1 " + status + " " + reason + "\r\n"
                    + "Content-Type: " + contentType + "\r\n"
                    + "Content-Length: " + length + "\r\n"
                    + "Connection: close\r\n\r\n";
            output.write(header.getBytes(StandardCharsets.US_ASCII));
            output.flush();
        }
    }

    private static void expectError(String name, Throwing action, String expected) throws Exception {
        try {
            action.run();
            fail(name, "未抛出异常");
        } catch (Exception e) {
            String message = e.getMessage() == null ? "" : e.getMessage();
            if (!message.contains(expected)) {
                fail(name, "错误信息未包含 " + expected + "，实际=" + message);
            } else {
                pass(name);
            }
        }
    }

    private interface Throwing {
        void run() throws Exception;
    }

    private static void assertEq(Object expected, Object actual, String name) {
        if (!String.valueOf(expected).equals(String.valueOf(actual))) {
            fail(name, "期望=" + expected + "，实际=" + actual);
        } else {
            pass(name);
        }
    }

    private static void assertTrue(boolean value, String name) {
        if (!value) {
            fail(name, "期望 true");
        } else {
            pass(name);
        }
    }

    private static void assertFalse(boolean value, String name) {
        assertTrue(!value, name);
    }

    private static void assertContains(String actual, String expected, String name) {
        if (!actual.contains(expected)) {
            fail(name, "未包含 " + expected + "，实际=" + actual);
        } else {
            pass(name);
        }
    }

    private static void pass(String name) {
        passed++;
        System.out.println("PASS " + name);
    }

    private static void fail(String name, String detail) {
        failed++;
        System.out.println("FAIL " + name + ": " + detail);
    }

    private static int intOf(Object value) {
        return ((Number) value).intValue();
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> map(Object value) {
        return (Map<String, Object>) value;
    }

    @SuppressWarnings("unchecked")
    private static List<Object> list(Object value) {
        return (List<Object>) value;
    }

    private static void deleteTree(Path root) throws IOException {
        if (root == null || !Files.exists(root)) {
            return;
        }
        try (var paths = Files.walk(root)) {
            for (Path path : paths.sorted(Comparator.reverseOrder()).toList()) {
                Files.deleteIfExists(path);
            }
        }
    }
}
