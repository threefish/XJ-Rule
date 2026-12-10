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

import cn.xjbpm.rule.plugin.api.PluginTool;

import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLParameters;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.SSLSocketFactory;
import javax.net.ssl.TrustManager;
import javax.net.ssl.X509TrustManager;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.security.SecureRandom;
import java.security.cert.X509Certificate;
import java.util.ArrayList;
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
 * FTP/FTPS 文件工具。
 * <p>
 * 直接实现 FTP 控制/数据通道（被动模式 EPSV/PASV，MLSD 优先、LIST 兼容），
 * 支持显式 FTPS（AUTH TLS）与隐式 FTPS（PROT P 加密数据通道）。
 * 下载的二进制文件写入宿主注入的 {@code __artifactDir}，由 PluginToolExecutor 登记为会话附件。
 */
public class FileTool implements PluginTool {

    private static final int MAX_INSTANCES = 10;
    private static final int CALL_BUDGET_SECONDS = 20;
    private static final int MAX_DELETE_PATHS = 20;
    private static final int MAX_MOVE_ITEMS = 50;
    private static final int MAX_PATH_LENGTH = 2048;
    private static final int MAX_REPLY_LINE = 8192;
    private static final int MAX_LIST_LINE = 8192;
    private static final int MAX_LIST_ENTRIES = 5000;

    private static final Pattern INSTANCE_NAME = Pattern.compile("^[A-Za-z0-9_-]{1,32}$");
    private static final Pattern EPSV_PORT = Pattern.compile("\\|\\|\\|(\\d+)\\|");
    private static final Pattern PASV_PORT =
            Pattern.compile("(\\d+)\\s*,\\s*(\\d+)\\s*,\\s*(\\d+)\\s*,\\s*(\\d+)\\s*,\\s*(\\d+)\\s*,\\s*(\\d+)");
    private static final Pattern UNIX_LIST =
            Pattern.compile("^([-dlbcps])[rwxsStT-]{9}.*$");
    private static final Pattern DOS_LIST =
            Pattern.compile("^(\\d{2}-\\d{2}-\\d{2})\\s+(\\d{1,2}:\\d{2})(AM|PM)?\\s+(<DIR>|\\d+)\\s+(.*)$",
                    Pattern.CASE_INSENSITIVE);

    private static final Set<String> TEXT_EXTENSIONS = Set.of(
            "txt", "log", "md", "json", "xml", "csv", "yml", "yaml", "ini", "conf", "properties",
            "html", "js", "ts", "java", "py", "sql", "sh", "css", "bat", "ps1", "toml");

    private Map<String, Instance> instances = Map.of();
    private String defaultInstance;
    private String configError;
    private String artifactDir;
    private int requestTimeoutSeconds = 10;
    private int maxGetBytes = 65536;
    private int maxPutBytes = 262144;
    private int maxDownloadBytes = 50 * 1024 * 1024;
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
        this.debug = false;
        this.secrets.clear();

        try {
            this.requestTimeoutSeconds = intValue(cfg.get("requestTimeoutSeconds"), 10, 3, 30, "requestTimeoutSeconds");
            this.maxGetBytes = intValue(cfg.get("maxGetBytes"), 65536, 1024, 1048576, "maxGetBytes");
            this.maxPutBytes = intValue(cfg.get("maxPutBytes"), 262144, 1024, 2097152, "maxPutBytes");
            this.maxDownloadBytes = intValue(cfg.get("maxDownloadBytes"), 50 * 1024 * 1024,
                    1024, 50 * 1024 * 1024, "maxDownloadBytes");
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
                String host = requiredText(row, "host", name);
                if (host.contains("://") || host.contains("/") || host.contains("?") || host.contains("#")
                        || host.contains(" ")) {
                    throw new IllegalArgumentException("实例 " + name + " 的 host 只能填主机名或 IP，不要带协议、路径或端口");
                }
                int port = intValue(row.get("port"), "implicit".equalsIgnoreCase(text(row.get("security"))) ? 990 : 21,
                        1, 65535, name + " 的 port");
                String security = text(row.get("security"));
                security = security == null ? "none" : security.toLowerCase(Locale.ROOT);
                if (!"none".equals(security) && !"explicit".equals(security) && !"implicit".equals(security)) {
                    throw new IllegalArgumentException("实例 " + name + " 的 security 只能是 none/explicit/implicit：" + security);
                }
                String username = text(row.get("username"));
                String password = username == null ? null : rawText(row.get("password"));
                if (password != null && !password.isEmpty()) {
                    secrets.add(password);
                }
                String basePath = normalizePath(rawText(row.get("basePath")), true);
                Charset charset = parseCharset(text(row.get("charset")), name);
                boolean allowWrite = boolValue(row.get("allowWrite"), false);
                boolean insecure = boolValue(row.get("insecureSkipTlsVerify"), false);
                parsed.put(name, new Instance(name, host, port, security, username, password,
                        basePath, charset, allowWrite, insecure));
            }

