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

package cn.xjbpm.rule.plugin.rancher;

import cn.xjbpm.rule.plugin.api.PluginTool;

import javax.net.ssl.HostnameVerifier;
import javax.net.ssl.HttpsURLConnection;
import javax.net.ssl.SSLContext;
import javax.net.ssl.TrustManager;
import javax.net.ssl.X509TrustManager;
import java.io.BufferedOutputStream;
import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.io.Reader;
import java.io.UncheckedIOException;
import java.io.RandomAccessFile;
import java.net.HttpURLConnection;
import java.net.URI;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.WebSocket;
import java.net.http.WebSocketHandshakeException;
import java.nio.ByteBuffer;
import java.nio.channels.Channels;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.security.cert.X509Certificate;
import java.time.Duration;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.BitSet;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * Rancher 只读查询。
 * <p>
 * 日志不直接塞进工具结果：拉取后写入临时文件并返回 logId，LLM 再用 log_search / log_page 分段读取。
 * 仅依赖 JDK；插件编译只包含当前源码文件，因此所有辅助类都嵌套在这里。
 */
public class QueryTool implements PluginTool {

    private static final String USER_AGENT = "XJ-Rule-RancherPlugin/1.3";
    private static final int LOG_BYTE_LIMIT = 4 * 1024 * 1024;
    private static final int LOG_BYTE_LIMIT_MAX = 16 * 1024 * 1024;
    private static final int COLLECT_TAIL_LINES = 20000;
    private static final int COLLECT_BUDGET_SECONDS = 15;
    private static final int COLLECT_WINDOW_SECONDS = 60;
    private static final int COLLECT_OVERLAP_SECONDS = 2;
    private static final int COLLECT_MAX_RANGE_SECONDS = 24 * 60 * 60;
    private static final long COLLECT_MAX_LIFETIME_MILLIS = 2L * 60 * 60 * 1000;
    private static final int EXPORT_VOLUME_BYTES = 45 * 1024 * 1024;
    private static final int EXEC_BYTE_LIMIT = 512 * 1024;
    private static final int EXEC_STDERR_LIMIT = 64 * 1024;
    private static final int FILE_PULL_TIMEOUT_SECONDS = 120;
    private static final int FILE_PULL_TIMEOUT_MAX_SECONDS = 300;
    private static final long FILE_PULL_BYTE_LIMIT = 200L * 1024 * 1024;
    private static final int EXEC_PREVIEW_CHAR_BUDGET = 8000;
    private static final int MAX_RESPONSE_CHARS = 2 * 1024 * 1024;
    private static final int PREVIEW_CHAR_BUDGET = 12000;
    private static final int READ_CHAR_BUDGET = 16000;

    private static final List<String> EXEC_COMMANDS = List.of("ls", "stat", "read", "grep", "find");

    private static final Pattern PROJECT_ID = Pattern.compile(
            "^[A-Za-z0-9][A-Za-z0-9_.-]{0,99}:[A-Za-z0-9][A-Za-z0-9_.-]{0,99}$");
    private static final Pattern NAMESPACE = Pattern.compile("^[a-z0-9]([-a-z0-9]{0,61}[a-z0-9])?$");
    private static final Pattern POD_NAME = Pattern.compile("^[a-z0-9]([-a-z0-9.]{0,251}[a-z0-9])?$");
    private static final Pattern CONTAINER = Pattern.compile("^[a-z0-9]([-a-z0-9]{0,61}[a-z0-9])?$");
    private static final Pattern LOG_ID = Pattern.compile("^[0-9a-f]{32}$");
    private static final Pattern CONTROL = Pattern.compile("[\\x00-\\x1F\\x7F]");
    private static final Pattern QUANTITY = Pattern.compile("^([0-9]+(?:\\.[0-9]+)?(?:[eE][+-]?[0-9]+)?)([A-Za-z]*)$");
    private static final Pattern TIMESTAMP = Pattern.compile(
            "^\\d{4}-\\d{2}-\\d{2}T\\d{2}:\\d{2}:\\d{2}(?:\\.\\d+)?Z");

    private static final char[] HEX = "0123456789ABCDEF".toCharArray();

    private static final SSLContext TRUST_ALL = trustAllContext();
    private static final HostnameVerifier TRUST_ALL_HOSTS = (host, session) -> true;

    private String serverUrl;
    private String token;
    private String defaultProjectId;
    private boolean insecureSkipTlsVerify = true;
    private int requestTimeoutSeconds = 10;
    private int inlineLogLines = 100;
    private int fetchLogLines = 2000;
    private boolean allowExec;
    private int logByteLimit = LOG_BYTE_LIMIT;
    private String artifactDir;
    private LogStore logStore = new LogStore(null);

    @Override
    public void configure(Map<String, Object> config) {
        Map<String, Object> values = config == null ? Map.of() : config;
        this.serverUrl = text(values.get("serverUrl"));
        this.token = text(values.get("token"));
        this.defaultProjectId = text(values.get("defaultProjectId"));
        this.insecureSkipTlsVerify = booleanValue(values.get("insecureSkipTlsVerify"), true);
        this.requestTimeoutSeconds = clamp(intValue(values.get("requestTimeoutSeconds"), 10), 5, 20);
        this.inlineLogLines = clamp(intValue(values.get("inlineLogLines"), 100), 10, 500);
        this.fetchLogLines = clamp(intValue(values.get("fetchLogLines"), 2000), 100, 20000);
        this.allowExec = booleanValue(values.get("allowExec"), false);
        this.logByteLimit = clamp(intValue(values.get("logByteLimit"), LOG_BYTE_LIMIT),
                64 * 1024, LOG_BYTE_LIMIT_MAX);
        this.artifactDir = text(values.get("__artifactDir"));
        String cacheDir = text(values.get("__cacheDir"));
        this.logStore = new LogStore(cacheDir != null ? cacheDir : text(values.get("logStoreDir")));
    }

    @Override
    public Object execute(Map<String, Object> args) throws Exception {
        Map<String, Object> values = args == null ? Map.of() : args;
        String action = lower(text(values.get("action")));
        if (action == null) {
            throw new IllegalArgumentException("缺少 action，可选：projects/pods/pod_detail/pod_metrics/"
                    + "logs/log_collect/log_search/log_page/log_line/log_export/pod_exec/file_pull/workloads");
        }
        return switch (action) {
            case "projects" -> projects(values);
            case "pods" -> pods(values);
            case "pod_detail" -> podDetail(values);
            case "pod_metrics" -> podMetrics(values);
            case "logs" -> logs(values);
            case "log_collect" -> logCollect(values);
            case "log_page" -> logPage(values);
            case "log_search" -> logSearch(values);
            case "log_line" -> logLine(values);
            case "log_export" -> logExport(values);
            case "pod_exec" -> podExec(values);
            case "file_pull" -> filePull(values);
            case "workloads" -> workloads(values);
            default -> throw new IllegalArgumentException("不支持的 action：" + action
                    + "，可选：projects/pods/pod_detail/pod_metrics/logs/log_collect/log_search/log_page"
                    + "/log_line/log_export/pod_exec/file_pull/workloads");
        };
    }

    // ---------------------------------------------------------------- actions

    private Object projects(Map<String, Object> args) {
        long deadline = deadline(12);
        int limit = limit(args, 20);
        List<Map<String, Object>> all;
        try {
            all = listProjects(deadline);
        } catch (ApiException e) {
            if (e.status == 403) {
                throw new IllegalStateException("Token 无 projects list 权限。请用有项目列表权限的 Token，"
                        + "或在插件配置中填写 defaultProjectId（如 local:p-xxxxx）后直接查询 Pod/工作负载。");
            }
            throw e;
        }
        List<Map<String, Object>> mapped = new ArrayList<>();
        for (Map<String, Object> raw : all) {
            String id = text(raw.get("id"));
            if (id == null) {
                continue;
            }
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("id", id);
            item.put("name", firstNonNull(text(raw.get("displayName")), text(raw.get("name")), id));
            put(item, "clusterId", firstNonNull(text(raw.get("clusterId")), clusterIdOf(id)));
            put(item, "state", text(raw.get("state")));
            put(item, "description", text(raw.get("description")));
            put(item, "created", text(raw.get("created")));
            mapped.add(item);
        }
        mapped.sort(Comparator.comparing(item -> String.valueOf(item.get("name"))));

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("success", true);
        result.put("action", "projects");
        result.put("total", mapped.size());
        result.put("projects", mapped.size() > limit ? mapped.subList(0, limit) : mapped);
        result.put("truncated", mapped.size() > limit);
        if (mapped.isEmpty()) {
            result.put("hint", "当前 Token 看不到任何项目。请在插件配置中填写 defaultProjectId，或换有 projects list 权限的 Token。");
        }
        return result;
    }

    private Object pods(Map<String, Object> args) {
        long deadline = deadline(12);
        int limit = limit(args, 20);
        String keyword = lower(text(args.get("keyword")));
        String namespace = optionalNamespace(text(args.get("namespace")));
        List<String> errors = new ArrayList<>();
        List<String> projectIds = resolveProjects(args, deadline);

        Map<String, List<Map<String, Object>>> podCache = new HashMap<>();
        List<Map<String, Object>> matched = new ArrayList<>();
        int scanned = 0;
        boolean partial = !errors.isEmpty();
        for (String projectId : projectIds) {
            if (System.nanoTime() >= deadline) {
                partial = true;
                errors.add("时间预算用尽，部分项目未查询");
                break;
            }
            try {
                List<Map<String, Object>> rawPods = listProjectPods(projectId, deadline, podCache);
                scanned += rawPods.size();
                for (Map<String, Object> raw : rawPods) {
                    String podNamespace = namespaceOf(raw);
                    if (namespace != null && !namespace.equals(podNamespace)) {
                        continue;
                    }
                    if (keyword != null && !matchesPod(raw, keyword)) {
                        continue;
                    }
                    matched.add(mapPod(raw, projectId));
                }
            } catch (RuntimeException e) {
                partial = true;
                errors.add(projectId + ": " + redact(e.getMessage()));
            }
        }
        matched.sort(Comparator.comparing(item -> String.valueOf(item.get("namespace"))
                + "/" + String.valueOf(item.get("name"))));
        boolean truncated = matched.size() > limit;

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("success", true);
        result.put("action", "pods");
        result.put("projectsQueried", projectIds);
        result.put("scanned", scanned);
        result.put("totalMatched", matched.size());
        result.put("pods", truncated ? matched.subList(0, limit) : matched);
        result.put("truncated", truncated);
        result.put("partial", partial);
        if (!errors.isEmpty()) {
            result.put("errors", errors);
        }
        if (truncated) {
            result.put("hint", "结果已截断。用 keyword/namespace 缩小范围，或提高 limit（最大 100）。");
        }
        return result;
    }

    private Object podDetail(Map<String, Object> args) {
        long deadline = deadline(12);
        String requested = text(args.get("podName"));
        if (requested == null) {
            throw new IllegalArgumentException("pod_detail 需要 podName");
        }
        String namespace = optionalNamespace(text(args.get("namespace")));
        List<String> errors = new ArrayList<>();
        List<String> projectIds = resolveProjects(args, deadline);
        Map<String, List<Map<String, Object>>> podCache = new HashMap<>();
        ResolvedPod pod = resolvePod(requested, namespace, projectIds, podCache, deadline, errors);
        if (pod == null) {
            throw new IllegalArgumentException("未找到 Pod " + requested
                    + (errors.isEmpty() ? "。请先用 action=pods 确认名称与命名空间。" : "；" + String.join("；", errors)));
        }
        if (pod.namespace == null) {
            throw new IllegalArgumentException("无法解析 Pod " + requested + " 的命名空间");
        }

        String podPath = k8sPodBase(pod);
        HttpResponse response = http().get(podPath, timeout(deadline));
        Map<String, Object> detail;
        if (response.status >= 200 && response.status < 300) {
            detail = mapK8sPod(asMap(Json.parse(response.body)), pod.projectId);
            detail.put("source", "k8s");
        } else if (response.status == 401 || response.status == 429) {
            check(response, "读取 Pod " + pod.ref() + " 详情");
            return null;
        } else {
            String normanPath = "/v3/project/" + path(pod.projectId) + "/pods/" + path(pod.namespace + ":" + pod.pod);
            HttpResponse fallback = http().get(normanPath, timeout(deadline));
            check(fallback, "读取 Pod " + pod.ref() + " 详情（Norman）");
            detail = mapPod(asMap(Json.parse(fallback.body)), pod.projectId);
            detail.put("source", "norman");
            detail.put("fallbackReason", "K8s proxy HTTP " + response.status + "：" + apiMessage(response.body));
        }

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("success", true);
        result.put("action", "pod_detail");
        result.put("pod", detail);
        result.put("partial", !errors.isEmpty());
        if (!errors.isEmpty()) {
            result.put("errors", errors);
        }
        if (booleanValue(args.get("includeEvents"), false)) {
            try {
                List<Map<String, Object>> events = podEvents(pod, deadline);
                result.put("events", events);
                result.put("eventsNote", "最近 " + events.size() + " 条事件，按时间倒序");
            } catch (RuntimeException e) {
                result.put("eventsError", redact(e.getMessage()));
            }
        }
        return result;
    }

    private Object podMetrics(Map<String, Object> args) {
        long deadline = deadline(12);
        ResolvedPod pod = resolveSinglePod(args, "pod_metrics", deadline);
        String url = "/k8s/clusters/" + path(clusterIdOf(pod.projectId))
                + "/apis/metrics.k8s.io/v1beta1/namespaces/" + path(pod.namespace)
                + "/pods/" + path(pod.pod);
        HttpResponse response;
        try {
            response = http().get(url, timeout(deadline));
            if (response.status == 404) {
                throw new IllegalStateException("未获取到 Pod " + pod.ref() + " 的资源指标：metrics-server 未安装，"
                        + "或该 Pod 的指标尚未产生（新 Pod 通常要等 30-60 秒）。可先用 pod_detail / logs 排查。");
            }
            check(response, "读取 Pod " + pod.ref() + " 的资源指标");
        } catch (ApiException e) {
            if (e.status == 403) {
                throw new IllegalStateException("无权限（403）：读取 Pod " + pod.ref()
                        + " 的资源指标需要 metrics.k8s.io/pods 的 get 权限。");
            }
            throw e;
        }

        Map<String, Object> raw = asMap(Json.parse(response.body));
        List<Map<String, Object>> containers = new ArrayList<>();
        long totalCpuMillis = 0;
        long totalMemoryBytes = 0;
        for (Object rawItem : asList(raw.get("containers"))) {
            Map<String, Object> item = asMap(rawItem);
            Map<String, Object> usage = asMap(item.get("usage"));
            String cpu = text(usage.get("cpu"));
            String memory = text(usage.get("memory"));
            Long cpuMillis = parseCpuMillis(cpu);
            Long memoryBytes = parseMemoryBytes(memory);
            Map<String, Object> mapped = new LinkedHashMap<>();
            put(mapped, "name", text(item.get("name")));
            put(mapped, "cpu", cpu);
            put(mapped, "memory", memory);
            put(mapped, "cpuMillicores", cpuMillis);
            put(mapped, "memoryBytes", memoryBytes);
            containers.add(mapped);
            if (cpuMillis != null) {
                totalCpuMillis += cpuMillis;
            }
            if (memoryBytes != null) {
                totalMemoryBytes += memoryBytes;
            }
        }

        Map<String, Object> totals = new LinkedHashMap<>();
        totals.put("cpuMillicores", totalCpuMillis);
        totals.put("cpu", totalCpuMillis + "m");
        totals.put("memoryBytes", totalMemoryBytes);
        totals.put("memory", humanBytes(totalMemoryBytes));

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("success", true);
        result.put("action", "pod_metrics");
        result.put("pod", pod.ref());
        result.put("namespace", pod.namespace);
        result.put("projectId", pod.projectId);
        put(result, "timestamp", text(raw.get("timestamp")));
        put(result, "window", text(raw.get("window")));
        result.put("containers", containers);
        result.put("totals", totals);
        result.put("note", "metrics-server 数据有 15-60 秒延迟；容器无指标时通常是没有 request/limit 或刚启动");
        return result;
    }

    private Object podExec(Map<String, Object> args) {
        if (!allowExec) {
            throw new IllegalStateException("pod_exec 已禁用：请在插件配置中开启 allowExec。"
                    + "该操作需要 Token 具备 pods/exec 权限（Rancher Read-only 角色没有，"
                    + "需 Project Owner/Member 或 Kubernetes edit）。");
        }
        long deadline = deadline(20);
        String command = lower(text(args.get("command")));
        if (command == null || !EXEC_COMMANDS.contains(command)) {
            throw new IllegalArgumentException("pod_exec 需要 command，可选：ls/stat/read/grep/find");
        }
        String target = execPath(args.get("path"));
        String pattern = null;
        if ("grep".equals(command) || "find".equals(command)) {
            pattern = execPattern(args.get("pattern"));
        }
        int startLine = clamp(intValue(args.get("startLine"), 1), 1, 10_000_000);
        int lineCount = clamp(intValue(args.get("lineCount"), 200), 1, 1000);
        int maxMatches = clamp(intValue(args.get("maxMatches"), 20), 1, 100);

        ResolvedPod pod = resolveSinglePod(args, "pod_exec", deadline);
        String container = optionalContainer(text(args.get("container")));
        if (container == null && pod.containers.size() > 1) {
            throw new IllegalArgumentException("Pod " + pod.ref() + " 有多个容器，请用 container 指定："
                    + String.join("，", pod.containers));
        }
        if (container == null && pod.containers.size() == 1) {
            container = pod.containers.get(0);
        }

        List<String> argv = execArgv(command, target, pattern, startLine, lineCount, maxMatches);
        ExecResult exec = runExec(pod, container, argv, deadline);
        byte[] outBytes = exec.stdout();
        boolean binary = isBinary(outBytes);
        List<String> lines = binary
                ? new ArrayList<>()
                : splitLines(new String(outBytes, StandardCharsets.UTF_8));
        String stderrText = truncateLine(redact(new String(exec.stderr(), StandardCharsets.UTF_8).strip()), 2000);

        LogStore.Written written = null;
        String fileError = null;
        if (!binary && !lines.isEmpty()) {
            String title = "===== EXEC " + pod.ref() + " container="
                    + (container == null ? "(default)" : container) + " $ " + String.join(" ", argv) + " =====";
            try {
                written = logStore.writeArtifact(title, pod.ref(), pod.namespace, pod.pod, container,
                        pod.projectId, lines, exec.truncated(), "pod_exec");
            } catch (RuntimeException | IOException e) {
                fileError = redact(e.getMessage());
            }
        }

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("success", true);
        result.put("action", "pod_exec");
        result.put("command", command);
        result.put("pod", pod.ref());
        result.put("namespace", pod.namespace);
        result.put("projectId", pod.projectId);
        put(result, "container", container);
        result.put("path", target);
        put(result, "pattern", pattern);
        result.put("argv", argv);
        result.put("stdoutLines", lines.size());
        result.put("stdoutBytes", outBytes.length);
        result.put("truncated", exec.truncated());
        if (exec.timedOut()) {
            result.put("timedOut", true);
        }
        if (binary) {
            result.put("binary", true);
        }
        put(result, "stderr", stderrText);
        if (exec.statusMessage() != null) {
            Map<String, Object> status = new LinkedHashMap<>();
            put(status, "status", exec.status());
            status.put("message", truncateLine(redact(exec.statusMessage()), 600));
            result.put("execStatus", status);
        }
        if (written != null) {
            result.put("logId", written.logId());
            result.put("logFile", written.logId() + ".log");
            result.put("totalLines", written.totalLines());
            result.put("bytes", written.bytes());
            result.put("preview", previewHead(lines, Math.min(inlineLogLines, 50), EXEC_PREVIEW_CHAR_BUDGET));
            result.put("next", "用 action=log_search + logId（可加 keyword）检索，"
                    + "或 action=log_page + logId + startLine 分段读完");
        } else if (!binary && !lines.isEmpty()) {
            result.put("fileAvailable", false);
            put(result, "fileError", fileError);
            result.put("preview", previewHead(lines, Math.min(inlineLogLines, 50), EXEC_PREVIEW_CHAR_BUDGET));
        }
        if (binary) {
            result.put("hint", "输出是二进制内容，未落盘。可改用 action=stat 查看大小，或用 grep 检索文本片段。");
        } else if (lines.isEmpty() && exec.statusMessage() == null && !exec.timedOut()) {
            result.put("hint", "命令没有输出：目录可能为空，或文件为空/不存在。先用 action=ls 确认路径。");
        } else if (exec.timedOut()) {
            result.put("hint", "执行超时，仅返回已收到的部分输出；请缩小 path 范围或改用 grep 精确定位。");
        } else if (exec.truncated()) {
            result.put("hint", "输出超过 512KB 已截断；请缩小范围或用 grep 检索。");
        }
        if (exec.statusMessage() != null && lower(exec.statusMessage()).contains("not found")) {
            result.put("statusHint", "容器内没有该命令（常见于 distroless 镜像），可改用其他 command 或直接看 logs。");
        }
        return result;
    }

