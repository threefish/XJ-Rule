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
package cn.xjbpm.rule.service;

import cn.xjbpm.rule.plugin.worker.PluginWorkerMain;
import cn.xjbpm.rule.properties.PluginProperties;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.annotation.PreDestroy;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Service;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/**
 * 在常驻 worker JVM 池中执行插件调用。
 * <p>
 * 进程隔离能挡住死循环、{@code System.exit}、堆溢出和线程失控（超时后强杀该 worker，主进程不受影响），
 * 但挡不住文件、网络和本机进程访问；它不是安全沙箱，见 SECURITY_CHECKLIST。
 * <p>
 * 协议：父进程把 {@code {id, classesDir, className, config, args}} 作为一行 JSON 写入 worker stdin；
 * worker 只把一行带 {@code id} 的结果写到 stdout，插件自身的打印被丢弃。配置（含密钥）走 stdin，
 * 不出现在进程命令行里。
 * <p>
 * 池化后每个 worker 常驻并连续服务多次调用：JVM 启动、类加载、JIT 预热、插件内的连接池都能复用，
 * 单次调用只剩请求反序列化与插件自身耗时。worker 一次只服务一个调用，超时/崩溃/协议异常即销毁，
 * 下次调用时补新进程。代价是插件 static 状态会跨调用保留（工具实例仍每次新建）。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
@Slf4j
@Service
public class PluginProcessExecutor {

    private static final String WORKER_CLASS = "cn.xjbpm.rule.plugin.worker.PluginWorkerMain";

    /** 强杀后的等待上限，超时判定里也算上这一段 */
    private static final long SHUTDOWN_WAIT_SECONDS = 2;

    private static final long REAP_INTERVAL_SECONDS = 30;

    /** stdout 读线程 EOF 时投递的哨兵，让等待中的调用立刻醒来而不是空等到超时 */
    private static final String EOF_MARK = "\u0000EOF";

    /**
     * 插件执行参数；每次调用读取，改配置后立即生效。
     * 直接 new 的场景（单元测试）使用代码默认值。
     */
    @Autowired
    private PluginProperties pluginProperties = new PluginProperties();

    private long startGrace() {
        return Math.max(0, pluginProperties.getWorkerStartGraceSeconds());
    }

    private int poolSize() {
        return Math.max(1, pluginProperties.getPoolSize());
    }

    private int poolMinIdle() {
        return Math.max(0, pluginProperties.getPoolMinIdle());
    }

    private final ObjectMapper objectMapper;

    /** 空闲 worker；每个 worker 同一时刻只服务一个调用 */
    private final BlockingQueue<Worker> idleWorkers = new LinkedBlockingQueue<>();

    /** 所有存活 worker（含在途），用于失效与关停 */
    private final Set<Worker> allWorkers = ConcurrentHashMap.newKeySet();

    private final AtomicInteger requestSeq = new AtomicInteger();

    /** 已创建（含启动中）的 worker 数，用来守住 poolSize */
    private final AtomicInteger liveCount = new AtomicInteger();

    /** 插件重载后自增；旧代 worker 在归还时直接销毁 */
    private final AtomicLong generation = new AtomicLong();

    private final Object spawnLock = new Object();

    private volatile Path argFile;

    private volatile ScheduledExecutorService reaper;

    private volatile boolean closed;

    public PluginProcessExecutor(ObjectMapper objectMapper) {
        this.objectMapper = objectMapper;
    }

    /**
     * @param timedOut worker 未在超时内结束，已被强杀
     * @param stderr   worker stderr 末尾若干 KB，由调用方脱敏后写日志
     */
    public record Result(boolean ok, Object result, String error, boolean timedOut, String stderr) {
    }

    /**
     * 执行一次插件调用。不会抛出异常：池满、进程起不来、退出码异常、输出超限都以 Result 返回，调用方 fail-closed。
     */
    public Result run(Path classesDir, String className, Map<String, Object> config,
                      Map<String, Object> args, long timeoutSeconds) {
        if (closed) {
            return new Result(false, null, "插件执行器已关闭", false, "");
        }
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("classesDir", classesDir.toAbsolutePath().normalize().toString());
        payload.put("className", className);
        payload.put("config", config == null ? Map.of() : config);
        payload.put("args", args == null ? Map.of() : args);

        Worker worker;
        try {
            worker = acquire(timeoutSeconds);
        } catch (RuntimeException e) {
            return new Result(false, null, "插件 worker 启动配置错误: " + e.getMessage(), false, "");
        }
        if (worker == null) {
            return new Result(false, null, "插件执行繁忙：worker 池已满且无空闲进程", false, "");
        }
        try {
            return worker.invoke(payload, timeoutSeconds);
        } catch (RuntimeException e) {
            worker.broken = true;
            return new Result(false, null, "插件 worker 调用异常: " + e.getMessage(), false, worker.stderrTail());
        } finally {
            release(worker);
        }
    }

    /**
     * 外层熔断等待时间：必须长于 worker 自身超时（含强杀等待），否则主线程会先放弃并漏掉熔断计数
     */
    public long watchdogSeconds(long timeoutSeconds) {
        long base = timeoutSeconds > 0 ? timeoutSeconds : pluginProperties.getExecuteTimeoutSeconds();
        return base + startGrace() + SHUTDOWN_WAIT_SECONDS + 3;
    }

    /**
     * 插件重新加载后调用：worker 里缓存的 ClassLoader 和 static 状态都指向旧代码，必须整体作废。
     * 空闲 worker 立即销毁，在途的等归还时销毁，不影响正在执行的调用。
     */
    public void invalidate() {
        long current = generation.incrementAndGet();
        int dropped = 0;
        for (Worker worker : allWorkers) {
            if (worker.generation < current && idleWorkers.remove(worker)) {
                destroy(worker);
                dropped++;
            }
        }
        log.info("插件重新加载，作废旧 worker 进程: 销毁空闲={}，在途={}", dropped,
                allWorkers.stream().filter(w -> w.generation < current).count());
    }

    @PreDestroy
    public void shutdown() {
        closed = true;
        ScheduledExecutorService scheduler = reaper;
        if (scheduler != null) {
            scheduler.shutdownNow();
        }
        for (Worker worker : new ArrayList<>(allWorkers)) {
            destroy(worker);
        }
        Worker leftover;
        while ((leftover = idleWorkers.poll()) != null) {
            destroy(leftover);
        }
        Path file = argFile;
        if (file != null) {
            try {
                Files.deleteIfExists(file);
            } catch (IOException ignored) {
                // 临时文件残留不影响退出
            }
        }
    }

    @EventListener(ApplicationReadyEvent.class)
    public void onApplicationReady() {
        if (!pluginProperties.isWorkerProbe()) {
            return;
        }
        Thread thread = new Thread(this::probe, "plugin-worker-probe");
        thread.setDaemon(true);
        thread.start();
    }

    /**
     * 启动探测兼预热：起一个 worker、发一次 ping，成功就留在池里，首个插件调用不用再等 JVM 启动。
     */
    void probe() {
        Worker worker;
        try {
            worker = trySpawn();
        } catch (RuntimeException e) {
            log.error("插件 worker 进程探测异常，插件调用将返回错误（fail-closed）: {}", e.getMessage());
            return;
        }
        if (worker == null) {
            log.warn("插件 worker 进程探测跳过：已有 worker 占用全部池位");
            return;
        }
        Result result = worker.invoke(Map.of("op", "ping"), pluginProperties.getExecuteTimeoutSeconds());
        if (!result.ok()) {
            log.error("插件 worker 进程探测失败，插件调用将返回错误（fail-closed）。"
                    + "请检查 rule.plugin.worker-java / rule.plugin.worker-classpath: {}", result.error());
            worker.broken = true;
            release(worker);
            return;
        }
        log.info("插件 worker 进程探测成功（pid={}），插件将复用常驻 worker 执行", worker.pid);
        release(worker);
        prewarm();
    }

    private void prewarm() {
        int target = Math.min(poolMinIdle(), poolSize());
        while (idleWorkers.size() < target && liveCount.get() < poolSize()) {
            Worker extra;
            try {
                extra = trySpawn();
            } catch (RuntimeException e) {
                log.warn("预热插件 worker 失败: {}", e.getMessage());
                return;
            }
            if (extra == null) {
                return;
            }
            idleWorkers.offer(extra);
        }
    }

    // ------------------------------------------------------------------ 池管理

    private Worker acquire(long timeoutSeconds) {
        long base = timeoutSeconds > 0 ? timeoutSeconds : pluginProperties.getExecuteTimeoutSeconds();
        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(TimeUnit.SECONDS.toMillis(base));
        while (!closed) {
            Worker idle = idleWorkers.poll();
            if (idle != null) {
                if (reusable(idle)) {
                    return idle;
                }
                destroy(idle);
                continue;
            }
            Worker fresh = trySpawn();
            if (fresh != null) {
                return fresh;
            }
            long remaining = deadline - System.nanoTime();
            if (remaining <= 0) {
                return null;
            }
            try {
                idle = idleWorkers.poll(remaining, TimeUnit.NANOSECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return null;
            }
            if (idle == null) {
                return null;
            }
            if (reusable(idle)) {
                return idle;
            }
            destroy(idle);
        }
        return null;
    }

    private boolean reusable(Worker worker) {
        return !closed && !worker.broken && worker.generation == generation.get()
                && worker.process.isAlive() && !worker.idleExpired();
    }

    /**
     * 池未满时新建一个 worker；池已满（或并发抢占失败）返回 null，由调用方转去等待空闲 worker。
     */
    private Worker trySpawn() {
        if (closed || liveCount.get() >= poolSize()) {
            return null;
        }
        synchronized (spawnLock) {
            if (closed || liveCount.get() >= poolSize()) {
                return null;
            }
            liveCount.incrementAndGet();
            try {
                return spawn();
            } catch (RuntimeException e) {
                liveCount.decrementAndGet();
                throw e;
            }
        }
    }

    private Worker spawn() {
        String fatJar = fatJarLauncher();
        Path file = null;
        try {
            if (fatJar == null) {
                file = argFile();
            }
        } catch (IOException | RuntimeException e) {
            throw new IllegalStateException("准备插件 worker classpath 失败: " + e.getMessage(), e);
        }
        Process process;
        try {
            process = new ProcessBuilder(buildCommand(file, fatJar)).start();
        } catch (IOException e) {
            throw new IllegalStateException("启动插件 worker 进程失败: " + e.getMessage(), e);
        }
        Worker worker = new Worker(process, generation.get());
        allWorkers.add(worker);
        ensureReaper();
        log.debug("插件 worker 已启动: pid={}, generation={}, live={}", worker.pid, worker.generation, liveCount.get());
        return worker;
    }

    private void release(Worker worker) {
        worker.lastUsedAt.set(System.nanoTime());
        int maxRequests = pluginProperties.getWorkerMaxRequests();
        boolean reuse = reusable(worker)
                && (maxRequests <= 0 || worker.requests.get() < maxRequests);
        if (reuse && idleWorkers.offer(worker)) {
            return;
        }
        if (maxRequests > 0 && worker.requests.get() >= maxRequests) {
            log.debug("插件 worker 达到请求上限，重建: pid={}, requests={}", worker.pid, worker.requests.get());
        }
        destroy(worker);
    }

    private void destroy(Worker worker) {
        idleWorkers.remove(worker);
        if (!allWorkers.remove(worker)) {
            return;
        }
        liveCount.decrementAndGet();
        worker.broken = true;
        try {
            worker.stdin.close();
        } catch (IOException ignored) {
            // 进程已退出时管道可能已经关闭
        }
        worker.process.destroyForcibly();
    }

    private void ensureReaper() {
        if (reaper != null) {
            return;
        }
        synchronized (spawnLock) {
            if (reaper != null) {
                return;
            }
            ScheduledExecutorService scheduler = Executors.newSingleThreadScheduledExecutor(r -> {
                Thread thread = new Thread(r, "plugin-worker-reaper");
                thread.setDaemon(true);
                return thread;
            });
            scheduler.scheduleWithFixedDelay(this::reapIdleWorkers,
                    REAP_INTERVAL_SECONDS, REAP_INTERVAL_SECONDS, TimeUnit.SECONDS);
            reaper = scheduler;
        }
    }

    private void reapIdleWorkers() {
        try {
            List<Worker> snapshot = new ArrayList<>(idleWorkers);
            if (snapshot.isEmpty()) {
                return;
            }
            snapshot.sort(Comparator.comparingLong(worker -> worker.lastUsedAt.get()));
            int keep = poolMinIdle();
            int removable = Math.max(0, snapshot.size() - keep);
            long now = System.nanoTime();
            long idleSeconds = pluginProperties.getWorkerIdleSeconds();
            long idleNanos = TimeUnit.SECONDS.toNanos(idleSeconds > 0 ? idleSeconds : 300);
            for (Worker worker : snapshot) {
                if (removable <= 0) {
                    break;
                }
                boolean dead = !worker.process.isAlive();
                boolean expired = now - worker.lastUsedAt.get() > idleNanos;
                if ((dead || expired) && idleWorkers.remove(worker)) {
                    destroy(worker);
                    removable--;
                    log.debug("回收插件 worker: pid={}, dead={}, expired={}", worker.pid, dead, expired);
                }
            }
        } catch (RuntimeException e) {
            log.warn("回收空闲插件 worker 失败: {}", e.getMessage());
        }
    }

    private Path argFile() throws IOException {
        Path existing = argFile;
        if (existing != null && Files.exists(existing)) {
            return existing;
        }
        synchronized (spawnLock) {
            if (argFile != null && Files.exists(argFile)) {
                return argFile;
            }
            Path file = Files.createTempFile("plugin-worker-", ".args");
            // Windows 路径转成 / 分隔，避免 argfile 里反斜杠被当作转义符
            String normalized = classpath().replace('\\', '/').replace("\"", "\\\"");
            Files.writeString(file, "-cp\n\"" + normalized + "\"\n", StandardCharsets.UTF_8);
            file.toFile().deleteOnExit();
            argFile = file;
            return file;
        }
    }

    /**
     * classpath 走 argfile：Windows 命令行有 32K 上限，依赖多时直接 -cp 会 CreateProcess error=206
     */
    List<String> buildCommand(Path argFile) {
        return buildCommand(argFile, fatJarLauncher());
    }

    List<String> buildCommand(Path argFile, String fatJarPath) {
        List<String> command = new ArrayList<>();
        command.add(javaExecutable());
        int maxHeapMb = pluginProperties.getWorkerMaxHeapMb();
        if (maxHeapMb > 0) {
            command.add("-Xmx" + maxHeapMb + "m");
        }
        int maxMetaspaceMb = pluginProperties.getWorkerMaxMetaspaceMb();
        if (maxMetaspaceMb > 0) {
            command.add("-XX:MaxMetaspaceSize=" + maxMetaspaceMb + "m");
        }
        command.add("-XX:ActiveProcessorCount=1");
        command.add("-XX:+ExitOnOutOfMemoryError");
        command.add("-Djava.awt.headless=true");
        // JDK 18+ 的 System.out/err 跟随控制台编码（Windows 为 GBK），而协议是 JSON、父进程按 UTF-8 读取，
        // 必须把 stdout/stderr 固定成 UTF-8，否则插件返回的中文会变成乱码
        command.add("-Dfile.encoding=UTF-8");
        command.add("-Dstdout.encoding=UTF-8");
        command.add("-Dstderr.encoding=UTF-8");
        if (fatJarPath != null) {
            // fat jar 的类在 BOOT-INF 里，-cp 看不到，只能 -jar 重新进入应用；由引导入口转 worker
            command.add("-D" + PluginWorkerMain.BOOTSTRAP_PROPERTY + "=true");
            command.add("-jar");
            command.add(fatJarPath);
        } else {
            command.add("@" + argFile.toAbsolutePath().normalize());
            command.add(WORKER_CLASS);
        }
        return command;
    }

    private String javaExecutable() {
        String java = pluginProperties.getWorkerJava();
        String configured = java == null ? "" : java.trim();
        if (!configured.isEmpty()) {
            return configured;
        }
        String home = System.getProperty("java.home");
        if (home == null || home.isBlank()) {
            return "java";
        }
        String name = System.getProperty("os.name", "").toLowerCase().contains("win") ? "java.exe" : "java";
        return Path.of(home, "bin", name).toString();
    }

    private String classpath() {
        String workerClasspath = pluginProperties.getWorkerClasspath();
        String configured = workerClasspath == null ? "" : workerClasspath.trim();
        if (!configured.isEmpty()) {
            return configured;
        }
        String current = System.getProperty("java.class.path");
        if (current == null || current.isBlank()) {
            throw new IllegalStateException("无法确定 worker classpath，请配置 rule.plugin.worker-classpath");
        }
        return current;
    }

    /**
     * 显式配置 worker-classpath 时沿用 -cp；否则识别 Spring Boot fat jar。
     * fat jar 下 java.class.path 只有应用 jar 本身，-cp 看不到 BOOT-INF 里的 worker 与依赖，
     * 需要 -jar 重新进入应用，由 {@link cn.xjbpm.rule.RuleEngineLauncher} 转入 worker 模式。
     */
    private String fatJarLauncher() {
        String workerClasspath = pluginProperties.getWorkerClasspath();
        if (workerClasspath != null && !workerClasspath.isBlank()) {
            return null;
        }
        return detectFatJar(System.getProperty("java.class.path"));
    }

    String detectFatJar(String classPath) {
        if (classPath == null || classPath.isBlank()) {
            return null;
        }
        Path path;
        try {
            path = Path.of(classPath.trim());
        } catch (InvalidPathException e) {
            return null;
        }
        if (!Files.isRegularFile(path)) {
            return null;
        }
        String workerClassEntry = WORKER_CLASS.replace('.', '/') + ".class";
        try (JarFile jar = new JarFile(path.toFile())) {
            if (jar.getEntry("BOOT-INF/classes/" + workerClassEntry) != null
                    || containsWorkerInLibJar(jar, workerClassEntry)) {
                return path.toAbsolutePath().normalize().toString();
            }
            return null;
        } catch (IOException e) {
            return null;
        }
    }

    /**
     * 多模块打包时 worker 主类不在应用的 BOOT-INF/classes，而在 BOOT-INF/lib 内的某个依赖 jar 里。
     * 这类 fat jar 用 -cp 无法加载 BOOT-INF 内的类，但仍可用 -jar 重新进入引导 worker。
     */
    private boolean containsWorkerInLibJar(JarFile fatJar, String workerClassEntry) {
        var entries = fatJar.entries();
        while (entries.hasMoreElements()) {
            JarEntry entry = entries.nextElement();
            String name = entry.getName();
            if (entry.isDirectory() || !name.startsWith("BOOT-INF/lib/") || !name.endsWith(".jar")) {
                continue;
            }
            try (InputStream in = fatJar.getInputStream(entry);
                 ZipInputStream nested = new ZipInputStream(in)) {
                ZipEntry nestedEntry;
                while ((nestedEntry = nested.getNextEntry()) != null) {
                    if (!nestedEntry.isDirectory() && workerClassEntry.equals(nestedEntry.getName())) {
                        return true;
                    }
                }
            } catch (IOException ignored) {
                // 单个依赖 jar 读取失败时继续检查其余 jar
            }
        }
        return false;
    }

    // ------------------------------------------------------------------ 测试观测点

    int liveWorkerCount() {
        return liveCount.get();
    }

    Set<Long> liveWorkerPids() {
        Set<Long> pids = new java.util.LinkedHashSet<>();
        allWorkers.stream().map(worker -> worker.pid).sorted().forEach(pids::add);
        return pids;
    }

    // ------------------------------------------------------------------ worker

    /** 一个常驻 worker 进程：一次只服务一个调用，stdin 写入请求、stdout 按 id 匹配响应 */
    private final class Worker {

        private final long pid;
        private final Process process;
        private final BufferedWriter stdin;
        private final BlockingQueue<String> lines = new LinkedBlockingQueue<>(64);
        private final StringBuilder stderr = new StringBuilder();
        private final AtomicInteger requests = new AtomicInteger();
        private final AtomicLong bytesThisRequest = new AtomicLong();
        private final AtomicBoolean overflow = new AtomicBoolean();
        private final AtomicLong lastUsedAt = new AtomicLong(System.nanoTime());
        private final long generation;
        private volatile boolean broken;

        private Worker(Process process, long generation) {
            this.process = process;
            this.pid = process.pid();
            this.generation = generation;
            this.stdin = new BufferedWriter(new OutputStreamWriter(process.getOutputStream(), StandardCharsets.UTF_8));
            daemon("plugin-worker-stdout-" + pid, this::pumpStdout).start();
            daemon("plugin-worker-stderr-" + pid, this::pumpStderr).start();
        }

        private Result invoke(Map<String, Object> payload, long timeoutSeconds) {
            long base = timeoutSeconds > 0 ? timeoutSeconds : pluginProperties.getExecuteTimeoutSeconds();
            long deadline = System.nanoTime()
                    + TimeUnit.SECONDS.toNanos(base + startGrace());
            int id = requestSeq.incrementAndGet();
            bytesThisRequest.set(0L);
            overflow.set(false);

            Map<String, Object> request = new LinkedHashMap<>(payload);
            request.put("id", id);
            try {
                stdin.write(objectMapper.writeValueAsString(request));
                stdin.write('\n');
                stdin.flush();
            } catch (IOException e) {
                broken = true;
                return crashResult();
            }
            requests.incrementAndGet();

            while (true) {
                if (overflow.get()) {
                    broken = true;
                    return new Result(false, null, "插件输出超过上限 (" + pluginProperties.getWorkerMaxOutputKb() + "KB)",
                            false, stderrTail());
                }
                long remaining = deadline - System.nanoTime();
                if (remaining <= 0) {
                    broken = true;
                    return new Result(false, null, "插件执行超时 (" + base + "s)", true, stderrTail());
                }
                String line;
                try {
                    line = lines.poll(Math.min(remaining, TimeUnit.MILLISECONDS.toNanos(200)), TimeUnit.NANOSECONDS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    broken = true;
                    return new Result(false, null, "插件执行被中断", false, stderrTail());
                }
                if (line == null) {
                    if (!process.isAlive()) {
                        broken = true;
                        return crashResult();
                    }
                    continue;
                }
                if (EOF_MARK.equals(line)) {
                    broken = true;
                    return crashResult();
                }
                JsonNode node = parse(line);
                if (node == null || node.path("id").asLong(-1) != id) {
                    // 插件直接写 fd 1 的噪声，或上一个调用的迟到响应：都不可信，继续等自己的那一行
                    continue;
                }
                if (node.path("ok").asBoolean(false)) {
                    JsonNode value = node.get("result");
                    Object result = value == null || value.isNull()
                            ? null : objectMapper.convertValue(value, Object.class);
                    return new Result(true, result, null, false, stderrTail());
                }
                return new Result(false, null, node.path("error").asText("插件执行失败"), false, stderrTail());
            }
        }

        /** 进程没了或协议中断：给出退出码 + stderr 摘要，调用方 fail-closed */
        private Result crashResult() {
            String detail;
            if (process.isAlive()) {
                detail = "插件 worker 未返回有效结果";
            } else {
                detail = "插件 worker 异常退出（退出码 " + process.exitValue() + "）";
            }
            String summary = summarize(stderrTail());
            return new Result(false, null, summary.isEmpty() ? detail : detail + ": " + summary, false, stderrTail());
        }

        private void pumpStdout() {
            long limit = Math.max(64, pluginProperties.getWorkerMaxOutputKb()) * 1024L;
            try (BufferedReader reader = new BufferedReader(
                    new InputStreamReader(process.getInputStream(), StandardCharsets.UTF_8))) {
                String line;
                while ((line = reader.readLine()) != null) {
                    long total = bytesThisRequest.addAndGet(line.length() + 1L);
                    if (total > limit) {
                        overflow.set(true);
                        continue;
                    }
                    if (!lines.offer(line)) {
                        overflow.set(true);
                    }
                }
            } catch (IOException ignored) {
                // 强杀进程或管道关闭时读线程正常结束
            } finally {
                lines.offer(EOF_MARK);
            }
        }

        private void pumpStderr() {
            long limit = Math.max(1, pluginProperties.getWorkerStderrKb()) * 1024L;
            long total = 0L;
            try (InputStream in = process.getErrorStream()) {
                byte[] buffer = new byte[8192];
                int read;
                while ((read = in.read(buffer)) > 0) {
                    synchronized (stderr) {
                        stderr.append(new String(buffer, 0, read, StandardCharsets.UTF_8));
                        if (stderr.length() > limit) {
                            stderr.delete(0, stderr.length() - (int) limit);
                        }
                    }
                    total += read;
                }
            } catch (IOException ignored) {
                // 同上
            }
        }

        private String stderrTail() {
            synchronized (stderr) {
                return stderr.toString();
            }
        }

        private boolean idleExpired() {
            long idleSeconds = pluginProperties.getWorkerIdleSeconds();
            idleSeconds = idleSeconds > 0 ? idleSeconds : 300;
            return System.nanoTime() - lastUsedAt.get() > TimeUnit.SECONDS.toNanos(idleSeconds);
        }

        private JsonNode parse(String stdout) {
            String trimmed = stdout.strip();
            if (trimmed.isEmpty()) {
                return null;
            }
            try {
                JsonNode node = objectMapper.readTree(trimmed);
                return node.isObject() && node.has("ok") ? node : null;
            } catch (IOException e) {
                return null;
            }
        }
    }

    private static Thread daemon(String name, Runnable task) {
        Thread thread = new Thread(task, name);
        thread.setDaemon(true);
        return thread;
    }

    private static String summarize(String stderr) {
        if (stderr == null) {
            return "";
        }
        String trimmed = stderr.strip();
        if (trimmed.isEmpty()) {
            return "";
        }
        return trimmed.length() > 500 ? trimmed.substring(0, 500) + "..." : trimmed;
    }
}