            String def = text(cfg.get("defaultInstance"));
            if (def != null && !parsed.containsKey(def)) {
                throw new IllegalArgumentException("defaultInstance=" + def + " 不在 instances 中");
            }
            this.instances = Collections.unmodifiableMap(parsed);
            this.defaultInstance = def;
        } catch (RuntimeException e) {
            this.configError = "FTP 插件配置有误：" + safeMessage(e);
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
        Instance in = resolveInstance(a);
        preValidate(action, a);
        boolean dryRunWrite = isWrite(action) && boolArg(a, "dryRun", false);
        if (isWrite(action) && !dryRunWrite) {
            requireWrite(in, a);
        }
        Deadline deadline = new Deadline(CALL_BUDGET_SECONDS);
        try {
            return switch (action) {
                case "list" -> withSession(in, deadline, session -> list(session, in, a));
                case "stat" -> withSession(in, deadline, session -> stat(session, in, a));
                case "get" -> withSession(in, deadline, session -> getResource(session, in, a));
                case "put" -> withSession(in, deadline, session -> put(session, in, a));
                case "mkdir" -> withSession(in, deadline, session -> mkdir(session, in, a));
                case "move" -> move(in, a, deadline);
                case "delete" -> delete(in, a, deadline);
                default -> throw new IllegalArgumentException("不支持的 action：" + action);
            };
        } catch (ApiException | IllegalArgumentException | IllegalStateException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalStateException(safeMessage(e));
        }
    }

    // ---------------------------------------------------------------- actions

    private Map<String, Object> list(Session session, Instance in, Map<String, Object> args) {
        String path = normalizePath(rawText(args.get("path")), true);
        int offset = intArg(args, "offset", 0, 0, Integer.MAX_VALUE);
        int maxEntries = intArg(args, "maxEntries", 100, 1, 500);
        boolean detail = boolArg(args, "detail", false);
        String remote = resolvePath(in, path);
        List<Entry> entries = new ArrayList<>(session.list(remote));
        entries.sort((left, right) -> left.name.compareTo(right.name));
        int total = entries.size();
        int from = Math.min(offset, total);
        int to = Math.min(from + maxEntries, total);
        List<Map<String, Object>> items = new ArrayList<>(to - from);
        for (int i = from; i < to; i++) {
            Entry entry = entries.get(i);
            Map<String, Object> item = new LinkedHashMap<>();
            if (detail) {
                item.put("path", path.isEmpty() ? entry.name : path + "/" + entry.name);
            }
            item.put("name", entry.name);
            item.put("isDirectory", entry.directory);
            if (!entry.directory && entry.size >= 0) {
                item.put("size", entry.size);
            }
            if (entry.modify != null && !entry.modify.isBlank()) {
                item.put("lastModified", formatModify(entry.modify));
            }
            items.add(item);
        }
        Map<String, Object> out = result();
        out.put("instance", in.name);
        out.put("path", path);
        out.put("total", total);
        out.put("offset", from);
        out.put("count", items.size());
        out.put("entries", items);
        out.put("hasMore", to < total);
        if (to < total) {
            out.put("nextOffset", to);
            out.put("note", "还有 " + (total - to) + " 条未返回；继续读取请传 offset=" + to);
        }
        return out;
    }

    private Map<String, Object> stat(Session session, Instance in, Map<String, Object> args) {
        String path = normalizePath(rawText(args.get("path")), true);
        String remote = resolvePath(in, path);
        Entry entry = session.stat(remote);
        Map<String, Object> out = result();
        out.put("instance", in.name);
        out.put("path", path);
        out.put("name", path.isEmpty() ? "/" : fileNameOf(path));
        out.put("isDirectory", entry.directory);
        if (!entry.directory && entry.size >= 0) {
            out.put("size", entry.size);
        }
        if (entry.modify != null && !entry.modify.isBlank()) {
            out.put("lastModified", formatModify(entry.modify));
        }
        return out;
    }

    private Map<String, Object> getResource(Session session, Instance in, Map<String, Object> args) throws Exception {
        String path = requirePath(args);
        int offset = intArg(args, "offset", 0, 0, Integer.MAX_VALUE);
        int length = intArg(args, "length", maxGetBytes, 1, maxGetBytes);
        boolean forceText = boolArg(args, "asText", false);
        boolean attach = boolArg(args, "attach", false);

        String remote = resolvePath(in, path);
        Entry meta = session.stat(remote);
        if (meta.directory) {
            throw new IllegalArgumentException("目标是目录：" + path + "，请用 list 查看内容");
        }
        long totalSize = meta.size;
        boolean asText = forceText || looksText(path);

        if (!asText || attach) {
            return download(session, in, path, remote, meta);
        }
        if (totalSize >= 0 && offset > totalSize) {
            throw new IllegalArgumentException("offset=" + offset + " 超出文件大小 " + totalSize);
        }
        if (totalSize >= 0 && offset == totalSize) {
            Map<String, Object> out = textBase(in, path, totalSize);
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
        byte[] data = session.retrieve(remote, offset, (int) Math.min(Integer.MAX_VALUE, want + 1));
        boolean hasMore = data.length > want;
        if (hasMore) {
            data = java.util.Arrays.copyOf(data, (int) want);
        }
        String decoded = new String(data, StandardCharsets.UTF_8);
        if (!decoded.isEmpty() && decoded.charAt(0) == '\uFEFF') {
            decoded = decoded.substring(1);
        }
        boolean truncated = totalSize >= 0 ? offset + data.length < totalSize : hasMore;
        Map<String, Object> out = textBase(in, path, totalSize);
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

    private Map<String, Object> download(Session session, Instance in, String path, String remote,
                                         Entry meta) throws Exception {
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
        boolean ok = false;
        try {
            session.retrieveTo(remote, target, maxDownloadBytes);
            ok = true;
        } finally {
            if (!ok) {
                try {
                    Files.deleteIfExists(target);
                } catch (IOException ignored) {
                    // 清理失败不影响错误返回
                }
            }
        }
        String mime = mimeOf(fileName);
        Map<String, Object> out = result();
        out.put("instance", in.name);
        out.put("path", path);
        out.put("fileName", target.getFileName().toString());
        out.put("mimeType", mime);
        out.put("size", Files.size(target));
        out.put("downloaded", true);
        out.put("note", "文件已写入插件产出目录，平台会自动登记为会话附件（单文件上限 50MB）");
        return out;
    }

    private Map<String, Object> put(Session session, Instance in, Map<String, Object> args) {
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
        session.store(resolvePath(in, path), body);
        Map<String, Object> out = result();
        out.put("instance", in.name);
        out.put("path", path);
        out.put("bytes", body.length);
        return out;
    }

    private Map<String, Object> mkdir(Session session, Instance in, Map<String, Object> args) {
        String path = requirePath(args);
        String remote = resolvePath(in, path);
        Reply reply = session.command("MKD " + remote);
        if (reply.code != 257 && reply.code != 250) {
            if (reply.code == 550) {
                throw new ApiException(550, redact("创建目录失败：" + path
                        + "（父目录不存在、同名文件已存在或没有权限）"));
            }
            throw session.apiError("创建目录", remote, reply);
        }
        Map<String, Object> out = result();
        out.put("instance", in.name);
        out.put("path", path);
        out.put("created", true);
        return out;
    }

    private Map<String, Object> move(Instance in, Map<String, Object> args, Deadline deadline) {
        List<MoveItem> items = moveItems(args);
        boolean dryRun = boolArg(args, "dryRun", false);
        Map<String, Object> out = result();
        out.put("instance", in.name);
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
            out.put("note", "仅校验并预览映射，未连接服务器；确认后传 dryRun=false 且 confirm=true 执行");
            return out;
        }
        try (Session session = open(in, deadline)) {
            int succeeded = 0;
            int failed = 0;
            for (MoveItem item : items) {
                Map<String, Object> row = new LinkedHashMap<>();
                row.put("path", item.path);
                row.put("destPath", item.destPath);
                String remote = resolvePath(in, item.path);
                String destRemote = resolvePath(in, item.destPath);
                try {
                    if (!item.overwrite && session.exists(destRemote)) {
                        row.put("status", 550);
                        row.put("error", "目标已存在：" + item.destPath + "；如需覆盖请传 overwrite=true");
                        failed++;
                        rows.add(row);
                        continue;
                    }
                    Reply from = session.command("RNFR " + remote);
                    if (from.code != 350) {
                        ApiException error = session.apiError("移动文件（RNFR）", remote, from);
                        row.put("status", error.status);
                        row.put("error", error.getMessage());
                        failed++;
                        rows.add(row);
                        continue;
                    }
                    Reply to = session.command("RNTO " + destRemote);
                    if (to.code != 250 && to.code != 257) {
                        ApiException error = session.apiError("移动文件（RNTO）", destRemote, to);
                        row.put("status", error.status);
                        row.put("error", error.getMessage());
                        failed++;
                        rows.add(row);
                        continue;
                    }
                    row.put("status", to.code);
                    succeeded++;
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
    }

    private Map<String, Object> delete(Instance in, Map<String, Object> args, Deadline deadline) {
        List<String> paths = deletePaths(args);
        boolean dryRun = boolArg(args, "dryRun", false);
        Map<String, Object> out = result();
        out.put("instance", in.name);
        out.put("dryRun", dryRun);
        out.put("planned", paths);
        if (dryRun) {
            out.put("note", "仅列出将删除的路径，未连接服务器；确认后传 dryRun=false 且 confirm=true 执行");
            return out;
        }
        try (Session session = open(in, deadline)) {
            List<String> deleted = new ArrayList<>();
            List<Map<String, Object>> failed = new ArrayList<>();
            for (String path : paths) {
                String remote = resolvePath(in, path);
                Reply reply;
                try {
                    reply = session.command("DELE " + remote);
                } catch (ApiException e) {
                    Map<String, Object> failure = new LinkedHashMap<>();
                    failure.put("path", path);
                    failure.put("status", e.status);
                    failure.put("error", e.getMessage());
                    failed.add(failure);
                    continue;
                }
                if (reply.code == 250 || reply.code == 257) {
                    deleted.add(path);
                } else {
                    Map<String, Object> failure = new LinkedHashMap<>();
                    failure.put("path", path);
                    failure.put("status", reply.code);
                    failure.put("error", reply.code == 550
                            ? "文件不存在、没有权限，或目标是目录（本工具只删除文件）"
                            : session.apiError("删除", remote, reply).getMessage());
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
    }

    // ---------------------------------------------------------------- helpers

    private Session open(Instance in, Deadline deadline) {
        return new Session(in, deadline);
    }

    private interface Action<T> {
        T run(Session session) throws Exception;
    }

    private <T> T withSession(Instance in, Deadline deadline, Action<T> action) throws Exception {
        try (Session session = open(in, deadline)) {
            return action.run(session);
        }
    }

    private void requireWrite(Instance in, Map<String, Object> args) {
        if (!in.allowWrite) {
            throw new IllegalStateException("实例 " + in.name + " 未开启写入（allowWrite=false），已拒绝，未连接服务器");
        }
        if (!boolArg(args, "confirm", false)) {
            throw new IllegalArgumentException("写操作需要 confirm=true：请先向用户展示路径与将执行的内容并取得明确同意");
        }
    }

    private boolean isWrite(String action) {
        return "put".equals(action) || "mkdir".equals(action)
                || "move".equals(action) || "delete".equals(action);
    }

    /** 参数校验先于网络连接：非法路径 / 超限内容不会触碰服务器。 */
    private void preValidate(String action, Map<String, Object> a) {
        switch (action) {
            case "list", "stat" -> normalizePath(rawText(a.get("path")), true);
            case "get", "mkdir" -> requirePath(a);
            case "put" -> {
                requirePath(a);
                Object rawContent = a.get("content");
                if (!(rawContent instanceof String content)) {
                    throw new IllegalArgumentException("put 需要 content（UTF-8 文本）");
                }
                int bytes = content.getBytes(StandardCharsets.UTF_8).length;
                if (bytes > maxPutBytes) {
                    throw new IllegalArgumentException("content 为 " + bytes + " 字节，超过上限 " + maxPutBytes
                            + " 字节（可在插件配置中调整 maxPutBytes）");
                }
            }
            case "move" -> moveItems(a);
            case "delete" -> deletePaths(a);
            default -> {
                // 未知 action 在 execute 中报错
            }
        }
    }

    /**
     * 解析 move 参数：单条用 path/destPath，批量用 items。整批先做结构校验，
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
            items.add(new MoveItem(path, destPath, boolArg(args, "overwrite", false)));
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
        if (path.isEmpty()) {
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
                if (!path.isEmpty()) {
                    paths.add(path);
                }
            }
        } else {
            String path = normalizePath(rawText(args.get("path")), true);
            if (!path.isEmpty()) {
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
     * 用户输入路径 → 相对实例 basePath 的路径；统一用 /，拒绝 .. 与控制字符，折叠多余斜杠。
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

    /** basePath + path → 服务器绝对路径（以 / 开头）；根目录为 "/"。 */
    private String resolvePath(Instance in, String path) {
        String base = in.basePath == null ? "" : in.basePath;
        String relative = path == null ? "" : path;
        String combined = base.isEmpty() ? relative : (relative.isEmpty() ? base : base + "/" + relative);
        return "/" + combined;
    }

    private static boolean samePath(String left, String right) {
        return stripSlashes(left == null ? "" : left).equals(stripSlashes(right == null ? "" : right));
    }

    private Map<String, Object> textBase(Instance in, String path, long totalSize) {
        Map<String, Object> out = result();
        out.put("instance", in.name);
        out.put("path", path);
        out.put("totalSize", totalSize);
        return out;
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
            System.err.println("[ftp] " + redact(message));
        }
    }

    private Charset parseCharset(String name, String instance) {
        String value = name == null ? "UTF-8" : name;
        try {
            return Charset.forName(value);
        } catch (RuntimeException e) {
            throw new IllegalArgumentException("实例 " + instance + " 的 charset 不合法：" + value
                    + "（常用 UTF-8 / GBK / GB18030）");
        }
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

    private static boolean looksText(String path) {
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

    private static String formatModify(String fact) {
        String value = fact == null ? "" : fact.trim();
        if (value.length() == 14 && value.chars().allMatch(Character::isDigit)) {
            return value.substring(0, 4) + "-" + value.substring(4, 6) + "-" + value.substring(6, 8)
                    + " " + value.substring(8, 10) + ":" + value.substring(10, 12) + ":" + value.substring(12, 14);
        }
        return value;
    }

    private static byte[] readUpTo(InputStream input, long limit) throws IOException {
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

    private static String readLine(InputStream input, int max, Charset charset) throws IOException {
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
            if (buffer.size() > max) {
                throw new IOException("FTP 响应行超过 " + max + " 字节");
            }
        }
        if (!any && b == -1) {
            throw new IOException("FTP 控制连接已断开");
        }
        return buffer.toString(charset);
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
        return raw == null ? null : String.valueOf(raw);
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

    // ---------------------------------------------------------------- nested

    /**
     * @param basePath 实例默认目录（相对登录根目录），可为空
     */
    private record Instance(String name, String host, int port, String security,
                            String username, String password, String basePath,
                            Charset charset, boolean allowWrite, boolean insecure) {
    }

    private record Entry(String name, boolean directory, long size, String modify) {
    }

    private record MoveItem(String path, String destPath, boolean overwrite) {
    }

    private record Reply(int code, String text) {
        String firstLine() {
            int index = text.indexOf('\n');
            return index < 0 ? text : text.substring(0, index);
        }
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

    /**
     * 一次调用一个会话：连接 →（TLS）→ 登录 → 命令/数据传输 → QUIT。
     */
    private final class Session implements AutoCloseable {
        private final Instance in;
        private final Deadline deadline;
        private final SSLSocketFactory sslFactory;
        private Socket control;
        private InputStream input;
        private OutputStream output;
        private boolean protectedData;
        private boolean closed;

        Session(Instance in, Deadline deadline) {
            this.in = in;
            this.deadline = deadline;
            this.sslFactory = in.insecure ? trustAllFactory() : null;
            try {
                connect();
            } catch (ApiException e) {
                closeQuietly(control);
                throw e;
            } catch (javax.net.ssl.SSLException e) {
                closeQuietly(control);
                throw new ApiException(0, redact("TLS 握手失败（" + in.host + ":" + in.port
                        + "）：确认服务器证书有效；自签名证书可在实例上开启 insecureSkipTlsVerify"));
            } catch (Exception e) {
                closeQuietly(control);
                throw new ApiException(0, redact("连接 FTP 服务器 " + in.host + ":" + in.port + " 失败："
                        + safeMessage(e)));
            }
        }

        private void connect() throws Exception {
            Socket raw = new Socket();
            raw.connect(new InetSocketAddress(in.host, in.port), timeoutMillis());
            raw.setSoTimeout(timeoutMillis());
            control = raw;
            input = raw.getInputStream();
            output = raw.getOutputStream();

            if ("implicit".equals(in.security)) {
                control = upgradeTls(control);
            }

            Reply greeting = readReply();
            if (greeting.code == 120) {
                greeting = readReply();
            }
            require("连接", "/", greeting, 220);

            if ("explicit".equals(in.security)) {
                Reply auth = command("AUTH TLS");
                if (auth.code != 234) {
                    throw apiError("AUTH TLS", "/", auth);
                }
                control = upgradeTls(control);
            }

            if (!"none".equals(in.security)) {
                require("PBSZ", "/", command("PBSZ 0"), 200);
                require("PROT P", "/", command("PROT P"), 200);
                protectedData = true;
            }

            if (StandardCharsets.UTF_8.equals(in.charset)) {
                command("OPTS UTF8 ON"); // 部分服务器不支持，忽略应答
            }

            login();

            Reply type = command("TYPE I");
            if (type.code != 200) {
                throw apiError("设置二进制传输模式", "/", type);
            }
        }

        private void login() {
            String user = in.username == null ? "anonymous" : in.username;
            String password = in.username == null ? "anonymous@" : (in.password == null ? "" : in.password);
            Reply userReply = command("USER " + user);
            if (userReply.code == 230) {
                return;
            }
            if (userReply.code != 331 && userReply.code != 332) {
                throw apiError("登录（USER）", "/", userReply);
            }
            Reply passReply = command("PASS " + password);
            if (passReply.code != 230 && passReply.code != 202) {
                throw new ApiException(passReply.code, redact("登录失败：用户名或密码错误"
                        + ("none".equals(in.security) ? "；若服务器要求 FTPS，请把加密方式改为 explicit/implicit" : "")));
            }
        }

        private Socket upgradeTls(Socket raw) throws Exception {
            SSLSocket ssl = wrapTls(raw, in.port, true);
            input = ssl.getInputStream();
            output = ssl.getOutputStream();
            return ssl;
        }

        /** 数据通道必须延迟握手：服务器要收到传输命令后才会 accept 并握手。 */
        private SSLSocket wrapTls(Socket raw, int peerPort, boolean handshakeNow) throws Exception {
            SSLSocketFactory factory = sslFactory != null ? sslFactory : (SSLSocketFactory) SSLSocketFactory.getDefault();
            SSLSocket ssl = (SSLSocket) factory.createSocket(raw, in.host, peerPort, true);
            ssl.setUseClientMode(true);
            SSLParameters parameters = ssl.getSSLParameters();
            if (!in.insecure) {
                parameters.setEndpointIdentificationAlgorithm("HTTPS");
            }
            ssl.setSSLParameters(parameters);
            ssl.setSoTimeout(timeoutMillis());
            if (handshakeNow) {
                ssl.startHandshake();
            }
            return ssl;
        }

        private SSLSocketFactory trustAllFactory() {
            try {
                SSLContext context = SSLContext.getInstance("TLS");
                context.init(null, new TrustManager[]{new TrustAllManager()}, new SecureRandom());
                return context.getSocketFactory();
            } catch (Exception e) {
                throw new IllegalStateException("初始化跳过 TLS 校验失败：" + e.getMessage(), e);
            }
        }

        Reply command(String line) {
            writeLine(line);
            log("> " + mask(line));
            return readReply();
        }

        private void writeLine(String line) {
            try {
                output.write((line + "\r\n").getBytes(in.charset));
                output.flush();
            } catch (IOException e) {
                throw new ApiException(0, redact("FTP 命令发送失败：" + safeMessage(e)));
            }
        }

        private Reply readReply() {
            setTimeout();
            try {
                String first = readLine(input, MAX_REPLY_LINE, in.charset);
                int code;
                try {
                    code = Integer.parseInt(first.substring(0, 3));
                } catch (RuntimeException e) {
                    throw new ApiException(0, redact("FTP 响应格式异常：" + abbreviate(first, 120)));
                }
                List<String> lines = new ArrayList<>();
                lines.add(first);
                if (first.length() >= 4 && first.charAt(3) == '-') {
                    String end = first.substring(0, 3) + " ";
                    while (true) {
                        String next = readLine(input, MAX_REPLY_LINE, in.charset);
                        lines.add(next);
                        if (next.startsWith(end)) {
                            break;
                        }
                        if (lines.size() > 200) {
                            throw new ApiException(0, "FTP 多行响应过长");
                        }
                    }
                }
                Reply reply = new Reply(code, String.join("\n", lines));
                log("< " + abbreviate(reply.text, 300));
                return reply;
            } catch (IOException e) {
                throw new ApiException(0, redact("FTP 响应读取失败：" + safeMessage(e)));
            }
        }

        private void require(String action, String path, Reply reply, int code) {
            if (reply.code != code) {
                throw apiError(action, path, reply);
            }
        }

        private int timeoutMillis() {
            long value = Math.min(requestTimeoutSeconds * 1000L, deadline.remainingMillis());
            return (int) Math.max(1000L, value);
        }

        private void setTimeout() {
            try {
                control.setSoTimeout(timeoutMillis());
            } catch (Exception ignored) {
                // 套接字已关闭时保持原状
            }
        }

        private Socket passiveData() {
            int port;
            Reply epsv = command("EPSV");
            if (epsv.code == 229) {
                Matcher matcher = EPSV_PORT.matcher(epsv.text);
                if (!matcher.find()) {
                    throw new ApiException(0, "无法解析 EPSV 应答：" + abbreviate(epsv.firstLine(), 120));
                }
                port = Integer.parseInt(matcher.group(1));
            } else {
                Reply pasv = command("PASV");
                if (pasv.code != 227) {
                    throw apiError("进入被动模式", "/", pasv);
                }
                Matcher matcher = PASV_PORT.matcher(pasv.text);
                if (!matcher.find()) {
                    throw new ApiException(0, "无法解析 PASV 应答：" + abbreviate(pasv.firstLine(), 120));
                }
                port = Integer.parseInt(matcher.group(5)) * 256 + Integer.parseInt(matcher.group(6));
            }
            if (port < 1 || port > 65535) {
                throw new ApiException(0, "服务器返回了非法的数据端口：" + port);
            }
            Socket data = new Socket();
            try {
                // 只连接控制连接的对端地址，忽略服务器在 PASV 中通告的 IP（防 FTP bounce）
                data.connect(new InetSocketAddress(control.getInetAddress(), port), timeoutMillis());
                data.setSoTimeout(timeoutMillis());
                if (protectedData) {
                    return wrapTls(data, port, false);
                }
                return data;
            } catch (ApiException e) {
                closeQuietly(data);
                throw e;
            } catch (javax.net.ssl.SSLException e) {
                closeQuietly(data);
                throw new ApiException(0, redact("数据通道 TLS 握手失败（被动端口 " + port
                        + "）：确认服务器证书有效；自签名证书可在实例上开启 insecureSkipTlsVerify"));
            } catch (Exception e) {
                closeQuietly(data);
                throw new ApiException(0, redact("无法建立 FTP 数据连接（被动端口 " + port
                        + "）：请检查防火墙/安全组是否放行服务器被动端口范围"));
            }
        }

        List<Entry> list(String remote) {
            Reply start;
            Socket data = passiveData();
            start = command("MLSD " + remote);
            if (start.code == 150 || start.code == 125) {
                List<Entry> entries = readListing(data, true);
                closeQuietly(data);
                Reply done = readReply();
                if (done.code >= 400 && done.code != 426) {
                    throw apiError("列出目录", remote, done);
                }
                return entries;
            }
            closeQuietly(data);
            if (start.code != 500 && start.code != 502 && start.code != 504 && start.code != 550) {
                throw apiError("列出目录", remote, start);
            }

            data = passiveData();
            start = command("LIST " + remote);
            if (start.code != 150 && start.code != 125) {
                closeQuietly(data);
                throw apiError("列出目录", remote, start);
            }
            List<Entry> entries = readListing(data, false);
            closeQuietly(data);
            Reply done = readReply();
            if (done.code >= 400 && done.code != 426) {
                throw apiError("列出目录", remote, done);
            }
            return entries;
        }

        private List<Entry> readListing(Socket data, boolean mlsd) {
            List<Entry> entries = new ArrayList<>();
            try (InputStream stream = data.getInputStream()) {
                while (entries.size() < MAX_LIST_ENTRIES) {
                    String line;
                    try {
                        line = readLine(stream, MAX_LIST_LINE, in.charset);
                    } catch (IOException e) {
                        break; // 数据连接正常结束
                    }
                    Entry entry = mlsd ? parseMlsd(line) : parseListLine(line);
                    if (entry != null) {
                        entries.add(entry);
                    }
                }
            } catch (IOException e) {
                throw new ApiException(0, redact("读取目录列表失败：" + safeMessage(e)));
            }
            return entries;
        }

        Entry stat(String remote) {
            Reply reply = command("MLST " + remote);
            if (reply.code == 250) {
                Entry entry = parseMlst(reply.text);
                if (entry != null) {
                    return entry;
                }
            } else if (reply.code != 500 && reply.code != 502 && reply.code != 504 && reply.code != 550) {
                throw apiError("读取元数据", remote, reply);
            }

            Reply size = command("SIZE " + remote);
            if (size.code == 213) {
                long value = parseLong(size.firstLine().replaceFirst("^\\d{3}\\s*", ""), -1L);
                String modify = mdtm(remote);
                return new Entry(fileNameOf(remote), false, value, modify);
            }
            Reply cwd = command("CWD " + remote);
            if (cwd.code == 250) {
                command("CDUP");
                return new Entry(fileNameOf(remote), true, -1, mdtm(remote));
            }
            throw new ApiException(550, redact("资源不存在或没有权限：" + remote));
        }

        private String mdtm(String remote) {
            Reply reply = command("MDTM " + remote);
            if (reply.code == 213) {
                return reply.firstLine().replaceFirst("^\\d{3}\\s*", "").trim();
            }
            return null;
        }

        boolean exists(String remote) {
            Reply reply = command("MLST " + remote);
            if (reply.code == 250) {
                return true;
            }
            if (reply.code == 550) {
                return false;
            }
            Reply size = command("SIZE " + remote);
            if (size.code == 213) {
                return true;
            }
            if (size.code != 550) {
                return true;
            }
            Reply cwd = command("CWD " + remote);
            if (cwd.code == 250) {
                command("CDUP");
                return true;
            }
            return false;
        }

        byte[] retrieve(String remote, long offset, int limit) {
            Socket data = null;
            byte[] buffer;
            try {
                if (offset > 0) {
                    Reply rest = command("REST " + offset);
                    if (rest.code != 350) {
                        throw new ApiException(0, "服务器不支持从指定偏移读取（REST 应答 " + rest.code
                                + "）：请用 offset=0 分段读取，或传 attach=true 下载完整文件");
                    }
                }
                data = passiveData();
                Reply start = command("RETR " + remote);
                if (start.code != 150 && start.code != 125) {
                    throw apiError("读取文件", remote, start);
                }
                buffer = readUpTo(data.getInputStream(), limit);
            } catch (IOException e) {
                throw new ApiException(0, redact("读取文件失败（" + remote + "）：" + safeMessage(e)));
            } finally {
                closeQuietly(data);
            }
            Reply done = readReply();
            if (done.code >= 400 && done.code != 426 && done.code != 451) {
                throw apiError("读取文件", remote, done);
            }
            return buffer;
        }

        void retrieveTo(String remote, Path target, long limit) {
            Socket data = null;
            try {
                data = passiveData();
                Reply start = command("RETR " + remote);
                if (start.code != 150 && start.code != 125) {
                    throw apiError("下载文件", remote, start);
                }
                try (InputStream stream = data.getInputStream();
                     OutputStream out = Files.newOutputStream(target, StandardOpenOption.CREATE_NEW)) {
                    byte[] chunk = new byte[8192];
                    int read;
                    long total = 0;
                    while ((read = stream.read(chunk)) != -1) {
                        total += read;
                        if (total > limit) {
                            throw new ApiException(0, "文件超过下载上限 " + limit
                                    + " 字节（可在插件配置中调整 maxDownloadBytes）");
                        }
                        out.write(chunk, 0, read);
                    }
                }
            } catch (IOException e) {
                throw new ApiException(0, redact("下载文件失败（" + remote + "）：" + safeMessage(e)));
            } finally {
                closeQuietly(data);
            }
            Reply done = readReply();
            if (done.code >= 400 && done.code != 426 && done.code != 451) {
                throw apiError("下载文件", remote, done);
            }
        }

        void store(String remote, byte[] body) {
            Socket data = null;
            try {
                data = passiveData();
                Reply start = command("STOR " + remote);
                if (start.code != 150 && start.code != 125) {
                    throw apiError("上传文件", remote, start);
                }
                try (OutputStream out = data.getOutputStream()) {
                    out.write(body);
                    out.flush();
                }
            } catch (IOException e) {
                throw new ApiException(0, redact("上传文件失败（" + remote + "）：" + safeMessage(e)));
            } finally {
                closeQuietly(data);
            }
            Reply done = readReply();
            if (done.code != 226 && done.code != 250) {
                throw apiError("上传文件", remote, done);
            }
        }

        ApiException apiError(String action, String path, Reply reply) {
            String hint = switch (reply.code) {
                case 421 -> "服务器连接数已满或主动断开，请稍后重试";
                case 425 -> "无法建立数据连接：请检查服务器被动模式端口范围是否被防火墙/安全组放行";
                case 426 -> "数据连接中断，传输未完成";
                case 430, 530, 532 -> "认证失败：检查用户名与密码"
                        + ("none".equals(in.security) ? "；若服务器要求 FTPS 请把加密方式改为 explicit/implicit" : "");
                case 450 -> "服务器暂时无法处理（文件被占用或正在传输），请稍后重试";
                case 451 -> "服务器本地处理错误，请稍后重试";
                case 452 -> "服务器存储不足";
                case 500, 502, 504 -> "服务器不支持或无法执行该操作";
                case 550 -> "资源不存在或没有权限：" + path;
                case 552 -> "超过服务器存储配额";
                case 553 -> "文件名不被服务器接受（可能含非法字符或权限不足）";
                default -> "FTP 操作失败";
            };
            StringBuilder sb = new StringBuilder(action).append("失败：").append(hint);
            String serverText = abbreviate(reply.firstLine().replaceFirst("^\\d{3}[- ]?", ""), 200);
            if (!serverText.isBlank() && !serverText.equalsIgnoreCase(hint)) {
                sb.append("；服务器说明：").append(serverText);
            }
            return new ApiException(reply.code, redact(sb.toString()));
        }

        private String mask(String line) {
            if (line.regionMatches(true, 0, "PASS ", 0, 5)) {
                return "PASS ***";
            }
            return line;
        }

        @Override
        public void close() {
            if (closed) {
                return;
            }
            closed = true;
            if (control != null && !control.isClosed() && output != null) {
                try {
                    output.write("QUIT\r\n".getBytes(in.charset));
                    output.flush();
                } catch (Exception ignored) {
                    // 关闭阶段忽略
                }
            }
            closeQuietly(control);
        }
    }

    // --------------------------------------------------------------- parsing

    private static Entry parseMlsd(String line) {
        if (line == null) {
            return null;
        }
        String value = line.trim();
        int space = value.indexOf(' ');
        if (space <= 0) {
            return null;
        }
        String facts = value.substring(0, space);
        String name = value.substring(space + 1).trim();
        if (name.isEmpty() || ".".equals(name) || "..".equals(name)) {
            return null;
        }
        String type = facts(facts, "type");
        if ("cdir".equalsIgnoreCase(type) || "pdir".equalsIgnoreCase(type)) {
            return null;
        }
        boolean directory = "dir".equalsIgnoreCase(type);
        long size = parseLong(facts(facts, "size"), -1L);
        return new Entry(name, directory, directory ? -1 : size, facts(facts, "modify"));
    }

    private static Entry parseMlst(String text) {
        if (text == null) {
            return null;
        }
        for (String line : text.split("\n")) {
            String value = line.trim();
            if (value.isEmpty() || value.matches("^\\d{3}[- ].*")) {
                continue;
            }
            if (!value.contains("type=") || !value.contains(";")) {
                continue;
            }
            int space = value.indexOf(' ');
            if (space <= 0) {
                continue;
            }
            String facts = value.substring(0, space);
            String name = value.substring(space + 1).trim();
            if (name.isEmpty()) {
                continue;
            }
            String type = facts(facts, "type");
            boolean directory = "dir".equalsIgnoreCase(type) || "cdir".equalsIgnoreCase(type);
            long size = parseLong(facts(facts, "size"), -1L);
            return new Entry(fileNameOf(name), directory, directory ? -1 : size, facts(facts, "modify"));
        }
        return null;
    }

    private static Entry parseListLine(String line) {
        if (line == null) {
            return null;
        }
        String value = line.trim();
        if (value.isEmpty() || value.startsWith("total ")) {
            return null;
        }
        Matcher unix = UNIX_LIST.matcher(value);
        if (unix.matches()) {
            String[] tokens = value.split("\\s+");
            if (tokens.length >= 9) {
                char kind = value.charAt(0);
                long size = parseLong(tokens[4], -1L);
                String name = String.join(" ", java.util.Arrays.copyOfRange(tokens, 8, tokens.length));
                if (kind == 'l') {
                    int arrow = name.indexOf(" -> ");
                    if (arrow > 0) {
                        name = name.substring(0, arrow);
                    }
                }
                name = name.trim();
                if (name.isEmpty() || ".".equals(name) || "..".equals(name)) {
                    return null;
                }
                return new Entry(name, kind == 'd', kind == 'd' ? -1 : size, null);
            }
        }
        Matcher dos = DOS_LIST.matcher(value);
        if (dos.matches()) {
            boolean directory = "<DIR>".equalsIgnoreCase(dos.group(4));
            String name = dos.group(5).trim();
            if (name.isEmpty() || ".".equals(name) || "..".equals(name)) {
                return null;
            }
            return new Entry(name, directory, directory ? -1 : parseLong(dos.group(4), -1L), null);
        }
        // 无法解析的私有格式：退化为「整行即文件名」
        int space = value.lastIndexOf(' ');
        String name = space >= 0 && space + 1 < value.length() ? value.substring(space + 1) : value;
        if (name.isEmpty() || ".".equals(name) || "..".equals(name)) {
            return null;
        }
        return new Entry(name, false, -1, null);
    }

    private static String facts(String facts, String key) {
        for (String part : facts.split(";")) {
            int equals = part.indexOf('=');
            if (equals > 0 && part.substring(0, equals).trim().equalsIgnoreCase(key)) {
                return part.substring(equals + 1).trim();
            }
        }
        return null;
    }

    private static long parseLong(String value, long defaultValue) {
        if (value == null || value.isBlank()) {
            return defaultValue;
        }
        try {
            return Long.parseLong(value.trim());
        } catch (NumberFormatException e) {
            return defaultValue;
        }
    }

    private static void closeQuietly(Socket socket) {
        if (socket == null) {
            return;
        }
        try {
            socket.close();
        } catch (IOException ignored) {
            // 关闭阶段忽略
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
}