    private Object filePull(Map<String, Object> args) throws IOException {
        if (!allowExec) {
            throw new IllegalStateException("file_pull 已禁用：请在插件配置中开启 allowExec。"
                    + "该操作需要 Token 具备 pods/exec 权限（Rancher Read-only 角色没有，"
                    + "需 Project Owner/Member 或 Kubernetes edit）。");
        }
        String path = execPath(args.get("path"));
        int timeoutSeconds = clamp(intValue(args.get("timeoutSeconds"), FILE_PULL_TIMEOUT_SECONDS),
                5, FILE_PULL_TIMEOUT_MAX_SECONDS);
        long maxBytes = clamp(intValue(args.get("maxBytes"), (int) FILE_PULL_BYTE_LIMIT),
                1024 * 1024, (int) FILE_PULL_BYTE_LIMIT);
        ResolvedPod pod = resolveSinglePod(args, "file_pull", deadline(30));
        String container = optionalContainer(text(args.get("container")));
        if (container == null && pod.containers.size() > 1) {
            throw new IllegalArgumentException("Pod " + pod.ref() + " 有多个容器，请用 container 指定："
                    + String.join("，", pod.containers));
        }
        if (container == null && pod.containers.size() == 1) {
            container = pod.containers.get(0);
        }

        List<String> argv = List.of("cat", path);
        String title = "===== FILE_PULL " + pod.ref() + " container="
                + (container == null ? "(default)" : container) + " path=" + path + " =====";
        LogStore.PullTarget target = logStore.beginPull();
        StreamExecResult exec;
        try {
            exec = streamExec(pod, container, argv, timeoutSeconds, maxBytes, target.output());
        } catch (RuntimeException e) {
            logStore.abortPull(target);
            throw e;
        }
        if (exec.timedOut() || exec.truncated()
                || (exec.status() != null && !"Success".equals(exec.status()))) {
            logStore.abortPull(target);
            String reason = exec.timedOut() ? "超时（" + timeoutSeconds + "s）"
                    : exec.truncated() ? "输出超过 " + maxBytes + " 字节"
                    : firstNonNull(exec.statusMessage(), exec.status());
            throw new IllegalStateException("file_pull 未完成：" + truncateLine(redact(reason), 600)
                    + "；未保留部分文件，避免把截断内容当成原文");
        }

        LogStore.Written written;
        try {
            written = logStore.finishPull(target, title, pod.ref(), pod.namespace, pod.pod, container,
                    pod.projectId, path, exec, timeoutSeconds, maxBytes);
        } catch (IOException | RuntimeException e) {
            logStore.abortPull(target);
            throw e;
        }

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("success", true);
        result.put("action", "file_pull");
        result.put("pod", pod.ref());
        result.put("namespace", pod.namespace);
        result.put("projectId", pod.projectId);
        put(result, "container", container);
        result.put("path", path);
        result.put("argv", argv);
        result.put("logId", written.logId());
        result.put("logFile", written.logId() + ".log");
        result.put("totalLines", written.totalLines());
        result.put("bytes", written.bytes());
        result.put("sourceBytes", exec.stdoutBytes());
        result.put("truncated", exec.truncated());
        put(result, "stderr", truncateLine(redact(new String(exec.stderr(), StandardCharsets.UTF_8).strip()), 2000));
        if (exec.status() != null || exec.statusMessage() != null) {
            Map<String, Object> status = new LinkedHashMap<>();
            put(status, "status", exec.status());
            put(status, "message", truncateLine(redact(exec.statusMessage()), 600));
            result.put("execStatus", status);
        }
        result.put("next", "用 action=log_export + logId + all=true + lineNumbers=false + fileName=xxx.txt 导出完整原文；"
                + "也可用 log_search/log_page/log_line 分页检索");
        return result;
    }

    private ResolvedPod resolveSinglePod(Map<String, Object> args, String action, long deadline) {
        String requested = text(args.get("podName"));
        if (requested == null) {
            throw new IllegalArgumentException(action + " 需要 podName");
        }
        String namespaceArg = optionalNamespace(text(args.get("namespace")));
        List<String> errors = new ArrayList<>();
        List<String> projectIds = resolveProjects(args, deadline);
        Map<String, List<Map<String, Object>>> podCache = new HashMap<>();
        ResolvedPod pod = resolvePod(requested, namespaceArg, projectIds, podCache, deadline, errors);
        if (pod == null) {
            throw new IllegalArgumentException("未找到 Pod " + requested
                    + (errors.isEmpty() ? "。请先用 action=pods 确认名称与命名空间。"
                    : "；" + String.join("；", errors)));
        }
        if (pod.namespace == null) {
            throw new IllegalArgumentException("无法解析 Pod " + requested + " 的命名空间");
        }
        return pod;
    }

    private static String execPath(Object value) {
        String path = text(value);
        if (path == null) {
            throw new IllegalArgumentException("pod_exec 需要 path（容器内绝对路径，如 /app/config/application.yml）");
        }
        if (!path.startsWith("/")) {
            throw new IllegalArgumentException("path 必须是容器内绝对路径，以 / 开头：" + truncateLine(path, 120));
        }
        if (path.length() > 512) {
            throw new IllegalArgumentException("path 过长（最大 512 字符）");
        }
        if (CONTROL.matcher(path).find()) {
            throw new IllegalArgumentException("path 含控制字符");
        }
        return path;
    }

    private static String execPattern(Object value) {
        String pattern = text(value);
        if (pattern == null) {
            throw new IllegalArgumentException("grep/find 需要 pattern");
        }
        if (pattern.length() > 200) {
            throw new IllegalArgumentException("pattern 过长（最大 200 字符）");
        }
        if (CONTROL.matcher(pattern).find()) {
            throw new IllegalArgumentException("pattern 含控制字符");
        }
        return pattern;
    }

    private static List<String> execArgv(String command, String path, String pattern,
                                         int startLine, int lineCount, int maxMatches) {
        return switch (command) {
            case "ls" -> List.of("ls", "-la", path);
            case "stat" -> List.of("stat", path);
            case "read" -> List.of("sed", "-n", startLine + "," + (startLine + lineCount - 1) + "p", path);
            case "grep" -> List.of("grep", "-F", "-n", "-m", String.valueOf(maxMatches), "-e", pattern, path);
            case "find" -> List.of("find", path, "-maxdepth", "3", "-name", pattern);
            default -> throw new IllegalArgumentException("不支持的 command：" + command);
        };
    }

    private ExecResult runExec(ResolvedPod pod, String container, List<String> argv, long deadline) {
        String authToken = requireExecToken();
        URI uri = execUri(pod, container, argv);
        int seconds = execTimeout(deadline);
        ExecSession session = connectExec(uri, seconds, authToken, pod);
        ExecListener listener = session.listener();

        boolean completed;
        try {
            completed = listener.await(seconds);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            session.socket().abort();
            throw new IllegalStateException("exec 被中断：" + pod.ref());
        }
        if (!completed || listener.truncated()) {
            session.socket().abort();
        } else {
            try {
                session.socket().sendClose(WebSocket.NORMAL_CLOSURE, "");
            } catch (RuntimeException ignored) {
                // 服务端通常已主动关闭
            }
        }
        if (listener.error() != null && listener.stdout().length == 0 && listener.statusMessage() == null) {
            throw new IllegalStateException("exec 中断：" + redact(messageOf(listener.error())));
        }
        return new ExecResult(listener.stdout(), listener.stderr(), listener.statusMessage(),
                listener.status(), !completed, listener.truncated());
    }

    private String requireExecToken() {
        String authToken = token;
        if (authToken == null) {
            throw new IllegalStateException("未配置 Rancher API Token：请在插件管理 > 配置中填写 token");
        }
        return authToken;
    }

    private URI execUri(ResolvedPod pod, String container, List<String> argv) {
        String base = requireServerUrl();
        StringBuilder pathAndQuery = new StringBuilder(k8sPodBase(pod))
                .append("/exec?stdout=true&stderr=true&stdin=false&tty=false");
        for (String arg : argv) {
            pathAndQuery.append("&command=").append(query(arg));
        }
        if (container != null) {
            pathAndQuery.append("&container=").append(query(container));
        }
        return URI.create(websocketUrl(base + pathAndQuery));
    }

    private StreamExecResult streamExec(ResolvedPod pod, String container, List<String> argv,
                                        int timeoutSeconds, long maxBytes, OutputStream stdout) {
        String authToken = requireExecToken();
        ExecSession session = connectExec(execUri(pod, container, argv), timeoutSeconds,
                authToken, pod, stdout, maxBytes);
        ExecListener listener = session.listener();
        boolean completed;
        try {
            completed = listener.await(timeoutSeconds);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            session.socket().abort();
            throw new IllegalStateException("exec 被中断：" + pod.ref());
        }
        boolean badStatus = listener.status() != null && !"Success".equals(listener.status());
        if (!completed || listener.truncated() || badStatus) {
            session.socket().abort();
        } else {
            try {
                session.socket().sendClose(WebSocket.NORMAL_CLOSURE, "");
            } catch (RuntimeException ignored) {
                // 服务端通常已主动关闭
            }
        }
        if (listener.error() != null && listener.stdoutBytes() == 0 && listener.statusMessage() == null) {
            throw new IllegalStateException("exec 中断：" + redact(messageOf(listener.error())));
        }
        return new StreamExecResult(listener.stderr(), listener.status(), listener.statusMessage(),
                !completed, listener.truncated(), listener.stdoutBytes());
    }

    private ExecSession connectExec(URI uri, int seconds, String authToken, ResolvedPod pod) {
        return connectExec(uri, seconds, authToken, pod, new ByteArrayOutputStream(), EXEC_BYTE_LIMIT);
    }

    private ExecSession connectExec(URI uri, int seconds, String authToken, ResolvedPod pod,
                                    OutputStream stdout, long stdoutLimit) {
        HttpClient.Builder clientBuilder = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(seconds))
                .followRedirects(HttpClient.Redirect.NEVER);
        if (insecureSkipTlsVerify && TRUST_ALL != null) {
            clientBuilder.sslContext(TRUST_ALL);
        }
        HttpClient client = clientBuilder.build();
        for (int attempt = 0; attempt < 2; attempt++) {
            ExecListener listener = new ExecListener(stdout, stdoutLimit, EXEC_STDERR_LIMIT, attempt == 0);
            WebSocket.Builder builder = client.newWebSocketBuilder()
                    .header("Authorization", "Bearer " + authToken)
                    .header("User-Agent", USER_AGENT)
                    .connectTimeout(Duration.ofSeconds(seconds));
            if (attempt == 0) {
                builder.subprotocols("v4.channel.k8s.io");
            }
            try {
                WebSocket socket = builder.buildAsync(uri, listener).get(seconds, TimeUnit.SECONDS);
                return new ExecSession(socket, listener);
            } catch (ExecutionException e) {
                Throwable cause = e.getCause();
                if (attempt == 0 && cause instanceof WebSocketHandshakeException handshake
                        && retryableProtocol(handshake)) {
                    continue;
                }
                throw execConnectError(cause, pod);
            } catch (TimeoutException e) {
                throw new IllegalStateException("连接 exec 超时（" + seconds + "s）：" + pod.ref());
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException("exec 被中断：" + pod.ref());
            }
        }
        throw new IllegalStateException("无法建立 exec 连接：" + pod.ref());
    }

    private static boolean retryableProtocol(WebSocketHandshakeException exception) {
        if (exception.getResponse().statusCode() != 400) {
            return false;
        }
        Object body = exception.getResponse().body();
        return body != null && lower(String.valueOf(body)).contains("protocol");
    }

    private static String websocketUrl(String httpUrl) {
        if (httpUrl.startsWith("https://")) {
            return "wss://" + httpUrl.substring("https://".length());
        }
        if (httpUrl.startsWith("http://")) {
            return "ws://" + httpUrl.substring("http://".length());
        }
        return httpUrl;
    }

    private RuntimeException execConnectError(Throwable cause, ResolvedPod pod) {
        if (cause instanceof WebSocketHandshakeException handshake) {
            int status = handshake.getResponse().statusCode();
            Object rawBody = handshake.getResponse().body();
            String body = rawBody == null ? "" : apiMessage(String.valueOf(rawBody));
            if (status == 401) {
                return new ApiException(401, "认证失败（401）：Token 无效或已过期，请更新插件配置中的 token");
            }
            if (status == 403) {
                return new IllegalStateException("无权限（403）：Pod " + pod.ref() + " 不允许 exec。"
                        + "需要 pods/exec 权限；Rancher Read-only 角色没有，需 Project Owner/Member 或 Kubernetes edit。");
            }
            if (status == 404) {
                return new IllegalStateException("未找到（404）：Pod " + pod.ref() + " 不存在，或 exec 接口不可用");
            }
            if (status == 400) {
                return new IllegalStateException("exec 请求被拒绝（400）：" + body
                        + "。若提示容器名，请用 container 指定");
            }
            return new IllegalStateException("exec 握手失败（HTTP " + status + "）：" + body);
        }
        return new IllegalStateException("连接 exec 失败：" + redact(messageOf(cause)));
    }

    private static String messageOf(Throwable cause) {
        if (cause == null) {
            return "未知错误";
        }
        String message = cause.getMessage() == null ? cause.getClass().getSimpleName() : cause.getMessage();
        return message.replace('\n', ' ').replace('\r', ' ');
    }

    private int execTimeout(long deadline) {
        long remainingMillis = (deadline - System.nanoTime()) / 1_000_000L;
        if (remainingMillis < 1000) {
            throw new ApiException(0, "本次 exec 已超时，请缩小 path 范围或改用 grep");
        }
        return Math.max(1, (int) Math.min(15L, remainingMillis / 1000L));
    }

    private static boolean isBinary(byte[] data) {
        int limit = Math.min(data.length, 8000);
        for (int index = 0; index < limit; index++) {
            if (data[index] == 0) {
                return true;
            }
        }
        return false;
    }

    private static List<String> previewHead(List<String> lines, int maxLines, int budget) {
        List<String> preview = new ArrayList<>();
        int used = 0;
        for (int index = 0; index < lines.size() && preview.size() < maxLines; index++) {
            String line = truncateLine(lines.get(index), 800);
            int cost = weightedLength(line) + 1;
            if (used + cost > budget) {
                break;
            }
            used += cost;
            preview.add(line);
        }
        return preview;
    }

    private static Long parseCpuMillis(String value) {
        if (value == null) {
            return null;
        }
        Matcher matcher = QUANTITY.matcher(value.trim());
        if (!matcher.matches()) {
            return null;
        }
        double number = Double.parseDouble(matcher.group(1));
        double millis = switch (matcher.group(2)) {
            case "n" -> number / 1_000_000d;
            case "u" -> number / 1_000d;
            case "m" -> number;
            default -> number * 1000d;
        };
        return Math.round(millis);
    }

    private static Long parseMemoryBytes(String value) {
        if (value == null) {
            return null;
        }
        Matcher matcher = QUANTITY.matcher(value.trim());
        if (!matcher.matches()) {
            return null;
        }
        double number = Double.parseDouble(matcher.group(1));
        long factor = switch (matcher.group(2)) {
            case "Ki" -> 1024L;
            case "Mi" -> 1024L * 1024;
            case "Gi" -> 1024L * 1024 * 1024;
            case "Ti" -> 1024L * 1024 * 1024 * 1024;
            case "k", "K" -> 1000L;
            case "M" -> 1000L * 1000;
            case "G" -> 1000L * 1000 * 1000;
            case "T" -> 1000L * 1000 * 1000 * 1000;
            case "m" -> 1L;
            default -> 1L;
        };
        double bytes = matcher.group(2).equals("m") ? number / 1000d : number * factor;
        return Math.round(bytes);
    }

    private static String humanBytes(long bytes) {
        if (bytes <= 0) {
            return "0";
        }
        if (bytes >= 1024L * 1024 * 1024) {
            return String.format(Locale.ROOT, "%.2fGi", bytes / (1024d * 1024 * 1024));
        }
        if (bytes >= 1024L * 1024) {
            return String.format(Locale.ROOT, "%.1fMi", bytes / (1024d * 1024));
        }
        if (bytes >= 1024L) {
            return String.format(Locale.ROOT, "%.1fKi", bytes / 1024d);
        }
        return bytes + "B";
    }

    private Object logs(Map<String, Object> args) {
        long deadline = deadline(18);
        List<String> refs = podNames(args);
        String containerArg = optionalContainer(text(args.get("container")));
        int tailLines = clamp(intValue(args.get("tailLines"), fetchLogLines), 10, 20000);
        Integer sinceSeconds = optionalInt(args.get("sinceSeconds"), 1, 604800);
        boolean previous = booleanValue(args.get("previous"), false);

        List<String> errors = new ArrayList<>();
        List<String> projectIds = resolveProjects(args, deadline);
        Map<String, List<Map<String, Object>>> podCache = new HashMap<>();
        List<PodLog> collected = new ArrayList<>();
        List<Map<String, Object>> needsContainer = new ArrayList<>();

        for (String ref : refs) {
            Path part = null;
            try {
                ResolvedPod pod = resolvePod(ref, null, projectIds, podCache, deadline, errors);
                if (pod == null) {
                    errors.add("未找到 Pod：" + ref);
                    continue;
                }
                if (pod.namespace == null) {
                    errors.add(ref + "：无法解析命名空间");
                    continue;
                }
                String container = containerArg;
                if (container == null) {
                    if (pod.containers.size() > 1) {
                        Map<String, Object> need = new LinkedHashMap<>();
                        need.put("pod", pod.ref());
                        need.put("namespace", pod.namespace);
                        need.put("projectId", pod.projectId);
                        need.put("containers", pod.containers);
                        needsContainer.add(need);
                        continue;
                    }
                    if (pod.containers.size() == 1) {
                        container = pod.containers.get(0);
                    }
                }

                StringBuilder url = new StringBuilder(k8sPodBase(pod))
                        .append("/log?follow=false&timestamps=true")
                        .append("&tailLines=").append(tailLines)
                        .append("&limitBytes=").append(logByteLimit);
                if (container != null) {
                    url.append("&container=").append(query(container));
                }
                if (sinceSeconds != null) {
                    url.append("&sinceSeconds=").append(sinceSeconds);
                }
                if (previous) {
                    url.append("&previous=true");
                }

                part = Files.createTempFile("rancher-log-", ".part");
                LogDownload download = http().downloadLog(url.toString(), part, logByteLimit, deadline);
                if (!download.complete()) {
                    throw new IllegalStateException("日志连接中断或超时，未保存不完整分片");
                }
                PodLog podLog = inspectLogFile(part, pod.projectId, pod.namespace, pod.pod,
                        container, download.bytes(), download.truncated(), inlineLogLines);
                collected.add(podLog);
                part = null;
            } catch (ApiException e) {
                if (e.status == 400 && collected.isEmpty()) {
                    String suffix = "（请指定 container）";
                    errors.add(ref + ": " + redact(e.getMessage()) + suffix);
                } else {
                    errors.add(ref + ": " + redact(e.getMessage()));
                }
            } catch (RuntimeException | IOException e) {
                errors.add(ref + ": " + redact(messageOf(e)));
            } finally {
                deleteQuietly(part);
            }
        }

        if (collected.isEmpty()) {
            if (!needsContainer.isEmpty()) {
                Map<String, Object> result = new LinkedHashMap<>();
                result.put("success", false);
                result.put("action", "logs");
                result.put("needsContainer", needsContainer);
                result.put("hint", "这些 Pod 有多个容器，请用 container 参数指定其中一个后重试");
                result.put("partial", true);
                if (!errors.isEmpty()) {
                    result.put("errors", errors);
                }
                return result;
            }
            String detail = errors.isEmpty() ? "未知原因" : String.join("；", errors.subList(0, Math.min(5, errors.size())));
            throw new IllegalArgumentException("未能拉取任何 Pod 日志：" + detail);
        }

        LogStore.Written written = null;
        String fileError = null;
        try {
            written = logStore.write(collected);
        } catch (RuntimeException | IOException e) {
            fileError = "日志缓存写入失败，请检查插件缓存目录权限后重试";
        } finally {
            for (PodLog podLog : collected) {
                deleteQuietly(podLog.path);
            }
        }

        List<Map<String, Object>> summaries = new ArrayList<>();
        boolean anyTruncated = false;
        for (PodLog podLog : collected) {
            Map<String, Object> summary = new LinkedHashMap<>();
            summary.put("pod", podLog.namespace + "/" + podLog.pod);
            summary.put("namespace", podLog.namespace);
            summary.put("projectId", podLog.projectId);
            put(summary, "container", podLog.container);
            summary.put("lines", podLog.lineCount);
            summary.put("bytes", podLog.bytes);
            summary.put("errors", podLog.errorCount);
            summary.put("warns", podLog.warnCount);
            put(summary, "firstTime", podLog.firstTime);
            put(summary, "lastTime", podLog.lastTime);
            summary.put("truncated", podLog.truncated);
            if (podLog.longLineCount > 0) {
                summary.put("longLines", podLog.longLineCount);
            }
            summary.put("preview", podLog.preview);
            summary.put("previewTruncated", podLog.preview.size() < Math.min(podLog.lineCount, inlineLogLines));
            anyTruncated |= podLog.truncated;
            summaries.add(summary);
        }

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("success", true);
        result.put("action", "logs");
        if (written != null) {
            result.put("logId", written.logId);
            result.put("logFile", written.logId + ".log");
            result.put("totalLines", written.totalLines);
            result.put("bytes", written.bytes);
            result.put("capturedFileComplete", true);
        } else {
            result.put("fileAvailable", false);
            result.put("fileError", fileError);
        }
        boolean tailLimited = collected.stream().anyMatch(podLog -> podLog.lineCount >= tailLines);
        result.put("apiVisibleComplete", written != null && !anyTruncated && !tailLimited && errors.isEmpty());
        result.put("sourceRotationUnknown", true);
        result.put("pods", summaries);
        result.put("previewMode", "tail");
        if (!needsContainer.isEmpty()) {
            result.put("needsContainer", needsContainer);
        }
        if (written != null) {
            result.put("next", anyTruncated || tailLimited
                    ? "本次已触顶；需要完整关键日志时改用 action=log_collect 按时间窗口续采，再用 log_export 导出附件"
                    : "用 action=log_search + logId + keyword 定位异常；需要附件时用 action=log_export + logId + keywords");
        } else {
            result.put("next", "日志文件不可用，仅返回末尾预览；请检查插件缓存目录权限后重试");
        }
        result.put("partial", anyTruncated || tailLimited || !errors.isEmpty());
        if (!errors.isEmpty()) {
            result.put("errors", errors);
        }
        return result;
    }

    private Object logCollect(Map<String, Object> args) {
        logStore.cleanup();
        String suppliedJobId = firstNonNull(text(args.get("jobId")), text(args.get("logId")));
        String jobId = suppliedJobId == null ? null : validateLogId(suppliedJobId);
        long deadline = deadline(COLLECT_BUDGET_SECONDS);
        Map<String, Object> request;
        Map<String, Object> checkpoint;
        Path jobDir;
        try {
        if (jobId == null) {
            jobId = newLogId();
            jobDir = null;
            String endText = text(args.get("endTime"));
            String startText = text(args.get("startTime"));
            Instant end = endText == null ? Instant.now() : parseInstant(endText, null);
            Instant start = startText == null ? end.minusSeconds(15 * 60) : parseInstant(startText, null);
            if ((endText != null && end == null) || (startText != null && start == null)) {
                throw new IllegalArgumentException("startTime/endTime 必须是 ISO-8601 时间，例如 2026-11-26T10:00:00Z");
            }
            if (!start.isBefore(end)) {
                throw new IllegalArgumentException("startTime 必须早于 endTime");
            }
            if (end.getEpochSecond() - start.getEpochSecond() > COLLECT_MAX_RANGE_SECONDS) {
                throw new IllegalArgumentException("log_collect 单次任务时间范围不能超过 24 小时");
            }
            ResolvedPod pod = resolveSinglePod(args, "log_collect", deadline);
            String container = optionalContainer(text(args.get("container")));
            if (container == null && pod.containers.size() > 1) {
                throw new IllegalArgumentException("Pod " + pod.ref() + " 有多个容器，请用 container 指定："
                        + String.join("，", pod.containers));
            }
            if (container == null && pod.containers.size() == 1) {
                container = pod.containers.get(0);
            }
            Map<String, Object> identity = podIdentity(pod, deadline);
            request = new LinkedHashMap<>();
            request.put("jobId", jobId);
            request.put("createdAt", Instant.now().toString());
            request.put("startTime", start.toString());
            request.put("endTime", end.toString());
            request.put("windowSeconds", COLLECT_WINDOW_SECONDS);
            request.put("tailLines", COLLECT_TAIL_LINES);
            request.put("limitBytes", logByteLimit);
            request.put("previous", booleanValue(args.get("previous"), false));
            request.put("pod", pod.ref());
            request.put("namespace", pod.namespace);
            request.put("podName", pod.pod);
            request.put("projectId", pod.projectId);
            put(request, "container", container);
            request.put("identity", identity);
            checkpoint = new LinkedHashMap<>();
            checkpoint.put("nextWindow", 0);
            checkpoint.put("completedWindows", 0);
            checkpoint.put("failedWindows", 0);
            checkpoint.put("gaps", new ArrayList<>());
            checkpoint.put("capturedRanges", new ArrayList<>());
            checkpoint.put("shards", new ArrayList<>());
            jobDir = logStore.createJobDir(jobId);
            writeJsonAtomic(jobDir.resolve("request.json"), request);
            writeJsonAtomic(jobDir.resolve("checkpoint.json"), checkpoint);
            writeJsonAtomic(jobDir.resolve("manifest.json"), initialManifest(request, checkpoint));
        } else {
            jobDir = logStore.jobDir(jobId);
            request = readJson(jobDir.resolve("request.json"));
            checkpoint = readJson(jobDir.resolve("checkpoint.json"));
        }
        } catch (IOException e) {
            throw new IllegalStateException("日志任务初始化失败：" + redact(messageOf(e)), e);
        }

        try (FileChannel channel = FileChannel.open(jobDir.resolve("job.lock"),
                StandardOpenOption.CREATE, StandardOpenOption.WRITE);
             FileLock lock = channel.tryLock()) {
            if (lock == null) {
                throw new IllegalStateException("该日志任务正在采集中，请勿并发续调");
            }
            if (suppliedJobId != null) {
                request = readJson(jobDir.resolve("request.json"));
                checkpoint = readJson(jobDir.resolve("checkpoint.json"));
            }
            long created = parseInstant(text(request.get("createdAt")), Instant.EPOCH).toEpochMilli();
            if (System.currentTimeMillis() - created > COLLECT_MAX_LIFETIME_MILLIS) {
                Map<String, Object> manifest = readJson(jobDir.resolve("manifest.json"));
                manifest.put("state", "EXPIRED");
                manifest.put("partial", true);
                writeJsonAtomic(jobDir.resolve("manifest.json"), manifest);
                return jobResult(request, checkpoint, manifest, false);
            }
            Map<String, Object> manifest = readJson(jobDir.resolve("manifest.json"));
            if ("READY".equals(text(manifest.get("state"))) || "PARTIAL".equals(text(manifest.get("state")))
                    || "FAILED".equals(text(manifest.get("state")))) {
                return jobResult(request, checkpoint, manifest, false);
            }

            ResolvedPod pod = new ResolvedPod(text(request.get("projectId")), text(request.get("namespace")),
                    text(request.get("podName")), containerList(request));
            Map<String, Object> currentIdentity;
            try {
                currentIdentity = podIdentity(pod, deadline);
            } catch (RuntimeException e) {
                manifest.put("state", "FAILED");
                manifest.put("partial", true);
                manifest.put("failure", redact(e.getMessage()));
                writeJsonAtomic(jobDir.resolve("manifest.json"), manifest);
                return jobResult(request, checkpoint, manifest, false);
            }
            if (!Objects.equals(request.get("identity"), currentIdentity)) {
                manifest.put("state", "FAILED");
                manifest.put("partial", true);
                manifest.put("failure", "Pod 身份已变化（UID/创建时间/容器状态），已停止以避免混合重建前后的日志");
                writeJsonAtomic(jobDir.resolve("manifest.json"), manifest);
                return jobResult(request, checkpoint, manifest, false);
            }

            Instant start = parseInstant(text(request.get("startTime")), null);
            Instant end = parseInstant(text(request.get("endTime")), null);
            int windowSeconds = intValue(request.get("windowSeconds"), COLLECT_WINDOW_SECONDS);
            int windowCount = (int) ((end.getEpochSecond() - start.getEpochSecond() + windowSeconds - 1) / windowSeconds);
            int nextWindow = intValue(checkpoint.get("nextWindow"), 0);
            while (nextWindow < windowCount) {
                if ((deadline - System.nanoTime()) / 1_000_000L < 900) {
                    break;
                }
                Instant windowStart = start.plusSeconds((long) nextWindow * windowSeconds);
                Instant windowEnd = windowStart.plusSeconds(windowSeconds);
                if (windowEnd.isAfter(end)) {
                    windowEnd = end;
                }
                boolean complete = collectWindow(request, jobDir, windowStart, windowEnd,
                        windowEnd.equals(end), 0, deadline, checkpoint);
                nextWindow++;
                checkpoint.put("nextWindow", nextWindow);
                checkpoint.put("completedWindows", intValue(checkpoint.get("completedWindows"), 0) + (complete ? 1 : 0));
                checkpoint.put("failedWindows", intValue(checkpoint.get("failedWindows"), 0) + (complete ? 0 : 1));
                writeJsonAtomic(jobDir.resolve("checkpoint.json"), checkpoint);
                manifest = collectingManifest(request, checkpoint);
                writeJsonAtomic(jobDir.resolve("manifest.json"), manifest);
            }

            if (nextWindow >= windowCount) {
                manifest = finalizeCollection(request, jobDir, checkpoint);
                writeJsonAtomic(jobDir.resolve("manifest.json"), manifest);
            } else {
                manifest = collectingManifest(request, checkpoint);
            }
            logStore.cleanup();
            return jobResult(request, checkpoint, manifest, nextWindow < windowCount);
        } catch (IOException e) {
            throw new IllegalStateException("日志任务文件操作失败：" + redact(messageOf(e)), e);
        }
    }

    private boolean collectWindow(Map<String, Object> request, Path jobDir, Instant start, Instant end,
                                  boolean includeEnd, int depth, long deadline,
                                  Map<String, Object> checkpoint) throws IOException {
        if ((deadline - System.nanoTime()) / 1_000_000L < 700) {
            addGap(checkpoint, start, end, "BUDGET_EXHAUSTED", "动作时间预算不足，窗口未采集");
            return false;
        }
        String shardId = start.getEpochSecond() + "-" + end.getEpochSecond() + "-" + depth;
        Path finalShard = jobDir.resolve("shards").resolve(shardId + ".log");
        if (Files.isRegularFile(finalShard)) {
            addCapturedRange(checkpoint, start, end);
            return true;
        }
        Path part = jobDir.resolve("shards").resolve(shardId + ".part");
        deleteQuietly(part);
        Instant queryStart = start.minusSeconds(COLLECT_OVERLAP_SECONDS);
        if (queryStart.isBefore(parseInstant(text(request.get("startTime")), start))) {
            queryStart = parseInstant(text(request.get("startTime")), start);
        }
        StringBuilder url = new StringBuilder(k8sPodBase(new ResolvedPod(text(request.get("projectId")),
                        text(request.get("namespace")), text(request.get("podName")), List.of())))
                .append("/log?follow=false&timestamps=true")
                .append("&sinceTime=").append(query(queryStart.toString()))
                .append("&tailLines=").append(intValue(request.get("tailLines"), COLLECT_TAIL_LINES))
                .append("&limitBytes=").append(intValue(request.get("limitBytes"), logByteLimit));
        String container = text(request.get("container"));
        if (container != null) {
            url.append("&container=").append(query(container));
        }
        if (booleanValue(request.get("previous"), false)) {
            url.append("&previous=true");
        }

        LogDownload download;
        try {
            download = http().downloadLog(url.toString(), part,
                    intValue(request.get("limitBytes"), logByteLimit), deadline);
        } catch (ApiException e) {
            deleteQuietly(part);
            addGap(checkpoint, start, end, "HTTP_" + e.status, redact(e.getMessage()));
            return false;
        }
        if (!download.complete()) {
            deleteQuietly(part);
            addGap(checkpoint, start, end, "INCOMPLETE_STREAM", "连接超时或中断，分片未保存");
            return false;
        }
        if (download.truncated()) {
            deleteQuietly(part);
            long seconds = end.getEpochSecond() - start.getEpochSecond();
            if (depth < 3 && seconds >= 4) {
                Instant middle = start.plusSeconds(seconds / 2);
                boolean left = collectWindow(request, jobDir, start, middle, false, depth + 1, deadline, checkpoint);
                boolean right = collectWindow(request, jobDir, middle, end, includeEnd, depth + 1, deadline, checkpoint);
                return left && right;
            }
            addGap(checkpoint, start, end, "BYTE_LIMIT", "窗口细分后仍触顶，未保存该分片");
            return false;
        }

        Path filteredPath = jobDir.resolve("shards").resolve(shardId + ".filtered");
        FilterResult filtered = filterLogRange(part, filteredPath, start, end, includeEnd);
        restrictPermissions(filteredPath, false);
        deleteQuietly(part);
        int tailLines = intValue(request.get("tailLines"), COLLECT_TAIL_LINES);
        if (filtered.sourceLines() >= tailLines) {
            deleteQuietly(filteredPath);
            long seconds = end.getEpochSecond() - start.getEpochSecond();
            if (depth < 3 && seconds >= 4) {
                Instant middle = start.plusSeconds(seconds / 2);
                boolean left = collectWindow(request, jobDir, start, middle, false, depth + 1, deadline, checkpoint);
                boolean right = collectWindow(request, jobDir, middle, end, includeEnd, depth + 1, deadline, checkpoint);
                return left && right;
            }
            addGap(checkpoint, start, end, "TAIL_LIMIT", "窗口达到 tailLines 上限，无法确认 API 可见范围完整");
            return false;
        }
        try {
            Files.move(filteredPath, finalShard, StandardCopyOption.ATOMIC_MOVE);
        } catch (java.nio.file.AtomicMoveNotSupportedException e) {
            Files.move(filteredPath, finalShard, StandardCopyOption.REPLACE_EXISTING);
        }
        Map<String, Object> shard = new LinkedHashMap<>();
        restrictPermissions(finalShard, false);
        shard.put("id", shardId);
        shard.put("from", start.toString());
        shard.put("to", end.toString());
        shard.put("lines", filtered.lines());
        shard.put("bytes", Files.size(finalShard));
        asList(checkpoint.get("shards")).add(shard);
        if (filtered.unparsedLines() > 0) {
            addGap(checkpoint, start, end, "UNPARSEABLE_TIME",
                    "有 " + filtered.unparsedLines() + " 行无法解析时间戳，未纳入缓存");
            return false;
        }
        addCapturedRange(checkpoint, start, end);
        return true;
    }

    private static Map<String, Object> initialManifest(Map<String, Object> request, Map<String, Object> checkpoint) {
        Map<String, Object> manifest = new LinkedHashMap<>();
        manifest.put("logId", request.get("jobId"));
        manifest.put("jobId", request.get("jobId"));
        manifest.put("kind", "log_collect");
        manifest.put("createdAt", request.get("createdAt"));
        manifest.put("pod", request.get("pod"));
        put(manifest, "container", request.get("container"));
        manifest.put("requestedRange", requestedRange(request));
        manifest.put("state", "COLLECTING");
        manifest.put("partial", true);
        manifest.put("capturedFileComplete", true);
        manifest.put("apiVisibleComplete", false);
        manifest.put("sourceRotationUnknown", true);
        manifest.put("completedWindows", checkpoint.get("completedWindows"));
        manifest.put("failedWindows", checkpoint.get("failedWindows"));
        manifest.put("gaps", checkpoint.get("gaps"));
        manifest.put("capturedRanges", checkpoint.get("capturedRanges"));
        return manifest;
    }

    private static Map<String, Object> collectingManifest(Map<String, Object> request, Map<String, Object> checkpoint) {
        Map<String, Object> manifest = initialManifest(request, checkpoint);
        manifest.put("updatedAt", Instant.now().toString());
        return manifest;
    }

    private Map<String, Object> finalizeCollection(Map<String, Object> request, Path jobDir,
                                                   Map<String, Object> checkpoint) throws IOException {
        Path captured = jobDir.resolve("captured.log");
        Path temp = jobDir.resolve("captured.log.part");
        long bytes = 0;
        int lines = 0;
        try (OutputStream output = new BufferedOutputStream(Files.newOutputStream(temp,
                StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING))) {
            List<Path> shards;
            try (Stream<Path> stream = Files.list(jobDir.resolve("shards"))) {
                shards = stream.filter(path -> path.getFileName().toString().endsWith(".log")).sorted().toList();
            }
            byte[] buffer = new byte[8192];
            for (Path shard : shards) {
                try (InputStream input = Files.newInputStream(shard)) {
                    int read;
                    while ((read = input.read(buffer)) > 0) {
                        output.write(buffer, 0, read);
                        bytes += read;
                    }
                }
            }
        }
        moveAtomic(temp, captured);
        restrictPermissions(captured, false);
        LogFileIndex index = LogFileIndex.open(captured);
        restrictPermissions(jobDir.resolve("captured.idx"), false);
        lines = index.lineCount();
        List<Map<String, Object>> section = new ArrayList<>();
        Map<String, Object> pod = new LinkedHashMap<>();
        pod.put("ref", request.get("pod"));
        pod.put("namespace", request.get("namespace"));
        pod.put("pod", request.get("podName"));
        pod.put("projectId", request.get("projectId"));
        put(pod, "container", request.get("container"));
        pod.put("startLine", 1);
        pod.put("lineCount", lines);
        pod.put("bytes", bytes);
        section.add(pod);

        Map<String, Object> manifest = collectingManifest(request, checkpoint);
        int failed = intValue(checkpoint.get("failedWindows"), 0);
        List<?> gaps = asList(checkpoint.get("gaps"));
        manifest.put("state", failed == 0 && gaps.isEmpty() ? "READY" : "PARTIAL");
        manifest.put("partial", failed != 0 || !gaps.isEmpty());
        manifest.put("apiVisibleComplete", failed == 0 && gaps.isEmpty());
        manifest.put("totalLines", lines);
        manifest.put("bytes", bytes);
        manifest.put("sourceSha256", sha256(captured));
        manifest.put("deduplicated", 0);
        manifest.put("pods", section);
        manifest.put("finishedAt", Instant.now().toString());
        manifest.put("hint", manifest.get("apiVisibleComplete").equals(Boolean.TRUE)
                ? "已覆盖 Pod Log API 当前可见的请求范围；仍不保证 kubelet 未删除或已轮转的历史日志"
                : "存在明确缺口，仅可分析已捕获部分，不能声称完整");
        return manifest;
    }

    private static Map<String, Object> jobResult(Map<String, Object> request, Map<String, Object> checkpoint,
                                                 Map<String, Object> manifest, boolean keepCollecting) {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("success", !"FAILED".equals(manifest.get("state")));
        result.put("action", "log_collect");
        result.put("jobId", request.get("jobId"));
        result.put("logId", request.get("jobId"));
        result.put("state", manifest.get("state"));
        result.put("continue", keepCollecting);
        result.put("nextWindow", checkpoint.get("nextWindow"));
        result.put("completedWindows", checkpoint.get("completedWindows"));
        result.put("failedWindows", checkpoint.get("failedWindows"));
        result.put("capturedFileComplete", manifest.get("capturedFileComplete"));
        result.put("apiVisibleComplete", manifest.get("apiVisibleComplete"));
        result.put("sourceRotationUnknown", true);
        result.put("requestedRange", manifest.get("requestedRange"));
        result.put("capturedRanges", manifest.get("capturedRanges"));
        result.put("gaps", limitList(asList(manifest.get("gaps")), 20));
        if (manifest.get("totalLines") != null) {
            result.put("totalLines", manifest.get("totalLines"));
            result.put("bytes", manifest.get("bytes"));
        }
        if (manifest.get("failure") != null) {
            result.put("failure", manifest.get("failure"));
        }
        result.put("hint", keepCollecting
                ? "使用同一 jobId 继续调用 log_collect，直到 continue=false；不要翻页拼日志"
                : firstNonNull(text(manifest.get("hint")), text(manifest.get("failure")), "任务已结束"));
        return result;
    }

    private static Map<String, Object> requestedRange(Map<String, Object> request) {
        Map<String, Object> range = new LinkedHashMap<>();
        range.put("startTime", request.get("startTime"));
        range.put("endTime", request.get("endTime"));
        range.put("previous", request.get("previous"));
        return range;
    }

    private static void addGap(Map<String, Object> checkpoint, Instant start, Instant end,
                               String reason, String message) {
        Map<String, Object> gap = new LinkedHashMap<>();
        gap.put("from", start.toString());
        gap.put("to", end.toString());
        gap.put("reason", reason);
        gap.put("message", truncateLine(message, 300));
        asList(checkpoint.get("gaps")).add(gap);
    }

    private static void addCapturedRange(Map<String, Object> checkpoint, Instant start, Instant end) {
        Map<String, Object> range = new LinkedHashMap<>();
        range.put("from", start.toString());
        range.put("to", end.toString());
        asList(checkpoint.get("capturedRanges")).add(range);
    }

    private Map<String, Object> podIdentity(ResolvedPod pod, long deadline) {
        HttpResponse response = http().get(k8sPodBase(pod), timeout(deadline));
        check(response, "读取 Pod " + pod.ref() + " 身份");
        Map<String, Object> raw = asMap(Json.parse(response.body));
        Map<String, Object> metadata = asMap(raw.get("metadata"));
        Map<String, Object> status = asMap(raw.get("status"));
        String uid = text(metadata.get("uid"));
        String created = text(metadata.get("creationTimestamp"));
        if (uid == null && created == null) {
            throw new IllegalStateException("Pod 身份响应缺少 UID 与 creationTimestamp，无法安全续采");
        }
        Map<String, Object> identity = new LinkedHashMap<>();
        put(identity, "uid", uid);
        put(identity, "creationTimestamp", created);
        List<Map<String, Object>> containers = new ArrayList<>();
        for (Object item : asList(status.get("containerStatuses"))) {
            Map<String, Object> container = asMap(item);
            Map<String, Object> value = new LinkedHashMap<>();
            value.put("name", text(container.get("name")));
            value.put("restartCount", container.get("restartCount"));
            value.put("containerID", text(container.get("containerID")));
            containers.add(value);
        }
        identity.put("containers", containers);
        return identity;
    }

    private static List<String> containerList(Map<String, Object> request) {
        List<String> containers = new ArrayList<>();
        String container = text(request.get("container"));
        if (container != null) {
            containers.add(container);
        }
        return containers;
    }

    private static FilterResult filterLogRange(Path source, Path target, Instant start, Instant end,
                                               boolean includeEnd) throws IOException {
        long count = 0;
        long sourceLines = 0;
        long unparsedLines = 0;
        try (BufferedReader reader = Files.newBufferedReader(source, StandardCharsets.UTF_8);
             OutputStream output = new BufferedOutputStream(Files.newOutputStream(target,
                     StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING))) {
            String line;
            while ((line = reader.readLine()) != null) {
                sourceLines++;
                Instant timestamp = lineTimestamp(line);
                if (timestamp == null) {
                    unparsedLines++;
                    continue;
                }
                boolean inRange = !timestamp.isBefore(start)
                        && (timestamp.isBefore(end) || (includeEnd && !timestamp.isAfter(end)));
                if (inRange) {
                    output.write((line + "\n").getBytes(StandardCharsets.UTF_8));
                    count++;
                }
            }
        }
        return new FilterResult(count, sourceLines, unparsedLines);
    }

    private record FilterResult(long lines, long sourceLines, long unparsedLines) {
    }

    private Object logPage(Map<String, Object> args) {
        String logId = validateLogId(text(args.get("logId")));
        String pod = text(args.get("pod"));
        int startLine = clamp(intValue(args.get("startLine"), 1), 1, Integer.MAX_VALUE);
        int lineCount = clamp(intValue(args.get("lineCount"), 200), 1, 1000);

        Map<String, Object> manifest = loadManifest(logId);
        LogFileIndex index = logStore.index(logId);
        Path logPath = logStore.logFile(logId);
        Map<String, Object> section = pod == null ? null : findSection(manifest, pod);
        int scopeSize;
        int offset;
        if (section != null) {
            scopeSize = intValue(section.get("lineCount"), 0);
            offset = Math.max(0, intValue(section.get("startLine"), 1) - 1);
        } else {
            scopeSize = index.lineCount();
            offset = 0;
        }

        List<String> lines = new ArrayList<>();
        List<Map<String, Object>> longLines = new ArrayList<>();
        int indexInScope = Math.min(startLine - 1, scopeSize);
        while (indexInScope < scopeSize && lines.size() < lineCount) {
            String raw = index.readLine(logPath, offset + indexInScope + 1);
            lines.add(truncateLine(raw, 1500));
            if (raw.length() > 1500) {
                Map<String, Object> info = new LinkedHashMap<>();
                info.put("lineNumber", startLine + lines.size() - 1);
                info.put("totalChars", raw.length());
                info.put("readWith", "action=log_line + lineNumber=" + (startLine + lines.size() - 1));
                longLines.add(info);
            }
            indexInScope++;
        }
        boolean eof = indexInScope >= scopeSize;
        Integer endLine = lines.isEmpty() ? null : startLine + lines.size() - 1;

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("success", true);
        result.put("action", "log_page");
        result.put("logId", logId);
        if (section != null) {
            result.put("pod", text(section.get("ref")));
            result.put("scope", "pod");
        } else {
            result.put("scope", "file");
        }
        result.put("startLine", startLine);
        put(result, "endLine", endLine);
        result.put("returned", lines.size());
        result.put("totalLines", scopeSize);
        result.put("eof", eof);
        put(result, "nextStartLine", eof ? null : startLine + lines.size());
        result.put("lines", lines);
        result.put("charTruncated", !longLines.isEmpty());
        if (startLine > scopeSize) {
            result.put("hint", "startLine 超出范围，totalLines=" + scopeSize);
        } else if (!eof) {
            result.put("hint", "用 startLine=" + (startLine + lines.size()) + " 继续读取");
        }
        if (!longLines.isEmpty()) {
            String extra = "超长行仅返回 1500 字符存根，完整原文用 action=log_line 读取；行号已连续推进";
            Object existing = result.get("hint");
            result.put("hint", existing == null ? extra : existing + "；" + extra);
        }
        return result;
    }

    private Object logLine(Map<String, Object> args) {
        String logId = validateLogId(text(args.get("logId")));
        int lineNumber = intValue(args.get("lineNumber"), 0);
        if (lineNumber < 1) {
            throw new IllegalArgumentException("log_line 需要 lineNumber（从 1 开始，与 log_page 返回的行号一致）");
        }
        String pod = text(args.get("pod"));
        int charOffset = Math.max(0, intValue(args.get("charOffset"), 0));
        int maxChars = clamp(intValue(args.get("maxChars"), 4000), 1, 6000);

        Map<String, Object> manifest = loadManifest(logId);
        LogFileIndex index = logStore.index(logId);
        Map<String, Object> section = pod == null ? null : findSection(manifest, pod);
        int offset;
        int scopeSize;
        if (section != null) {
            scopeSize = Math.max(0, intValue(section.get("lineCount"), 0));
            offset = Math.max(0, intValue(section.get("startLine"), 1) - 1);
        } else {
            scopeSize = index.lineCount();
            offset = 0;
        }
        if (lineNumber > scopeSize) {
            throw new IllegalArgumentException("lineNumber 超出范围，totalLines=" + scopeSize);
        }
        LineSlice slice = index.readSlice(logStore.logFile(logId), offset + lineNumber, charOffset, maxChars);
        if (charOffset > slice.totalChars()) {
            throw new IllegalArgumentException("charOffset 超出范围，该行共 " + slice.totalChars() + " 字符");
        }

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("success", true);
        result.put("action", "log_line");
        result.put("logId", logId);
        if (section != null) {
            result.put("pod", text(section.get("ref")));
            result.put("scope", "pod");
        } else {
            result.put("scope", "file");
        }
        result.put("lineNumber", lineNumber);
        result.put("totalChars", slice.totalChars());
        result.put("charOffset", charOffset);
        result.put("endCharOffset", slice.endOffset());
        result.put("returnedChars", slice.chars().length());
        result.put("chars", slice.chars());
        result.put("hasMore", slice.hasMore());
        put(result, "nextCharOffset", slice.hasMore() ? slice.endOffset() : null);
        if (slice.budgetLimited()) {
            result.put("budgetLimited", true);
        }
        if (slice.hasMore()) {
            result.put("hint", "用 charOffset=" + slice.endOffset() + " 继续读取（本条共 "
                    + slice.totalChars() + " 字符，剩余 " + (slice.totalChars() - slice.endOffset()) + "）");
        } else if (charOffset > 0) {
            result.put("hint", "已读到行尾");
        }
        return result;
    }

    private Object logSearch(Map<String, Object> args) {
        String logId = validateLogId(text(args.get("logId")));
        String keyword = text(args.get("keyword"));
        if (keyword == null) {
            throw new IllegalArgumentException("log_search 需要 keyword");
        }
        String pod = text(args.get("pod"));
        int contextLines = clamp(intValue(args.get("contextLines"), 2), 0, 5);
        int maxMatches = clamp(intValue(args.get("maxMatches"), 20), 1, 100);
        int afterLine = Math.max(0, intValue(args.get("afterLine"), 0));

        Map<String, Object> manifest = loadManifest(logId);
        LogFileIndex index = logStore.index(logId);
        Path logPath = logStore.logFile(logId);
        Map<String, Object> section = pod == null ? null : findSection(manifest, pod);
        int offset = section == null ? 0 : Math.max(0, intValue(section.get("startLine"), 1) - 1);
        int scopeSize = section == null ? index.lineCount() : Math.max(0, intValue(section.get("lineCount"), 0));
        String scopePod = section == null ? null : text(section.get("ref"));
        String needle = lower(keyword);
        List<Map<String, Object>> matches = new ArrayList<>();
        int totalMatches = 0;
        int afterMatches = 0;
        int longMatches = 0;
        int budget = READ_CHAR_BUDGET;
        boolean charTruncated = false;
        int lastReturnedLine = afterLine;

        for (int i = 1; i <= scopeSize; i++) {
            String line = index.readLine(logPath, offset + i);
            if (!lower(line).contains(needle)) {
                continue;
            }
            totalMatches++;
            if (line.length() > 4000) {
                longMatches++;
            }
            if (i <= afterLine) {
                continue;
            }
            afterMatches++;
            if (matches.size() >= maxMatches) {
                continue;
            }
            String matchText = truncateLine(line, 4000);
            int matchCost = weightedLength(matchText) + 1;
            if (matchCost > budget) {
                matchText = truncateLine(matchText, Math.min(1200, matchText.length()));
                matchCost = weightedLength(matchText) + 1;
                charTruncated = true;
            }
            budget = Math.max(0, budget - matchCost);

            List<Map<String, Object>> context = new ArrayList<>();
            for (int j = Math.max(1, i - contextLines); j <= Math.min(scopeSize, i + contextLines); j++) {
                if (j == i) {
                    continue;
                }
                String contextLine = truncateLine(index.readLine(logPath, offset + j), 500);
                int contextCost = weightedLength(contextLine) + 1;
                if (contextCost > budget) {
                    charTruncated = true;
                    break;
                }
                budget -= contextCost;
                Map<String, Object> item = new LinkedHashMap<>();
                item.put("line", j);
                item.put("text", contextLine);
                item.put("truncated", contextLine.endsWith("…"));
                context.add(item);
            }

            Map<String, Object> match = new LinkedHashMap<>();
            match.put("line", i);
            put(match, "pod", scopePod);
            put(match, "timestamp", lineTimestampText(line));
            match.put("text", matchText);
            match.put("totalChars", line.length());
            match.put("truncated", !matchText.equals(line));
            match.put("context", context);
            matches.add(match);
            lastReturnedLine = i;
        }

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("success", true);
        result.put("action", "log_search");
        result.put("logId", logId);
        result.put("keyword", keyword);
        put(result, "pod", scopePod);
        result.put("scope", section == null ? "file" : "pod");
        result.put("scannedLines", scopeSize);
        result.put("totalMatches", totalMatches);
        result.put("matchesReturned", matches.size());
        result.put("matches", matches);
        result.put("afterLine", afterLine);
        result.put("charTruncated", charTruncated);
        if (afterMatches > matches.size()) {
            result.put("nextAfterLine", lastReturnedLine);
            result.put("hasMore", true);
        } else {
            result.put("hasMore", false);
        }
        if (totalMatches == 0) {
            result.put("hint", "没有命中。可换更短的关键字（如 ERROR、Exception、OOM）或用 log_page 顺序读。");
        } else if (Boolean.TRUE.equals(result.get("hasMore"))) {
            result.put("hint", "还有命中，用 afterLine=" + lastReturnedLine + " 继续；maxMatches 只限制单次展示数量");
        }
        if (longMatches > 0) {
            result.put("truncatedMatches", longMatches);
            String extra = "超长命中仅展示片段，完整原文用 action=log_line 或 action=log_export 获取";
            Object existing = result.get("hint");
            result.put("hint", existing == null ? extra : existing + "；" + extra);
        }
        return result;
    }

    private Object logExport(Map<String, Object> args) throws IOException {
        String logId = validateLogId(firstNonNull(text(args.get("jobId")), text(args.get("logId"))));
        Map<String, Object> manifest = loadManifest(logId);
        LogFileIndex index = logStore.index(logId);
        Path logPath = logStore.logFile(logId);
        int totalLines = index.lineCount();
        boolean all = booleanValue(args.get("all"), false);
        List<String> keywords = new ArrayList<>();
        Object rawKeywords = args.get("keywords");
        if (rawKeywords instanceof Iterable<?> iterable) {
            for (Object item : iterable) {
                String keyword = text(item);
                if (keyword != null) {
                    keywords.add(lower(keyword));
                }
            }
        } else {
            String keyword = lower(text(rawKeywords));
            if (keyword != null) {
                keywords.add(keyword);
            }
        }
        Integer startLine = args.get("startLine") == null ? null
                : clamp(intValue(args.get("startLine"), 1), 1, Math.max(1, totalLines));
        Integer endLine = args.get("endLine") == null ? null
                : clamp(intValue(args.get("endLine"), totalLines), 1, Math.max(1, totalLines));
        if (!all && keywords.isEmpty() && startLine == null && endLine == null) {
            throw new IllegalArgumentException("log_export 至少提供 keywords、startLine/endLine 或 all=true 之一");
        }
        int from = startLine == null ? 1 : startLine;
        int to = endLine == null ? totalLines : endLine;
        if (from > to) {
            throw new IllegalArgumentException("startLine 不能大于 endLine");
        }
        int contextLines = clamp(intValue(args.get("contextLines"), 2), 0, 5);
        BitSet selected = new BitSet(totalLines + 1);
        int matchCount = 0;
        if (all) {
            selected.set(1, totalLines + 1);
            matchCount = totalLines;
        } else {
            for (int lineNumber = from; lineNumber <= to; lineNumber++) {
                String line = lower(index.readLine(logPath, lineNumber));
                boolean matched = keywords.isEmpty() || keywords.stream().anyMatch(line::contains);
                if (!matched) {
                    continue;
                }
                matchCount++;
                selected.set(Math.max(1, lineNumber - contextLines),
                        Math.min(totalLines, lineNumber + contextLines) + 1);
            }
        }
        if (matchCount == 0) {
            throw new IllegalArgumentException("没有符合导出条件的日志行");
        }
        if (artifactDir == null) {
            throw new IllegalStateException("平台未注入附件目录，无法导出日志附件");
        }
        Path outputDir = Path.of(artifactDir).toAbsolutePath().normalize();
        Files.createDirectories(outputDir);
        String requestedName = text(args.get("fileName"));
        String baseName = sanitizeExportName(requestedName == null
                ? "rancher-" + logId + "-keylogs.txt" : requestedName);
        String sourceHash = firstNonNull(text(manifest.get("sourceSha256")), sha256(logPath));
        String header = exportHeader(manifest, sourceHash, matchCount);
        boolean lineNumbers = booleanValue(args.get("lineNumbers"), true);
        LogExporter exporter = new LogExporter(outputDir, baseName, header, lineNumbers);
        int exportedLines = 0;
        for (int lineNumber = 1; lineNumber <= totalLines; lineNumber++) {
            if (selected.get(lineNumber)) {
                exporter.write(lineNumber, index.readLine(logPath, lineNumber));
                exportedLines++;
            }
        }
        List<Map<String, Object>> volumes = exporter.close();

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("success", true);
        result.put("action", "log_export");
        result.put("logId", logId);
        result.put("jobId", logId);
        result.put("fileName", volumes.get(0).get("fileName"));
        result.put("volumes", volumes);
        result.put("volumeCount", volumes.size());
        result.put("matchedLines", matchCount);
        result.put("exportedLines", exportedLines);
        result.put("capturedFileComplete", manifest.get("capturedFileComplete"));
        result.put("apiVisibleComplete", manifest.get("apiVisibleComplete"));
        result.put("partial", manifest.get("partial"));
        result.put("coverage", Boolean.TRUE.equals(manifest.get("partial")) ? "PARTIAL" : "API_VISIBLE_COMPLETE");
        result.put("gaps", limitList(asList(manifest.get("gaps")), 20));
        result.put("sourceRotationUnknown", true);
        result.put("sourceSha256", sourceHash);
        result.put("hint", "完整原文已写入附件；有缺口时只能声称部分日志，不得声称历史全量");
        return result;
    }

    private static String exportHeader(Map<String, Object> manifest, String sourceHash, int matchCount) {
        StringBuilder header = new StringBuilder();
        header.append("===== Rancher 关键日志导出 =====\n");
        header.append("logId: ").append(manifest.get("logId")).append('\n');
        header.append("来源: ").append(manifest.get("pod"));
        if (manifest.get("container") != null) {
            header.append(" container=").append(manifest.get("container"));
        }
        header.append('\n');
        header.append("请求范围: ").append(Json.stringify(manifest.get("requestedRange"))).append('\n');
        header.append("捕获时间: ").append(firstNonNull(text(manifest.get("createdAt")),
                text(manifest.get("finishedAt")), "unknown")).append('\n');
        header.append("覆盖率: ").append("file_pull".equals(manifest.get("kind"))
                ? "容器文件流式拉取完整" : Boolean.TRUE.equals(manifest.get("apiVisibleComplete"))
                ? "Pod Log API 当前可见范围完整" : "部分日志（存在缺口）").append('\n');
        header.append("capturedFileComplete: ").append(manifest.get("capturedFileComplete")).append('\n');
        header.append("apiVisibleComplete: ").append(manifest.get("apiVisibleComplete")).append('\n');
        header.append("sourceRotationUnknown: true（kubelet 已轮转/删除的日志无法恢复）\n");
        header.append("缺口: ").append(Json.stringify(limitList(asList(manifest.get("gaps")), 20))).append('\n');
        header.append("去重数量: ").append(firstNonNull(manifest.get("deduplicated"), 0)).append('\n');
        header.append("命中行数: ").append(matchCount).append('\n');
        header.append("源文件 SHA-256: ").append(sourceHash).append('\n');
        header.append("===== 日志正文（行号为缓存文件行号）=====\n");
        return header.toString();
    }

    private static String sanitizeExportName(String fileName) {
        String name = fileName.trim();
        if (name.length() > 120 || name.equals(".") || name.equals("..")
                || name.contains("/") || name.contains("\\") || CONTROL.matcher(name).find()) {
            throw new IllegalArgumentException("fileName 只能是不含路径的安全文件名");
        }
        return name;
    }

    private static final class LogExporter {
        private final Path dir;
        private final String baseName;
        private final String header;
        private final boolean lineNumbers;
        private final List<Map<String, Object>> volumes = new ArrayList<>();
        private OutputStream output;
        private Path path;
        private long bytes;
        private long bodyBytes;
        private int lines;
        private int volume;

        private LogExporter(Path dir, String baseName, String header, boolean lineNumbers) throws IOException {
            this.dir = dir;
            this.baseName = baseName;
            this.header = header;
            this.lineNumbers = lineNumbers;
            openVolume();
        }

        private void openVolume() throws IOException {
            volume++;
            String suffix = volume == 1 ? "" : "-" + String.format(Locale.ROOT, "%03d", volume);
            String name = baseName.endsWith(".txt")
                    ? baseName.substring(0, baseName.length() - 4) + suffix + ".txt"
                    : baseName + suffix;
            path = dir.resolve(name);
            if (Files.exists(path, LinkOption.NOFOLLOW_LINKS)) {
                throw new IllegalStateException("附件文件名已存在，请换一个 fileName");
            }
            output = new BufferedOutputStream(Files.newOutputStream(path,
                    StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE));
            restrictPermissions(path, false);
            byte[] head = header.getBytes(StandardCharsets.UTF_8);
            output.write(head);
            bytes = head.length;
            bodyBytes = 0;
            lines = 0;
        }

        private void write(int lineNumber, String line) throws IOException {
            String body = lineNumbers ? lineNumber + "\t" + line : line;
            byte[] payload = (body + "\n").getBytes(StandardCharsets.UTF_8);
            if (lines > 0 && bytes + payload.length > EXPORT_VOLUME_BYTES) {
                closeVolume();
                openVolume();
            }
            output.write(payload);
            bytes += payload.length;
            bodyBytes += payload.length;
            lines++;
        }

        private void closeVolume() throws IOException {
            output.close();
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("fileName", path.getFileName().toString());
            item.put("bytes", bytes);
            item.put("bodyBytes", bodyBytes);
            item.put("lines", lines);
            item.put("sha256", sha256(path));
            volumes.add(item);
        }

        private List<Map<String, Object>> close() throws IOException {
            closeVolume();
            return volumes;
        }
    }

    private Object workloads(Map<String, Object> args) {
        long deadline = deadline(12);
        int limit = limit(args, 20);
        String keyword = lower(text(args.get("keyword")));
        String namespace = optionalNamespace(text(args.get("namespace")));
        List<String> errors = new ArrayList<>();
        List<String> projectIds = resolveProjects(args, deadline);

        List<Map<String, Object>> matched = new ArrayList<>();
        int scanned = 0;
        boolean partial = !errors.isEmpty();
        for (String projectId : projectIds) {
            if (System.nanoTime() >= deadline) {
                partial = true;
                errors.add("时间预算用尽，部分项目未查询");
                break;
            }
            try {
                String url = "/v3/project/" + path(projectId) + "/workloads?limit=-1";
                HttpResponse response = http().get(url, timeout(deadline));
                check(response, "列出项目 " + projectId + " 的工作负载");
                Map<String, Object> root = asMap(Json.parse(response.body));
                for (Object rawItem : asList(root.get("data"))) {
                    Map<String, Object> raw = asMap(rawItem);
                    scanned++;
                    String workloadNamespace = text(raw.get("namespaceId"));
                    if (workloadNamespace == null) {
                        workloadNamespace = namespaceFromId(text(raw.get("id")));
                    }
                    if (namespace != null && !namespace.equals(workloadNamespace)) {
                        continue;
                    }
                    if (keyword != null && !matchesWorkload(raw, keyword)) {
                        continue;
                    }
                    matched.add(mapWorkload(raw, projectId, workloadNamespace));
                }
            } catch (RuntimeException e) {
                partial = true;
                errors.add(projectId + ": " + redact(e.getMessage()));
            }
        }
        matched.sort(Comparator.comparing(item -> String.valueOf(item.get("namespace"))
                + "/" + String.valueOf(item.get("name"))));
        boolean truncated = matched.size() > limit;

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("success", true);
        result.put("action", "workloads");
        result.put("projectsQueried", projectIds);
        result.put("scanned", scanned);
        result.put("totalMatched", matched.size());
        result.put("workloads", truncated ? matched.subList(0, limit) : matched);
        result.put("truncated", truncated);
        result.put("partial", partial);
        result.put("hint", "state=active 不代表副本都健康，请看 deploymentStatus；canRedeploy=false 时不要调用 redeploy。");
        if (!errors.isEmpty()) {
            result.put("errors", errors);
        }
        return result;
    }

    // ------------------------------------------------------------ rancher api

    private List<Map<String, Object>> listProjects(long deadline) {
        List<Map<String, Object>> items = new ArrayList<>();
        String marker = null;
        for (int page = 0; page < 5; page++) {
            String url = "/v3/projects?limit=100" + (marker == null ? "" : "&marker=" + query(marker));
            HttpResponse response = http().get(url, timeout(deadline));
            check(response, "列出项目");
            Map<String, Object> root = asMap(Json.parse(response.body));
            for (Object raw : asList(root.get("data"))) {
                items.add(asMap(raw));
            }
            marker = nextMarker(root);
            if (marker == null) {
                break;
            }
        }
        return items;
    }

    private List<String> resolveProjects(Map<String, Object> args, long deadline) {
        String projectId = optionalProjectId(args);
        if (projectId != null) {
            return List.of(projectId);
        }
        List<String> ids = new ArrayList<>();
        try {
            for (Map<String, Object> project : listProjects(deadline)) {
                String id = text(project.get("id"));
                if (id != null && !ids.contains(id)) {
                    ids.add(id);
                }
            }
        } catch (ApiException e) {
            if (e.status == 403) {
                throw new IllegalStateException("Token 无 projects list 权限，无法自动发现项目。"
                        + "请在插件配置中填写 defaultProjectId（如 local:p-xxxxx）后重试。");
            }
            throw e;
        }
        if (ids.isEmpty()) {
            throw new IllegalStateException("无法自动发现项目：请在插件配置中填写 defaultProjectId（如 local:p-xxxxx），"
                    + "或使用有 projects list 权限的 Token。");
        }
        return ids;
    }

    private List<Map<String, Object>> listProjectPods(String projectId, long deadline,
                                                      Map<String, List<Map<String, Object>>> cache) {
        List<Map<String, Object>> cached = cache.get(projectId);
        if (cached != null) {
            return cached;
        }
        List<Map<String, Object>> items = new ArrayList<>();
        String marker = null;
        for (int page = 0; page < 5; page++) {
            String url = "/v3/project/" + path(projectId) + "/pods?limit=1000"
                    + (marker == null ? "" : "&marker=" + query(marker));
            HttpResponse response = http().get(url, timeout(deadline));
            check(response, "列出项目 " + projectId + " 的 Pod");
            Map<String, Object> root = asMap(Json.parse(response.body));
            for (Object raw : asList(root.get("data"))) {
                items.add(asMap(raw));
            }
            marker = nextMarker(root);
            if (marker == null) {
                break;
            }
        }
        cache.put(projectId, items);
        return items;
    }

    private ResolvedPod resolvePod(String requested, String namespaceArg, List<String> projectIds,
                                   Map<String, List<Map<String, Object>>> podCache,
                                   long deadline, List<String> errors) {
        String namespace = namespaceArg;
        String name = requested.trim();
        int slash = name.indexOf('/');
        if (slash > 0) {
            if (namespace != null) {
                throw new IllegalArgumentException("namespace 参数与 \"namespace/pod\" 写法只能保留一个");
            }
            namespace = name.substring(0, slash).trim();
            name = name.substring(slash + 1).trim();
        }
        validatePodName(name);
        if (namespace != null) {
            validateNamespace(namespace);
        }

        List<ResolvedPod> candidates = new ArrayList<>();
        for (String projectId : projectIds) {
            if (System.nanoTime() >= deadline) {
                errors.add("时间预算用尽，部分项目未查询");
                break;
            }
            try {
                for (Map<String, Object> raw : listProjectPods(projectId, deadline, podCache)) {
                    String rawName = text(raw.get("name"));
                    if (rawName == null || !rawName.equals(name)) {
                        continue;
                    }
                    String rawNamespace = namespaceOf(raw);
                    if (namespace != null && !namespace.equals(rawNamespace)) {
                        continue;
                    }
                    candidates.add(new ResolvedPod(projectId, rawNamespace, rawName, containerNames(raw)));
                }
            } catch (RuntimeException e) {
                errors.add(projectId + ": " + redact(e.getMessage()));
            }
        }

        if (candidates.isEmpty()) {
            return null;
        }
        if (candidates.size() > 1) {
            List<String> refs = new ArrayList<>();
            for (ResolvedPod candidate : candidates) {
                refs.add(candidate.ref() + " (project " + candidate.projectId + ")");
            }
            throw new IllegalArgumentException("Pod 名 " + name + " 在多个位置存在，请用 namespace/pod 或 projectId 指定："
                    + String.join("，", refs));
        }
        return candidates.get(0);
    }

    private List<Map<String, Object>> podEvents(ResolvedPod pod, long deadline) {
        String base = "/k8s/clusters/" + path(clusterIdOf(pod.projectId))
                + "/api/v1/namespaces/" + path(pod.namespace);
        String selector = "involvedObject.name=" + pod.pod + ",involvedObject.kind=Pod";
        String url = base + "/events?limit=50&fieldSelector=" + query(selector);
        HttpResponse response = http().get(url, timeout(deadline));
        check(response, "读取 Pod " + pod.ref() + " 的事件");
        Map<String, Object> root = asMap(Json.parse(response.body));
        List<Map<String, Object>> events = new ArrayList<>();
        for (Object rawItem : asList(root.get("items"))) {
            Map<String, Object> raw = asMap(rawItem);
            Map<String, Object> item = new LinkedHashMap<>();
            put(item, "type", text(raw.get("type")));
            put(item, "reason", text(raw.get("reason")));
            put(item, "message", truncateLine(text(raw.get("message")), 500));
            put(item, "count", raw.get("count"));
            put(item, "firstTimestamp", text(raw.get("firstTimestamp")));
            put(item, "lastTimestamp", text(raw.get("lastTimestamp")));
            put(item, "eventTime", text(raw.get("eventTime")));
            put(item, "source", text(asMap(raw.get("source")).get("component")));
            events.add(item);
        }
        events.sort(Comparator.comparing((Map<String, Object> event) ->
                firstNonNull(text(event.get("lastTimestamp")), text(event.get("eventTime")),
                        text(event.get("firstTimestamp")), "")).reversed());
        return events.size() > 20 ? new ArrayList<>(events.subList(0, 20)) : events;
    }

    // -------------------------------------------------------------- mapping

    private Map<String, Object> mapPod(Map<String, Object> raw, String projectId) {
        Map<String, Object> item = new LinkedHashMap<>();
        item.put("name", text(raw.get("name")));
        put(item, "namespace", namespaceOf(raw));
        item.put("projectId", projectId);
        put(item, "workloadId", text(raw.get("workloadId")));
        put(item, "state", text(raw.get("state")));
        put(item, "transitioning", raw.get("transitioning"));
        put(item, "transitioningMessage", text(raw.get("transitioningMessage")));
        put(item, "node", text(raw.get("nodeId")));
        put(item, "podIp", text(raw.get("podIp")));
        put(item, "created", text(raw.get("created")));

        List<Map<String, Object>> containers = new ArrayList<>();
        int restarts = 0;
        for (Object rawContainer : asList(raw.get("containers"))) {
            Map<String, Object> container = asMap(rawContainer);
            int restartCount = intValue(container.get("restartCount"), 0);
            restarts += restartCount;
            Map<String, Object> mapped = new LinkedHashMap<>();
            put(mapped, "name", text(container.get("name")));
            put(mapped, "image", text(container.get("image")));
            put(mapped, "state", text(container.get("state")));
            put(mapped, "stateMessage", text(container.get("stateMessage")));
            put(mapped, "stateReason", text(container.get("stateReason")));
            put(mapped, "restartCount", restartCount);
            containers.add(mapped);
        }
        item.put("containers", containers);
        item.put("restartCount", restarts);
        return item;
    }

    private Map<String, Object> mapK8sPod(Map<String, Object> raw, String projectId) {
        Map<String, Object> metadata = asMap(raw.get("metadata"));
        Map<String, Object> spec = asMap(raw.get("spec"));
        Map<String, Object> status = asMap(raw.get("status"));

        Map<String, Object> item = new LinkedHashMap<>();
        put(item, "name", text(metadata.get("name")));
        put(item, "namespace", text(metadata.get("namespace")));
        item.put("projectId", projectId);
        put(item, "phase", text(status.get("phase")));
        put(item, "reason", text(status.get("reason")));
        put(item, "message", truncateLine(text(status.get("message")), 500));
        put(item, "podIp", text(status.get("podIP")));
        put(item, "hostIp", text(status.get("hostIP")));
        put(item, "node", text(spec.get("nodeName")));
        put(item, "qosClass", text(status.get("qosClass")));
        put(item, "startTime", text(status.get("startTime")));
        put(item, "created", text(metadata.get("creationTimestamp")));
        put(item, "deleting", text(metadata.get("deletionTimestamp")));

        List<Map<String, Object>> conditions = new ArrayList<>();
        for (Object rawCondition : asList(status.get("conditions"))) {
            Map<String, Object> condition = asMap(rawCondition);
            Map<String, Object> mapped = new LinkedHashMap<>();
            put(mapped, "type", text(condition.get("type")));
            put(mapped, "status", text(condition.get("status")));
            put(mapped, "reason", text(condition.get("reason")));
            put(mapped, "message", truncateLine(text(condition.get("message")), 300));
            put(mapped, "lastTransitionTime", text(condition.get("lastTransitionTime")));
            conditions.add(mapped);
        }
        item.put("conditions", conditions);

        List<Map<String, Object>> containers = new ArrayList<>();
        int restarts = 0;
        for (Object rawContainer : asList(status.get("containerStatuses"))) {
            Map<String, Object> container = asMap(rawContainer);
            int restartCount = intValue(container.get("restartCount"), 0);
            restarts += restartCount;
            Map<String, Object> mapped = new LinkedHashMap<>();
            put(mapped, "name", text(container.get("name")));
            put(mapped, "image", text(container.get("image")));
            put(mapped, "imageID", text(container.get("imageID")));
            put(mapped, "ready", container.get("ready"));
            put(mapped, "restartCount", restartCount);
            put(mapped, "state", containerState(asMap(container.get("state"))));
            put(mapped, "lastState", containerState(asMap(container.get("lastState"))));
            containers.add(mapped);
        }
        item.put("containers", containers);
        item.put("restartCount", restarts);

        List<Map<String, Object>> owners = new ArrayList<>();
        for (Object rawOwner : asList(metadata.get("ownerReferences"))) {
            Map<String, Object> owner = asMap(rawOwner);
            Map<String, Object> mapped = new LinkedHashMap<>();
            put(mapped, "kind", text(owner.get("kind")));
            put(mapped, "name", text(owner.get("name")));
            put(mapped, "controller", owner.get("controller"));
            owners.add(mapped);
        }
        item.put("ownerReferences", owners);
        return item;
    }

    private Map<String, Object> mapWorkload(Map<String, Object> raw, String projectId, String namespace) {
        Map<String, Object> item = new LinkedHashMap<>();
        put(item, "id", firstNonNull(text(raw.get("id")), text(raw.get("workloadId"))));
        put(item, "name", text(raw.get("name")));
        put(item, "namespace", namespace);
        item.put("projectId", projectId);
        put(item, "state", text(raw.get("state")));
        put(item, "scale", raw.get("scale"));
        put(item, "paused", raw.get("paused"));
        put(item, "transitioning", raw.get("transitioning"));
        put(item, "transitioningMessage", text(raw.get("transitioningMessage")));
        put(item, "created", text(raw.get("created")));

        Map<String, Object> deploymentStatus = asMap(raw.get("deploymentStatus"));
        if (!deploymentStatus.isEmpty()) {
            Map<String, Object> mapped = new LinkedHashMap<>();
            put(mapped, "replicas", deploymentStatus.get("replicas"));
            put(mapped, "readyReplicas", deploymentStatus.get("readyReplicas"));
            put(mapped, "availableReplicas", deploymentStatus.get("availableReplicas"));
            put(mapped, "updatedReplicas", deploymentStatus.get("updatedReplicas"));
            put(mapped, "unavailableReplicas", deploymentStatus.get("unavailableReplicas"));
            item.put("deploymentStatus", mapped);
        }

        List<Map<String, Object>> containers = new ArrayList<>();
        for (Object rawContainer : asList(raw.get("containers"))) {
            Map<String, Object> container = asMap(rawContainer);
            Map<String, Object> mapped = new LinkedHashMap<>();
            put(mapped, "name", text(container.get("name")));
            put(mapped, "image", text(container.get("image")));
            containers.add(mapped);
        }
        item.put("containers", containers);

        List<String> endpoints = new ArrayList<>();
        for (Object rawEndpoint : asList(raw.get("publicEndpoints"))) {
            if (endpoints.size() >= 3) {
                break;
            }
            Map<String, Object> endpoint = asMap(rawEndpoint);
            String address = text(endpoint.get("address"));
            if (address != null) {
                endpoints.add(address + ":" + firstNonNull(text(endpoint.get("port")), "?"));
            }
        }
        item.put("publicEndpoints", endpoints);
        item.put("canRedeploy", asMap(raw.get("actions")).containsKey("redeploy"));
        return item;
    }

    private static String containerState(Map<String, Object> state) {
        if (state.isEmpty()) {
            return null;
        }
        Map<String, Object> running = asMap(state.get("running"));
        if (!running.isEmpty()) {
            return "running" + (text(running.get("startedAt")) == null ? "" : " since " + text(running.get("startedAt")));
        }
        Map<String, Object> waiting = asMap(state.get("waiting"));
        if (!waiting.isEmpty()) {
            String reason = text(waiting.get("reason"));
            String message = text(waiting.get("message"));
            return "waiting" + (reason == null ? "" : " (" + reason + (message == null ? "" : ": " + message) + ")");
        }
        Map<String, Object> terminated = asMap(state.get("terminated"));
        if (!terminated.isEmpty()) {
            String reason = text(terminated.get("reason"));
            String code = text(terminated.get("exitCode"));
            return "terminated" + (reason == null ? "" : " (" + reason + ")") + (code == null ? "" : " exitCode=" + code);
        }
        return "unknown";
    }

    private static boolean matchesPod(Map<String, Object> raw, String keyword) {
        if (contains(raw.get("name"), keyword) || contains(raw.get("namespaceId"), keyword)
                || contains(raw.get("workloadId"), keyword) || contains(raw.get("nodeId"), keyword)) {
            return true;
        }
        for (Object rawContainer : asList(raw.get("containers"))) {
            Map<String, Object> container = asMap(rawContainer);
            if (contains(container.get("name"), keyword) || contains(container.get("image"), keyword)) {
                return true;
            }
        }
        return false;
    }

    private static boolean matchesWorkload(Map<String, Object> raw, String keyword) {
        return contains(raw.get("id"), keyword) || contains(raw.get("name"), keyword)
                || contains(raw.get("namespaceId"), keyword);
    }

    private static boolean contains(Object value, String keyword) {
        String text = text(value);
        return text != null && text.toLowerCase(Locale.ROOT).contains(keyword);
    }

    // ------------------------------------------------------------------ store

    private Map<String, Object> loadManifest(String logId) {
        logStore.cleanup();
        Path manifestPath = logStore.manifestFile(logId);
        if (!Files.isRegularFile(manifestPath)) {
            throw new IllegalStateException("结果文件不存在或已过期（" + logId
                    + "）。请重新执行 action=logs、log_collect 或 action=pod_exec。");
        }
        try {
            long age = System.currentTimeMillis() - Files.getLastModifiedTime(manifestPath).toMillis();
            if (age > LogStore.TTL_MILLIS) {
                logStore.delete(logId);
                throw new IllegalStateException("结果文件已超过 12 小时并清理（" + logId
                    + "）。请重新执行 action=logs、log_collect 或 action=pod_exec。");
            }
            return asMap(Json.parse(Files.readString(manifestPath, StandardCharsets.UTF_8)));
        } catch (IOException e) {
            throw new IllegalStateException("读取结果清单失败：" + e.getMessage());
        }
    }

    private PodLog inspectLogFile(Path path, String projectId, String namespace, String pod,
                                   String container, long bytes, boolean truncated, int previewLines)
            throws IOException {
        int lineCount = 0;
        PodLog podLog = new PodLog(projectId, namespace, pod, container, path,
                bytes, truncated, 0);
        List<String> tail = new ArrayList<>();
        try (BufferedReader reader = Files.newBufferedReader(path, StandardCharsets.UTF_8)) {
            String line;
            while ((line = reader.readLine()) != null) {
                lineCount++;
                String upper = line.toUpperCase(Locale.ROOT);
                if (upper.contains("ERROR") || upper.contains("FATAL")) {
                    podLog.errorCount++;
                } else if (upper.contains("WARN")) {
                    podLog.warnCount++;
                }
                if (line.length() > 1500) {
                    podLog.longLineCount++;
                }
                String timestamp = lineTimestampText(line);
                if (timestamp != null) {
                    if (podLog.firstTime == null) {
                        podLog.firstTime = timestamp;
                    }
                    podLog.lastTime = timestamp;
                }
                tail.add(truncateLine(line, 800));
                if (tail.size() > previewLines) {
                    tail.remove(0);
                }
            }
        }
        int used = 0;
        int cap = Math.max(1200, PREVIEW_CHAR_BUDGET);
        for (int i = tail.size() - 1; i >= 0; i--) {
            int cost = weightedLength(tail.get(i)) + 1;
            if (used + cost > cap) {
                break;
            }
            used += cost;
            podLog.preview.add(0, tail.get(i));
        }
        podLog.lineCount = lineCount;
        return podLog;
    }

    private Map<String, Object> findSection(Map<String, Object> manifest, String pod) {
        List<Map<String, Object>> pods = new ArrayList<>();
        for (Object raw : asList(manifest.get("pods"))) {
            pods.add(asMap(raw));
        }
        List<Map<String, Object>> matched = new ArrayList<>();
        for (Map<String, Object> item : pods) {
            String ref = text(item.get("ref"));
            String name = text(item.get("pod"));
            if (pod.equals(ref) || pod.equals(name)) {
                matched.add(item);
            }
        }
        if (matched.size() == 1) {
            return matched.get(0);
        }
        if (matched.size() > 1) {
            throw new IllegalArgumentException("Pod 名 " + pod + " 在多个命名空间存在，请用 namespace/pod 指定");
        }
        List<String> refs = new ArrayList<>();
        for (Map<String, Object> item : pods) {
            refs.add(String.valueOf(item.get("ref")));
        }
        throw new IllegalArgumentException("该日志中没有 Pod：" + pod + "。可用：" + String.join("，", refs));
    }

    private static String validateLogId(String logId) {
        if (logId == null || !LOG_ID.matcher(logId).matches()) {
            throw new IllegalArgumentException("logId/jobId 不合法：必须是 32 位十六进制字符串");
        }
        return logId;
    }

    private static final class LogStore {

        static final long TTL_MILLIS = 12L * 60 * 60 * 1000;
        static final long MAX_BYTES = 200L * 1024 * 1024;

        private final Path dir;
        private final boolean available;
        private final String unavailableReason;

        private LogStore(String configured) {
            Path path = null;
            boolean ok = false;
            String reason = null;
            try {
                path = configured == null || configured.isBlank()
                        ? Path.of(System.getProperty("java.io.tmpdir"), "xj-rancher-logs")
                        : Path.of(configured.trim());
                path = path.toAbsolutePath().normalize();
                Files.createDirectories(path);
                restrictPermissions(path, true);
                ok = Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS) && Files.isWritable(path);
                if (!ok) {
                    reason = "目录不可用或是符号链接";
                }
            } catch (IOException | RuntimeException e) {
                reason = "目录不可用、权限不足或是符号链接";
            }
            this.dir = path == null
                    ? Path.of(System.getProperty("java.io.tmpdir"), "xj-rancher-logs").toAbsolutePath().normalize()
                    : path;
            this.available = ok;
            this.unavailableReason = reason;
        }

        private Path resolve(String fileName) {
            Path resolved = dir.resolve(fileName).normalize();
            if (!resolved.startsWith(dir) || resolved.equals(dir)) {
                throw new IllegalArgumentException("非法的日志文件名");
            }
            return resolved;
        }

        private Path logFile(String logId) {
            Path regular = resolve(logId + ".log");
            if (Files.isRegularFile(regular, LinkOption.NOFOLLOW_LINKS)) {
                return regular;
            }
            Path captured = jobDir(logId).resolve("captured.log");
            if (Files.isRegularFile(captured, LinkOption.NOFOLLOW_LINKS)) {
                return captured;
            }
            throw new IllegalStateException("结果文件不存在或已过期（" + logId + "）");
        }

        private Path manifestFile(String logId) {
            Path regular = resolve(logId + ".json");
            if (Files.isRegularFile(regular, LinkOption.NOFOLLOW_LINKS)) {
                return regular;
            }
            Path jobManifest = jobDir(logId).resolve("manifest.json");
            if (Files.isRegularFile(jobManifest, LinkOption.NOFOLLOW_LINKS)) {
                return jobManifest;
            }
            return regular;
        }

        private LogFileIndex index(String logId) {
            try {
                Path logPath = logFile(logId);
                String name = logPath.getFileName().toString();
                Path indexPath = logPath.resolveSibling(name.substring(0, name.length() - 4) + ".idx");
                LogFileIndex index = LogFileIndex.open(logPath, indexPath);
                restrictPermissions(indexPath, false);
                return index;
            } catch (IOException e) {
                throw new IllegalStateException("日志索引不可用，请重试或重新采集", e);
            }
        }

        private Path jobDir(String jobId) {
            Path jobs = resolve("jobs");
            Path path = jobs.resolve(jobId).normalize();
            if (!path.startsWith(jobs) || !Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS)) {
                throw new IllegalStateException("日志任务不存在或已过期（" + jobId + "）");
            }
            return path;
        }

        private Path createJobDir(String jobId) throws IOException {
            requireAvailable();
            Path jobs = resolve("jobs");
            Files.createDirectories(jobs);
            restrictPermissions(jobs, true);
            Path path = jobs.resolve(jobId);
            Files.createDirectory(path);
            restrictPermissions(path, true);
            Files.createDirectory(path.resolve("shards"));
            restrictPermissions(path.resolve("shards"), true);
            return path;
        }

        private void requireAvailable() {
            if (!available) {
                throw new IllegalStateException("日志目录不可用：" + unavailableReason
                        + "。请检查 logStoreDir 配置与目录权限");
            }
        }

        private Written write(List<PodLog> pods) throws IOException {
            requireAvailable();
            String logId = newLogId();
            Path logPath = resolve(logId + ".log");
            List<Map<String, Object>> podMaps = new ArrayList<>();
            int totalLines = 0;
            try (OutputStream output = new BufferedOutputStream(Files.newOutputStream(logPath,
                    StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE))) {
                for (PodLog pod : pods) {
                    String ref = pod.namespace + "/" + pod.pod;
                    writeLine(output, "===== POD " + ref + " container="
                            + (pod.container == null ? "(default)" : pod.container) + " =====");
                    totalLines++;
                    int startLine = totalLines + 1;
                    try (InputStream input = Files.newInputStream(pod.path)) {
                        byte[] buffer = new byte[8192];
                        int read;
                        int lastByte = -1;
                        while ((read = input.read(buffer)) > 0) {
                            output.write(buffer, 0, read);
                            lastByte = buffer[read - 1] & 0xff;
                        }
                        if (lastByte >= 0 && lastByte != '\n') {
                            output.write('\n');
                        }
                    }
                    totalLines += pod.lineCount;
                    Map<String, Object> item = new LinkedHashMap<>();
                    item.put("ref", ref);
                    item.put("namespace", pod.namespace);
                    item.put("pod", pod.pod);
                    put(item, "container", pod.container);
                    item.put("projectId", pod.projectId);
                    item.put("startLine", startLine);
                    item.put("lineCount", pod.lineCount);
                    item.put("errors", pod.errorCount);
                    item.put("warns", pod.warnCount);
                    put(item, "firstTime", pod.firstTime);
                    put(item, "lastTime", pod.lastTime);
                    item.put("truncated", pod.truncated);
                    item.put("bytes", pod.bytes);
                    podMaps.add(item);
                }
            } catch (IOException | RuntimeException e) {
                deletePair(logPath);
                throw e;
            }
            LogFileIndex.open(logPath, logPath.resolveSibling(logId + ".idx"));
            restrictPermissions(logPath, false);
            restrictPermissions(logPath.resolveSibling(logId + ".idx"), false);
            long bytes = Files.size(logPath);
            Map<String, Object> manifest = new LinkedHashMap<>();
            manifest.put("logId", logId);
            manifest.put("createdAt", Instant.now().toString());
            manifest.put("kind", "logs");
            manifest.put("totalLines", totalLines);
            manifest.put("bytes", bytes);
            manifest.put("pods", podMaps);
            manifest.put("capturedFileComplete", true);
            manifest.put("sourceRotationUnknown", true);
            writeJsonAtomic(resolve(logId + ".json"), manifest);
            cleanup();
            return new Written(logId, totalLines, bytes);
        }

        private Written writeArtifact(String title, String ref, String namespace, String pod, String container,
                                      String projectId, List<String> lines, boolean truncated, String kind)
                throws IOException {
            requireAvailable();
            String logId = newLogId();
            Path logPath = resolve(logId + ".log");
            try (OutputStream output = new BufferedOutputStream(Files.newOutputStream(logPath,
                    StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE))) {
                writeLine(output, title);
                for (String line : lines) {
                    writeLine(output, line);
                }
            } catch (IOException | RuntimeException e) {
                deletePair(logPath);
                throw e;
            }
            LogFileIndex.open(logPath, logPath.resolveSibling(logId + ".idx"));
            restrictPermissions(logPath, false);
            restrictPermissions(logPath.resolveSibling(logId + ".idx"), false);
            long bytes = Files.size(logPath);
            Map<String, Object> section = new LinkedHashMap<>();
            section.put("ref", ref);
            put(section, "namespace", namespace);
            put(section, "pod", pod);
            put(section, "container", container);
            put(section, "projectId", projectId);
            section.put("startLine", 2);
            section.put("lineCount", lines.size());
            section.put("truncated", truncated);
            section.put("bytes", bytes);
            Map<String, Object> manifest = new LinkedHashMap<>();
            manifest.put("logId", logId);
            manifest.put("createdAt", Instant.now().toString());
            manifest.put("kind", kind);
            manifest.put("title", title);
            manifest.put("totalLines", lines.size() + 1);
            manifest.put("bytes", bytes);
            manifest.put("pods", List.of(section));
            manifest.put("capturedFileComplete", true);
            manifest.put("sourceRotationUnknown", true);
            writeJsonAtomic(resolve(logId + ".json"), manifest);
            cleanup();
            return new Written(logId, lines.size() + 1, bytes);
        }

        private PullTarget beginPull() throws IOException {
            requireAvailable();
            String logId = newLogId();
            Path logPath = resolve(logId + ".log");
            OutputStream output = new BufferedOutputStream(Files.newOutputStream(logPath,
                    StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE));
            return new PullTarget(logId, logPath, output);
        }

        private Written finishPull(PullTarget target, String title, String ref, String namespace, String pod,
                                   String container, String projectId, String path, StreamExecResult exec,
                                   int timeoutSeconds, long maxBytes) throws IOException {
            try {
                target.output().close();
            } catch (IOException e) {
                deletePair(target.logPath());
                throw e;
            }
            Path indexPath = target.logPath().resolveSibling(target.logId() + ".idx");
            int totalLines;
            try {
                totalLines = LogFileIndex.open(target.logPath(), indexPath).lineCount();
            } catch (IOException | RuntimeException e) {
                deletePair(target.logPath());
                throw e;
            }
            restrictPermissions(target.logPath(), false);
            restrictPermissions(indexPath, false);
            long bytes = Files.size(target.logPath());
            if (bytes != exec.stdoutBytes()) {
                deletePair(target.logPath());
                throw new IOException("容器文件落盘字节数不一致：" + bytes + " != " + exec.stdoutBytes());
            }
            Map<String, Object> section = new LinkedHashMap<>();
            section.put("ref", ref);
            put(section, "namespace", namespace);
            put(section, "pod", pod);
            put(section, "container", container);
            put(section, "projectId", projectId);
            section.put("sourcePath", path);
            section.put("startLine", 1);
            section.put("lineCount", totalLines);
            section.put("bytes", bytes);
            section.put("truncated", false);
            Map<String, Object> execInfo = new LinkedHashMap<>();
            put(execInfo, "status", exec.status());
            put(execInfo, "message", exec.statusMessage());
            execInfo.put("stderrBytes", exec.stderr().length);
            execInfo.put("timeoutSeconds", timeoutSeconds);
            execInfo.put("maxBytes", maxBytes);
            Map<String, Object> requestedRange = new LinkedHashMap<>();
            requestedRange.put("sourcePath", path);
            requestedRange.put("pullMode", "streaming-exec-cat");
            requestedRange.put("timeoutSeconds", timeoutSeconds);
            requestedRange.put("maxBytes", maxBytes);
            Map<String, Object> manifest = new LinkedHashMap<>();
            manifest.put("logId", target.logId());
            manifest.put("createdAt", Instant.now().toString());
            manifest.put("finishedAt", Instant.now().toString());
            manifest.put("kind", "file_pull");
            manifest.put("title", title);
            manifest.put("totalLines", totalLines);
            manifest.put("bytes", bytes);
            manifest.put("pods", List.of(section));
            manifest.put("capturedFileComplete", true);
            manifest.put("apiVisibleComplete", true);
            manifest.put("partial", false);
            manifest.put("sourceSha256", sha256(target.logPath()));
            manifest.put("sourceRotationUnknown", true);
            manifest.put("exec", execInfo);
            manifest.put("requestedRange", requestedRange);
            writeJsonAtomic(resolve(target.logId() + ".json"), manifest);
            cleanup();
            return new Written(target.logId(), totalLines, bytes);
        }

        private void abortPull(PullTarget target) {
            try {
                target.output().close();
            } catch (IOException ignored) {
            }
            deletePair(target.logPath());
        }

        private record PullTarget(String logId, Path logPath, OutputStream output) {
        }

        private static void writeLine(OutputStream output, String line) throws IOException {
            output.write((line + "\n").getBytes(StandardCharsets.UTF_8));
        }

        private void delete(String logId) {
            Path regular = resolve(logId + ".log");
            if (Files.exists(regular, LinkOption.NOFOLLOW_LINKS)) {
                deletePair(regular);
                return;
            }
            Path jobs = resolve("jobs");
            Path job = jobs.resolve(logId);
            if (Files.isDirectory(job, LinkOption.NOFOLLOW_LINKS) && !jobLocked(job)) {
                try {
                    deleteTree(job);
                } catch (IOException ignored) {
                }
            }
        }

        private void deletePair(Path logPath) {
            deleteQuietly(logPath);
            deleteQuietly(indexSibling(logPath));
            deleteQuietly(manifestSibling(logPath));
        }

        private static Path indexSibling(Path logPath) {
            String name = logPath.getFileName().toString();
            String base = name.endsWith(".log") ? name.substring(0, name.length() - 4) : name;
            return logPath.resolveSibling(base + ".idx");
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
            Path jobs = resolve("jobs");
            if (Files.isDirectory(jobs, LinkOption.NOFOLLOW_LINKS)) {
                try (Stream<Path> stream = Files.list(jobs)) {
                    for (Path job : stream.filter(path -> Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS)).toList()) {
                        if (jobLocked(job)) {
                            continue;
                        }
                        logs.add(job);
                    }
                } catch (IOException ignored) {
                    // 清理失败不影响主流程
                }
            }
            logs.sort(Comparator.comparingLong(LogStore::modified));

            long now = System.currentTimeMillis();
            List<Path> alive = new ArrayList<>();
            for (Path log : logs) {
                long lastModified = modified(log);
                long created = isJob(log) ? jobCreated(log) : lastModified;
                if ((isJob(log) && now - created > COLLECT_MAX_LIFETIME_MILLIS)
                        || now - lastModified > TTL_MILLIS) {
                    deleteLogFile(log);
                } else {
                    alive.add(log);
                }
            }
            long total = 0;
            for (Path log : alive) {
                total += entrySize(log);
            }
            Iterator<Path> iterator = alive.iterator();
            while (iterator.hasNext() && total > MAX_BYTES) {
                Path log = iterator.next();
                total -= entrySize(log);
                deleteLogFile(log);
            }
        }

        private void deleteLogFile(Path log) {
            try {
                if (isJob(log)) {
                    deleteTree(log);
                } else {
                    deletePair(log);
                }
            } catch (IOException ignored) {
            }
        }

        private static boolean isJob(Path path) {
            return path.getParent() != null && "jobs".equals(path.getParent().getFileName().toString());
        }

        private static long jobCreated(Path job) {
            try {
                return parseInstant(text(readJson(job.resolve("request.json")).get("createdAt")),
                        Instant.ofEpochMilli(modified(job))).toEpochMilli();
            } catch (IOException | RuntimeException e) {
                return modified(job);
            }
        }

        private static long entrySize(Path log) {
            if (isJob(log)) {
                try (Stream<Path> stream = Files.walk(log.getParent())) {
                    return stream.filter(Files::isRegularFile).mapToLong(LogStore::size).sum();
                } catch (IOException e) {
                    return size(log);
                }
            }
            return size(log) + size(indexSibling(log)) + size(manifestSibling(log));
        }

        private static boolean jobLocked(Path job) {
            Path lockPath = job.resolve("job.lock");
            if (!Files.isRegularFile(lockPath, LinkOption.NOFOLLOW_LINKS)) {
                return false;
            }
            try (FileChannel channel = FileChannel.open(lockPath, StandardOpenOption.WRITE);
                 FileLock lock = channel.tryLock()) {
                return lock == null;
            } catch (IOException | RuntimeException e) {
                return true;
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
                return Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS) ? Files.size(path) : 0L;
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

        private record Written(String logId, int totalLines, long bytes) {
        }
    }

    private static final class PodLog {
        final String projectId;
        final String namespace;
        final String pod;
        final String container;
        final Path path;
        final long bytes;
        final boolean truncated;
        int lineCount;
        final List<String> preview = new ArrayList<>();
        int errorCount;
        int warnCount;
        int longLineCount;
        String firstTime;
        String lastTime;

        PodLog(String projectId, String namespace, String pod, String container, Path path,
               long bytes, boolean truncated, int lineCount) {
            this.projectId = projectId;
            this.namespace = namespace;
            this.pod = pod;
            this.container = container;
            this.path = path;
            this.bytes = bytes;
            this.truncated = truncated;
            this.lineCount = lineCount;
        }
    }

    private static final class LogFileIndex {
        private static final byte[] MAGIC = "RJIDX001".getBytes(StandardCharsets.US_ASCII);
        private final Path logPath;
        private final Path indexPath;
        private final int lineCount;

        private LogFileIndex(Path logPath, Path indexPath, int lineCount) {
            this.logPath = logPath;
            this.indexPath = indexPath;
            this.lineCount = lineCount;
        }

        private static LogFileIndex open(Path logPath) throws IOException {
            String name = logPath.getFileName().toString();
            return open(logPath, logPath.resolveSibling(name.substring(0, name.length() - 4) + ".idx"));
        }

        private static LogFileIndex open(Path logPath, Path indexPath) throws IOException {
            if (valid(indexPath, logPath)) {
                try (RandomAccessFile index = new RandomAccessFile(indexPath.toFile(), "r")) {
                    index.seek(24);
                    return new LogFileIndex(logPath, indexPath, (int) index.readLong());
                }
            }
            int count = build(logPath, indexPath);
            return new LogFileIndex(logPath, indexPath, count);
        }

        private static boolean valid(Path indexPath, Path logPath) {
            if (!Files.isRegularFile(indexPath, LinkOption.NOFOLLOW_LINKS)
                    || !Files.isRegularFile(logPath, LinkOption.NOFOLLOW_LINKS)) {
                return false;
            }
            try (RandomAccessFile index = new RandomAccessFile(indexPath.toFile(), "r")) {
                byte[] magic = new byte[8];
                if (index.read(magic) != 8 || !Arrays.equals(magic, MAGIC)) {
                    return false;
                }
                return index.readLong() == Files.size(logPath)
                        && index.readLong() == Files.getLastModifiedTime(logPath).toMillis();
            } catch (IOException e) {
                return false;
            }
        }

        private static int build(Path logPath, Path indexPath) throws IOException {
            Path temp = Files.createTempFile(logPath.getParent(), "rancher-index-", ".part");
            int count = 0;
            try {
                long fileSize = Files.size(logPath);
                long modified = Files.getLastModifiedTime(logPath).toMillis();
                try (InputStream input = Files.newInputStream(logPath);
                     OutputStream output = new BufferedOutputStream(Files.newOutputStream(temp,
                             StandardOpenOption.WRITE, StandardOpenOption.TRUNCATE_EXISTING))) {
                    output.write(MAGIC);
                    writeLong(output, fileSize);
                    writeLong(output, modified);
                    writeLong(output, 0L);
                    byte[] buffer = new byte[8192];
                    long offset = 0;
                    long lineStart = 0;
                    int read;
                    while ((read = input.read(buffer)) > 0) {
                        for (int i = 0; i < read; i++) {
                            if (buffer[i] == '\n') {
                                writeLong(output, lineStart);
                                writeLong(output, offset - lineStart);
                                count++;
                                lineStart = offset + 1;
                            }
                            offset++;
                        }
                    }
                    if (lineStart < fileSize) {
                        writeLong(output, lineStart);
                        writeLong(output, fileSize - lineStart);
                        count++;
                    }
                }
                try (RandomAccessFile index = new RandomAccessFile(temp.toFile(), "rw")) {
                    index.seek(24);
                    index.writeLong(count);
                }
                try {
                    Files.move(temp, indexPath, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
                } catch (java.nio.file.AtomicMoveNotSupportedException e) {
                    Files.move(temp, indexPath, StandardCopyOption.REPLACE_EXISTING);
                }
                return count;
            } finally {
                deleteQuietly(temp);
            }
        }

        private int lineCount() {
            return lineCount;
        }

        private String readLine(Path path, int lineNumber) {
            if (lineNumber < 1 || lineNumber > lineCount) {
                throw new IllegalArgumentException("lineNumber 超出范围，totalLines=" + lineCount);
            }
            try (RandomAccessFile index = new RandomAccessFile(indexPath.toFile(), "r");
                 RandomAccessFile log = new RandomAccessFile(path.toFile(), "r")) {
                index.seek(32L + (long) (lineNumber - 1) * 16);
                long offset = index.readLong();
                long length = index.readLong();
                if (length > 64L * 1024 * 1024) {
                    throw new IllegalStateException("单行超过 64MB，无法在内存中展示");
                }
                byte[] bytes = new byte[(int) length];
                log.seek(offset);
                log.readFully(bytes);
                String line = new String(bytes, StandardCharsets.UTF_8);
                return line.endsWith("\r") ? line.substring(0, line.length() - 1) : line;
            } catch (IOException e) {
                throw new IllegalStateException("读取索引日志失败，请重试或重新采集", e);
            }
        }

        private LineSlice readSlice(Path path, int lineNumber, int charOffset, int maxChars) {
            if (lineNumber < 1 || lineNumber > lineCount) {
                throw new IllegalArgumentException("lineNumber 超出范围，totalLines=" + lineCount);
            }
            try (RandomAccessFile index = new RandomAccessFile(indexPath.toFile(), "r");
                 FileChannel channel = FileChannel.open(path, StandardOpenOption.READ)) {
                index.seek(32L + (long) (lineNumber - 1) * 16);
                long offset = index.readLong();
                channel.position(offset);
                StringBuilder chars = new StringBuilder();
                int total = 0;
                int endOffset = charOffset;
                int budget = READ_CHAR_BUDGET;
                boolean budgetLimited = false;
                try (BufferedReader reader = new BufferedReader(new InputStreamReader(
                        Channels.newInputStream(channel), StandardCharsets.UTF_8))) {
                    int current;
                    while ((current = reader.read()) >= 0 && current != '\n') {
                        if (current == '\r') {
                            reader.mark(1);
                            int next = reader.read();
                            if (next == '\n') {
                                break;
                            }
                            reader.reset();
                        }
                        int currentOffset = total++;
                        if (currentOffset < charOffset) {
                            continue;
                        }
                        int cost = current < 128 ? 1 : 3;
                        if (chars.length() >= maxChars || cost > budget) {
                            budgetLimited = true;
                            continue;
                        }
                        chars.append((char) current);
                        budget -= cost;
                        endOffset = currentOffset + 1;
                    }
                }
                return new LineSlice(chars.toString(), total, endOffset, endOffset < total, budgetLimited);
            } catch (IOException e) {
                throw new IllegalStateException("读取索引日志失败，请重试或重新采集", e);
            }
        }

        private static void writeLong(OutputStream output, long value) throws IOException {
            byte[] bytes = new byte[8];
            for (int i = 7; i >= 0; i--) {
                bytes[i] = (byte) (value & 0xff);
                value >>>= 8;
            }
            output.write(bytes);
        }
    }

    private record LineSlice(String chars, int totalChars, int endOffset, boolean hasMore, boolean budgetLimited) {
    }

    private record ResolvedPod(String projectId, String namespace, String pod, List<String> containers) {
        String ref() {
            return namespace + "/" + pod;
        }
    }

    private record HttpResponse(int status, String body, boolean truncated) {
    }

    private record LogDownload(long bytes, boolean complete, boolean truncated) {
    }

    private record ExecResult(byte[] stdout, byte[] stderr, String statusMessage, String status,
                              boolean timedOut, boolean truncated) {
    }

    private record StreamExecResult(byte[] stderr, String statusMessage, String status,
                                    boolean timedOut, boolean truncated, long stdoutBytes) {
    }

    private record ExecSession(WebSocket socket, ExecListener listener) {
    }

    // ------------------------------------------------------------------- http

    private Http http() {
        String base = requireServerUrl();
        String authToken = token;
        if (authToken == null) {
            throw new IllegalStateException("未配置 Rancher API Token：请在插件管理 > 配置中填写 token");
        }
        return new Http(base, authToken, insecureSkipTlsVerify);
    }

    private String requireServerUrl() {
        String raw = serverUrl;
        if (raw == null) {
            throw new IllegalStateException("未配置 Rancher 地址：请在插件管理 > 配置中填写 serverUrl");
        }
        while (raw.endsWith("/")) {
            raw = raw.substring(0, raw.length() - 1);
        }
        try {
            URI uri = URI.create(raw);
            String scheme = uri.getScheme();
            if (uri.getHost() == null
                    || !("http".equalsIgnoreCase(scheme) || "https".equalsIgnoreCase(scheme))) {
                throw new IllegalArgumentException();
            }
        } catch (IllegalArgumentException e) {
            throw new IllegalStateException("serverUrl 必须是 http(s) 地址，例如 https://rancher.example.com");
        }
        return raw;
    }

    private final class Http {

        private final String base;
        private final String token;
        private final boolean insecure;

        private Http(String base, String token, boolean insecure) {
            this.base = base;
            this.token = token;
            this.insecure = insecure;
        }

        private HttpResponse get(String pathAndQuery, int timeoutSeconds) {
            return send("GET", pathAndQuery, null, timeoutSeconds);
        }

        private LogDownload downloadLog(String pathAndQuery, Path target, int byteLimit, long deadline) {
            HttpURLConnection connection = null;
            long bytes = 0;
            long expectedBytes = -1;
            boolean complete = false;
            boolean truncated = false;
            try {
                long remaining = (deadline - System.nanoTime()) / 1_000_000L;
                if (remaining < 500) {
                    throw new ApiException(0, "日志采集时间预算已用尽");
                }
                URI uri = URI.create(base + pathAndQuery);
                connection = (HttpURLConnection) uri.toURL().openConnection();
                if (connection instanceof HttpsURLConnection https && insecure && TRUST_ALL != null) {
                    https.setSSLSocketFactory(TRUST_ALL.getSocketFactory());
                    https.setHostnameVerifier(TRUST_ALL_HOSTS);
                }
                connection.setRequestMethod("GET");
                connection.setInstanceFollowRedirects(false);
                connection.setConnectTimeout((int) Math.min(remaining, requestTimeoutMillis()));
                connection.setReadTimeout((int) Math.min(remaining, requestTimeoutMillis()));
                connection.setRequestProperty("Authorization", "Bearer " + token);
                // Rancher 的 K8s 代理只接受 json/yaml/protobuf，声明 text/plain 会直接 406；响应体本身仍是纯文本
                connection.setRequestProperty("Accept", "application/json");
                connection.setRequestProperty("Accept-Encoding", "identity");
                connection.setRequestProperty("User-Agent", USER_AGENT);
                int status = connection.getResponseCode();
                if (status < 200 || status >= 300) {
                    InputStream error = connection.getErrorStream();
                    String body = error == null ? "" : new String(error.readNBytes(16 * 1024), StandardCharsets.UTF_8);
                    HttpResponse response = new HttpResponse(status, body, false);
                    check(response, "读取 Pod 日志");
                }
                expectedBytes = connection.getHeaderFieldLong("Content-Length", -1);
                try (InputStream input = connection.getInputStream();
                     OutputStream output = new BufferedOutputStream(Files.newOutputStream(target,
                             StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING,
                             StandardOpenOption.WRITE))) {
                    restrictPermissions(target, false);
                    byte[] buffer = new byte[8192];
                    int read;
                    while ((read = input.read(buffer)) > 0) {
                        if (System.nanoTime() >= deadline) {
                            break;
                        }
                        int allowed = (int) Math.min(read, byteLimit - bytes);
                        if (allowed > 0) {
                            output.write(buffer, 0, allowed);
                            bytes += allowed;
                        }
                        if (allowed < read || bytes >= byteLimit) {
                            truncated = true;
                            break;
                        }
                    }
                    complete = System.nanoTime() < deadline;
                    // kubelet 常见的 512KiB 截断不会带响应头，触边时按部分结果保守处理。
                    if (!truncated && bytes == 512L * 1024) {
                        truncated = true;
                    }
                }
                if (expectedBytes >= 0 && bytes < expectedBytes) {
                    complete = false;
                }
                return new LogDownload(bytes, complete, truncated);
            } catch (ApiException e) {
                throw e;
            } catch (IOException e) {
                return new LogDownload(bytes, false, truncated);
            } finally {
                if (connection != null) {
                    connection.disconnect();
                }
            }
        }

        private int requestTimeoutMillis() {
            return requestTimeoutSeconds * 1000;
        }

        private HttpResponse send(String method, String pathAndQuery, String body, int timeoutSeconds) {
            HttpURLConnection connection = null;
            try {
                URI uri = URI.create(base + pathAndQuery);
                connection = (HttpURLConnection) uri.toURL().openConnection();
                if (connection instanceof HttpsURLConnection https && insecure && TRUST_ALL != null) {
                    https.setSSLSocketFactory(TRUST_ALL.getSocketFactory());
                    https.setHostnameVerifier(TRUST_ALL_HOSTS);
                }
                connection.setRequestMethod(method);
                connection.setInstanceFollowRedirects(false);
                connection.setConnectTimeout(timeoutSeconds * 1000);
                connection.setReadTimeout(timeoutSeconds * 1000);
                connection.setRequestProperty("Authorization", "Bearer " + token);
                connection.setRequestProperty("Accept", "application/json");
                connection.setRequestProperty("Accept-Encoding", "identity");
                connection.setRequestProperty("User-Agent", USER_AGENT);
                if (body != null) {
                    byte[] payload = body.getBytes(StandardCharsets.UTF_8);
                    connection.setDoOutput(true);
                    connection.setRequestProperty("Content-Type", "application/json");
                    connection.setFixedLengthStreamingMode(payload.length);
                    try (OutputStream output = connection.getOutputStream()) {
                        output.write(payload);
                    }
                }

                int status = connection.getResponseCode();
                InputStream stream = status >= 400 ? connection.getErrorStream() : connection.getInputStream();
                StringBuilder text = new StringBuilder();
                boolean truncated = false;
                if (stream != null) {
                    try (InputStream input = stream; Reader reader = new InputStreamReader(input, StandardCharsets.UTF_8)) {
                        char[] buffer = new char[8192];
                        int total = 0;
                        int read;
                        while ((read = reader.read(buffer)) > 0) {
                            if (total + read > MAX_RESPONSE_CHARS) {
                                text.append(buffer, 0, Math.max(0, MAX_RESPONSE_CHARS - total));
                                truncated = true;
                                break;
                            }
                            text.append(buffer, 0, read);
                            total += read;
                        }
                    }
                }
                return new HttpResponse(status, text.toString(), truncated);
            } catch (IOException e) {
                throw new ApiException(0, "连接 Rancher 失败：" + safeMessage(e));
            } finally {
                if (connection != null) {
                    connection.disconnect();
                }
            }
        }

        private String safeMessage(Exception e) {
            String message = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
            return message.replace(token, "***").replace('\n', ' ').replace('\r', ' ');
        }
    }

    /**
     * K8s exec 的 WebSocket 流：v4/v5 协议每条消息首字节是通道号（1=stdout，2=stderr，3=状态 JSON），
     * 老协议 channel.k8s.io 没有通道前缀，全部按 stdout 处理。
     */
    private static final class ExecListener implements WebSocket.Listener {

        private final long stdoutLimit;
        private final int stderrLimit;
        private final ByteArrayOutputStream stdoutBuffer;
        private final OutputStream stdout;
        private final ByteArrayOutputStream stderr = new ByteArrayOutputStream();
        private final ByteArrayOutputStream pending = new ByteArrayOutputStream();
        private final CountDownLatch closed = new CountDownLatch(1);
        private volatile String status;
        private volatile String statusMessage;
        private volatile Throwable error;
        private volatile boolean truncated;
        private volatile long stdoutBytes;
        private final boolean multiplexed;

        private ExecListener(int stdoutLimit, int stderrLimit, boolean multiplexed) {
            this(new ByteArrayOutputStream(), stdoutLimit, stderrLimit, multiplexed);
        }

        private ExecListener(OutputStream stdout, long stdoutLimit, int stderrLimit, boolean multiplexed) {
            this.stdout = stdout;
            this.stdoutBuffer = stdout instanceof ByteArrayOutputStream buffer ? buffer : null;
            this.stdoutLimit = stdoutLimit;
            this.stderrLimit = stderrLimit;
            this.multiplexed = multiplexed;
        }

        @Override
        public void onOpen(WebSocket webSocket) {
            webSocket.request(1);
        }

        @Override
        public CompletionStage<?> onBinary(WebSocket webSocket, ByteBuffer data, boolean last) {
            byte[] chunk = new byte[data.remaining()];
            data.get(chunk);
            if (!last) {
                pending.write(chunk, 0, chunk.length);
                webSocket.request(1);
                return null;
            }
            if (pending.size() > 0) {
                pending.write(chunk, 0, chunk.length);
                chunk = pending.toByteArray();
                pending.reset();
            }
            if (chunk.length > 0) {
                if (!multiplexed) {
                    appendStdout(chunk, 0, chunk.length);
                } else {
                    int channel = chunk[0] & 0xff;
                    if (channel == 1) {
                        appendStdout(chunk, 1, chunk.length - 1);
                    } else if (channel == 2) {
                        append(stderr, chunk, 1, chunk.length, stderrLimit);
                    } else if (channel == 3) {
                        handleStatus(new String(chunk, 1, chunk.length - 1, StandardCharsets.UTF_8));
                    }
                }
            }
            webSocket.request(1);
            return null;
        }

        @Override
        public CompletionStage<?> onText(WebSocket webSocket, CharSequence data, boolean last) {
            byte[] chunk = data.toString().getBytes(StandardCharsets.UTF_8);
            appendStdout(chunk, 0, chunk.length);
            webSocket.request(1);
            return null;
        }

        @Override
        public CompletionStage<?> onClose(WebSocket webSocket, int statusCode, String reason) {
            closed.countDown();
            return null;
        }

        @Override
        public void onError(WebSocket webSocket, Throwable throwable) {
            this.error = throwable;
            closed.countDown();
        }

        private void appendStdout(byte[] chunk, int offset, int length) {
            if (truncated) {
                return;
            }
            int available = (int) Math.min(Integer.MAX_VALUE, stdoutLimit - stdoutBytes);
            if (length > available) {
                writeStdout(chunk, offset, Math.max(0, available));
                truncated = true;
                return;
            }
            writeStdout(chunk, offset, length);
        }

        private void writeStdout(byte[] chunk, int offset, int length) {
            if (length <= 0) {
                return;
            }
            try {
                stdout.write(chunk, offset, length);
            } catch (IOException e) {
                throw new UncheckedIOException("写入 exec 输出失败", e);
            }
            stdoutBytes += length;
        }

        private void append(ByteArrayOutputStream target, byte[] chunk, int offset, int length, int limit) {
            if (truncated) {
                return;
            }
            int available = limit - target.size();
            int count = length - offset;
            if (count > available) {
                target.write(chunk, offset, Math.max(0, available));
                truncated = true;
                return;
            }
            target.write(chunk, offset, count);
        }

        private void handleStatus(String json) {
            try {
                Map<String, Object> root = asMap(Json.parse(json));
                this.status = text(root.get("status"));
                this.statusMessage = firstNonNull(text(root.get("message")), text(root.get("reason")));
            } catch (RuntimeException e) {
                this.statusMessage = truncateLine(json, 300);
            }
        }

        private boolean await(int seconds) throws InterruptedException {
            return closed.await(seconds, TimeUnit.SECONDS);
        }

        private byte[] stdout() {
            return stdoutBuffer == null ? new byte[0] : stdoutBuffer.toByteArray();
        }

        private long stdoutBytes() {
            return stdoutBytes;
        }

        private byte[] stderr() {
            return stderr.toByteArray();
        }

        private String status() {
            return status;
        }

        private String statusMessage() {
            return statusMessage;
        }

        private Throwable error() {
            return error;
        }

        private boolean truncated() {
            return truncated;
        }
    }

    private static final class ApiException extends RuntimeException {
        private static final long serialVersionUID = 1L;
        final int status;

        ApiException(int status, String message) {
            super(message);
            this.status = status;
        }
    }

    private static SSLContext trustAllContext() {
        try {
            TrustManager[] trustManagers = {new X509TrustManager() {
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
            }};
            SSLContext context = SSLContext.getInstance("TLS");
            context.init(null, trustManagers, new SecureRandom());
            return context;
        } catch (Exception e) {
            return null;
        }
    }

    // ---------------------------------------------------------------- helpers

    private void check(HttpResponse response, String what) {
        if (response.status >= 200 && response.status < 300) {
            return;
        }
        if (response.status == 301 || response.status == 302 || response.status == 303
                || response.status == 307 || response.status == 308) {
            throw new ApiException(response.status, "Rancher 返回重定向（HTTP " + response.status
                    + "），插件拒绝跟随。请检查 serverUrl 是否正确。");
        }
        String detail = apiMessage(response.body);
        if (response.status == 401) {
            throw new ApiException(401, "认证失败（401）：Token 无效或已过期，请更新插件配置中的 token");
        }
        if (response.status == 403) {
            throw new ApiException(403, "无权限（403）：" + what
                    + "。请检查 Token 的 RBAC 角色、项目可见性与命名空间权限。");
        }
        if (response.status == 404) {
            throw new ApiException(404, "未找到（404）：" + what + "。");
        }
        if (response.status == 429) {
            throw new ApiException(429, "Rancher 限流（429），请稍后重试。");
        }
        throw new ApiException(response.status, "Rancher 请求失败（HTTP " + response.status + "）：" + detail);
    }

    private String apiMessage(String body) {
        String fallback = truncateLine(redact(body == null ? "" : body.strip()), 300);
        if (body == null || body.isBlank()) {
            return "无响应内容";
        }
        try {
            Map<String, Object> root = asMap(Json.parse(body));
            String message = firstNonNull(text(root.get("message")), text(root.get("error")),
                    text(root.get("detail")));
            if (message != null) {
                return truncateLine(redact(message), 300);
            }
        } catch (RuntimeException ignored) {
            // 非 JSON 错误体按原文返回
        }
        return fallback.isEmpty() ? "无响应内容" : fallback;
    }

    private String redact(String message) {
        if (message == null) {
            return "";
        }
        String result = message;
        if (token != null && token.length() >= 4) {
            result = result.replace(token, "***");
        }
        return result;
    }

    private String optionalProjectId(Map<String, Object> args) {
        String projectId = text(args.get("projectId"));
        if (projectId == null) {
            projectId = defaultProjectId;
        }
        if (projectId == null) {
            return null;
        }
        projectId = projectId.trim();
        if (!PROJECT_ID.matcher(projectId).matches() || projectId.contains("..")) {
            throw new IllegalArgumentException("projectId/defaultProjectId 格式不正确，应为 local:p-xxxxx");
        }
        return projectId;
    }

    private static int limit(Map<String, Object> args, int defaultValue) {
        return clamp(intValue(args.get("limit"), defaultValue), 1, 100);
    }

    private static Integer optionalInt(Object value, int min, int max) {
        if (value == null) {
            return null;
        }
        return clamp(intValue(value, min), min, max);
    }

    private static String optionalNamespace(String value) {
        if (value == null) {
            return null;
        }
        String namespace = value.trim();
        validateNamespace(namespace);
        return namespace;
    }

    private static String optionalContainer(String value) {
        if (value == null) {
            return null;
        }
        String container = value.trim();
        if (!CONTAINER.matcher(container).matches()) {
            throw new IllegalArgumentException("container 名称不合法：" + container);
        }
        return container;
    }

    private static void validateNamespace(String namespace) {
        if (namespace == null || !NAMESPACE.matcher(namespace).matches()) {
            throw new IllegalArgumentException("namespace 不合法：" + namespace);
        }
    }

    private static void validatePodName(String pod) {
        if (pod == null || !POD_NAME.matcher(pod).matches() || pod.contains("..")) {
            throw new IllegalArgumentException("Pod 名不合法：" + pod);
        }
    }

    private static List<String> podNames(Map<String, Object> args) {
        Object raw = args.get("podNames");
        List<String> refs = new ArrayList<>();
        if (raw instanceof Iterable<?> iterable) {
            for (Object item : iterable) {
                String ref = text(item);
                if (ref != null) {
                    refs.add(ref);
                }
            }
        } else {
            String ref = text(raw);
            if (ref != null) {
                refs.add(ref);
            }
        }
        refs = new ArrayList<>(new LinkedHashSet<>(refs));
        if (refs.isEmpty()) {
            throw new IllegalArgumentException("logs 需要 podNames（1-5 个 Pod，支持 \"namespace/pod\"）");
        }
        if (refs.size() > 5) {
            throw new IllegalArgumentException("logs 一次最多拉取 5 个 Pod，请分批查询");
        }
        return refs;
    }

    private static String k8sPodBase(ResolvedPod pod) {
        return "/k8s/clusters/" + path(clusterIdOf(pod.projectId))
                + "/api/v1/namespaces/" + path(pod.namespace) + "/pods/" + path(pod.pod);
    }

    private static String clusterIdOf(String projectId) {
        if (projectId == null) {
            return "";
        }
        int index = projectId.indexOf(':');
        return index > 0 ? projectId.substring(0, index) : projectId;
    }

    private static String namespaceOf(Map<String, Object> raw) {
        String namespace = text(raw.get("namespaceId"));
        if (namespace == null) {
            namespace = namespaceFromId(text(raw.get("id")));
        }
        return namespace;
    }

    private static String namespaceFromId(String id) {
        if (id == null) {
            return null;
        }
        int index = id.lastIndexOf(':');
        return index > 0 ? id.substring(0, index) : null;
    }

    private static List<String> containerNames(Map<String, Object> raw) {
        List<String> names = new ArrayList<>();
        for (Object rawContainer : asList(raw.get("containers"))) {
            String name = text(asMap(rawContainer).get("name"));
            if (name != null) {
                names.add(name);
            }
        }
        return names;
    }

    private static String nextMarker(Map<String, Object> root) {
        Map<String, Object> pagination = asMap(root.get("pagination"));
        String next = text(pagination.get("next"));
        if (next == null || next.isBlank()) {
            return null;
        }
        if (next.startsWith("http://") || next.startsWith("https://") || next.startsWith("/")) {
            int index = next.indexOf("marker=");
            if (index < 0) {
                return null;
            }
            String value = next.substring(index + "marker=".length());
            int amp = value.indexOf('&');
            if (amp >= 0) {
                value = value.substring(0, amp);
            }
            try {
                return URLDecoder.decode(value, StandardCharsets.UTF_8);
            } catch (IllegalArgumentException e) {
                return value;
            }
        }
        return next;
    }

    private static String newLogId() {
        byte[] bytes = new byte[16];
        new SecureRandom().nextBytes(bytes);
        StringBuilder value = new StringBuilder(32);
        for (byte current : bytes) {
            value.append(HEX[(current >>> 4) & 0x0f]).append(HEX[current & 0x0f]);
        }
        return value.toString().toLowerCase(Locale.ROOT);
    }

    private static void writeJsonAtomic(Path target, Object value) throws IOException {
        Path parent = target.getParent();
        Files.createDirectories(parent);
        Path temp = target.resolveSibling(target.getFileName() + ".part");
        deleteQuietly(temp);
        try {
            Files.writeString(temp, Json.stringify(value), StandardCharsets.UTF_8,
                    StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE);
            moveAtomic(temp, target);
            restrictPermissions(target, false);
        } finally {
            deleteQuietly(temp);
        }
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> readJson(Path path) throws IOException {
        if (Files.size(path) > 4L * 1024 * 1024) {
            throw new IOException("任务元数据文件异常：过大");
        }
        Object parsed = Json.parse(Files.readString(path, StandardCharsets.UTF_8));
        if (!(parsed instanceof Map<?, ?>)) {
            throw new IOException("任务元数据文件异常：根节点不是对象");
        }
        return (Map<String, Object>) parsed;
    }

    private static void moveAtomic(Path source, Path target) throws IOException {
        try {
            Files.move(source, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } catch (AtomicMoveNotSupportedException e) {
            Files.move(source, target, StandardCopyOption.REPLACE_EXISTING);
        }
    }

    private static Instant parseInstant(String value, Instant fallback) {
        if (value == null) {
            return fallback;
        }
        try {
            return Instant.parse(value);
        } catch (DateTimeParseException e) {
            return fallback;
        }
    }

    private static Instant lineTimestamp(String line) {
        Matcher matcher = TIMESTAMP.matcher(line);
        return matcher.lookingAt() ? parseInstant(matcher.group(), null) : null;
    }

    private static String lineTimestampText(String line) {
        Matcher matcher = TIMESTAMP.matcher(line);
        return matcher.lookingAt() ? matcher.group() : null;
    }

    private static String sha256(Path path) {
        try (InputStream input = Files.newInputStream(path)) {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] buffer = new byte[8192];
            int read;
            while ((read = input.read(buffer)) >= 0) {
                digest.update(buffer, 0, read);
            }
            StringBuilder result = new StringBuilder(64);
            for (byte current : digest.digest()) {
                result.append(HEX[(current >>> 4) & 0x0f]).append(HEX[current & 0x0f]);
            }
            return result.toString();
        } catch (IOException | NoSuchAlgorithmException e) {
            throw new IllegalStateException("无法计算日志文件 SHA-256", e);
        }
    }

    private static List<Object> limitList(List<Object> values, int max) {
        return values.size() <= max ? values : new ArrayList<>(values.subList(0, max));
    }

    private static void restrictPermissions(Path path, boolean directory) {
        try {
            Files.setPosixFilePermissions(path, java.nio.file.attribute.PosixFilePermissions.fromString(
                    directory ? "rwx------" : "rw-------"));
        } catch (IOException | RuntimeException ignored) {
        }
    }

    private static void deleteQuietly(Path path) {
        if (path == null) {
            return;
        }
        try {
            Files.deleteIfExists(path);
        } catch (IOException | SecurityException ignored) {
        }
    }

    private static void deleteTree(Path root) throws IOException {
        if (root == null || !Files.exists(root, LinkOption.NOFOLLOW_LINKS)) {
            return;
        }
        try (var paths = Files.walk(root)) {
            for (Path path : paths.sorted(Comparator.reverseOrder()).toList()) {
                Files.deleteIfExists(path);
            }
        }
    }

    private static List<String> splitLines(String body) {
        if (body == null || body.isEmpty()) {
            return new ArrayList<>();
        }
        String normalized = body.replace("\r\n", "\n").replace('\r', '\n');
        List<String> lines = new ArrayList<>(Arrays.asList(normalized.split("\n", -1)));
        if (!lines.isEmpty() && lines.get(lines.size() - 1).isEmpty()) {
            lines.remove(lines.size() - 1);
        }
        return lines;
    }

    private static long deadline(int seconds) {
        return System.nanoTime() + seconds * 1_000_000_000L;
    }

    private int timeout(long deadline) {
        long remainingMillis = (deadline - System.nanoTime()) / 1_000_000L;
        if (remainingMillis < 500) {
            throw new ApiException(0, "本次查询已超时，请缩小范围或减少 Pod 数量");
        }
        int seconds = (int) Math.min((long) requestTimeoutSeconds, Math.min(remainingMillis / 1000L, 6L));
        return Math.max(1, seconds);
    }

    private static String path(String segment) {
        String value = Objects.requireNonNullElse(segment, "");
        StringBuilder encoded = new StringBuilder(value.length());
        for (byte raw : value.getBytes(StandardCharsets.UTF_8)) {
            int current = raw & 0xff;
            if ((current >= 'a' && current <= 'z') || (current >= 'A' && current <= 'Z')
                    || (current >= '0' && current <= '9') || current == '-' || current == '_'
                    || current == '.' || current == '~' || current == ':') {
                encoded.append((char) current);
            } else {
                encoded.append('%').append(HEX[current >> 4]).append(HEX[current & 0x0f]);
            }
        }
        return encoded.toString();
    }

    private static String query(String value) {
        return URLEncoder.encode(Objects.requireNonNullElse(value, ""), StandardCharsets.UTF_8);
    }

    private static int weightedLength(String value) {
        int total = 0;
        for (int index = 0; index < value.length(); index++) {
            total += value.charAt(index) < 128 ? 1 : 3;
        }
        return total;
    }

    private static String truncateLine(String value, int max) {
        if (value == null) {
            return "";
        }
        return value.length() <= max ? value : value.substring(0, max) + "…";
    }

    private static String lower(String value) {
        return value == null ? null : value.toLowerCase(Locale.ROOT);
    }

    private static int clamp(int value, int min, int max) {
        return Math.max(min, Math.min(max, value));
    }

    private static String text(Object value) {
        if (value == null) {
            return null;
        }
        String text = String.valueOf(value).trim();
        return text.isEmpty() ? null : text;
    }

    @SafeVarargs
    private static <T> T firstNonNull(T... values) {
        for (T value : values) {
            if (value != null) {
                return value;
            }
        }
        return null;
    }

    private static void put(Map<String, Object> map, String key, Object value) {
        if (value != null) {
            map.put(key, value);
        }
    }

    private static int intValue(Object value, int fallback) {
        if (value instanceof Number number) {
            return number.intValue();
        }
        try {
            return value == null ? fallback : (int) Double.parseDouble(String.valueOf(value));
        } catch (NumberFormatException e) {
            return fallback;
        }
    }

    private static boolean booleanValue(Object value, boolean fallback) {
        if (value instanceof Boolean bool) {
            return bool;
        }
        if (value == null) {
            return fallback;
        }
        return Boolean.parseBoolean(String.valueOf(value));
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> asMap(Object value) {
        if (value instanceof Map<?, ?> map) {
            return (Map<String, Object>) map;
        }
        return Map.of();
    }

    @SuppressWarnings("unchecked")
    private static List<Object> asList(Object value) {
        if (value instanceof List<?> list) {
            return (List<Object>) list;
        }
        return List.of();
    }

    /** 极简 JSON 解析/序列化：插件只编译当前源码文件，不能依赖第三方库。 */
    private static final class Json {

        private final String source;
        private int index;

        private Json(String source) {
            this.source = source;
        }

        static Object parse(String text) {
            Json parser = new Json(text);
            parser.skipWhitespace();
            Object value = parser.readValue();
            parser.skipWhitespace();
            if (parser.index < parser.source.length()) {
                throw parser.error("存在多余内容");
            }
            return value;
        }

        static String stringify(Object value) {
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
