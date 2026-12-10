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

import cn.xjbpm.rule.mcp.converter.McpResponseConverter;
import cn.xjbpm.rule.plugin.api.PluginTool;
import cn.xjbpm.rule.properties.PluginProperties;
import io.modelcontextprotocol.spec.McpSchema;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.io.File;
import java.io.IOException;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.*;
import java.util.HexFormat;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Stream;

/**
 * 插件工具执行器 — 两种隔离模式共用有界线程池、每插件并发名额与超时熔断。
 * <ul>
 *   <li>process（默认）：调用在常驻 worker JVM 池中执行（一个 worker 一次只跑一个调用），超时强杀并换新进程，
 *       插件崩溃不影响主进程；</li>
 *   <li>in-jvm：URLClassLoader + 反射调用，仅用于开发/测试或无 JDK 的受限环境。</li>
 * </ul>
 *
 * @author 黄川 huchuc@vip.qq.com
 */
@Slf4j
@Service
public class PluginToolExecutor {

    /**
     * 插件执行参数：超时、并发、熔断与隔离模式。
     * 插件代码不受信任，线程池不能是 cached：死循环会把机器线程耗光。
     */
    @Autowired
    private PluginProperties pluginProperties = new PluginProperties();

    @Autowired(required = false)
    private PluginProcessExecutor processExecutor;

    /** 把插件返回的产出文件 URL 注册为会话附件并回写 fileId（同包 service，无需导入） */
    @Autowired
    private ChatFileAttachmentService chatFileAttachmentService;

    @Autowired
    private PluginConfigService pluginConfigService;

    /**
     * 注入给插件的一次性产出目录（绝对路径）。插件把文件写进去，执行器在返回前登记为会话附件。
     */
    private static final String ARTIFACT_DIR_KEY = "__artifactDir";
    private static final String CACHE_DIR_KEY = "__cacheDir";

    /** pluginKey → PluginClassLoader */
    private final Map<String, PluginClassLoader> classLoaders = new ConcurrentHashMap<>();

    /** pluginKey → 并发名额与熔断状态 */
    private final Map<String, PluginGuard> guards = new ConcurrentHashMap<>();

    private volatile ThreadPoolExecutor executorService;

    @PostConstruct
    void init() {
        if (processMode()) {
            if (processExecutor == null) {
                log.error("插件隔离模式为 process，但 PluginProcessExecutor 未注入；插件调用将直接返回错误（fail-closed）");
            } else {
                log.info("插件在常驻 worker 进程池中执行（rule.plugin.isolation=process）");
            }
        } else if (inJvmMode()) {
            log.warn("插件在主 JVM 内执行（rule.plugin.isolation=in-jvm），仅限开发/测试："
                    + "插件死循环、System.exit 或 OOM 会影响主进程");
        } else {
            log.error("未知的插件隔离模式: {}，插件调用将直接返回错误（fail-closed）", pluginProperties.getIsolation());
        }
    }

    private boolean processMode() {
        return "process".equalsIgnoreCase(pluginProperties.getIsolation());
    }

    private boolean inJvmMode() {
        return "in-jvm".equalsIgnoreCase(pluginProperties.getIsolation());
    }

    @PreDestroy
    public void shutdownExecutor() {
        ThreadPoolExecutor pool = executorService;
        if (pool != null) {
            pool.shutdownNow();
        }
    }

    /**
     * 加载插件：编译目录中的 .class 文件，建立 toolName → Class 映射
     * @param classNameMap 可选的工具名到完整类名的映射，如果提供则使用此映射而非自动推导
     */
    public void loadPlugin(String pluginKey, Path classesDir) {
        loadPlugin(pluginKey, classesDir, null);
    }

    /**
     * 加载插件：编译目录中的 .class 文件，建立 toolName → Class 映射
     * @param classNameMap 可选的工具名到完整类名的映射 (toolName -> fullClassName)，如果提供则使用此映射而非自动推导
     */
    public void loadPlugin(String pluginKey, Path classesDir, Map<String, String> classNameMap) {
        if (!Files.isDirectory(classesDir)) {
            log.warn("插件 {} 的 classes 目录不存在: {}", pluginKey, classesDir);
            return;
        }

        try {
            URL[] urls = {classesDir.toUri().toURL()};
            URLClassLoader classLoader = new URLClassLoader(urls, getClass().getClassLoader());

            Map<String, Class<?>> toolClassMap = new LinkedHashMap<>();
            
            // 如果提供了 classNameMap，直接使用它来构建映射
            if (classNameMap != null && !classNameMap.isEmpty()) {
                for (Map.Entry<String, String> entry : classNameMap.entrySet()) {
                    String toolName = entry.getKey();
                    String className = entry.getValue();
                    try {
                        Class<?> clazz = classLoader.loadClass(className);
                        if (PluginTool.class.isAssignableFrom(clazz) && !clazz.isInterface()) {
                            toolClassMap.put(toolName, clazz);
                            log.debug("插件 {} 注册工具: {} → {}", pluginKey, toolName, className);
                        }
                    } catch (ClassNotFoundException | NoClassDefFoundError e) {
                        log.warn("加载工具类失败: {} ({})", className, toolName, e);
                    }
                }
            } else {
                // 否则扫描目录自动发现
                try (Stream<Path> stream = Files.walk(classesDir)) {
                    List<Path> classFiles = stream
                            .filter(p -> p.toString().endsWith(".class"))
                            .toList();

                    for (Path classFile : classFiles) {
                        String relativePath = classesDir.relativize(classFile).toString();
                        String className = relativePath
                                .replace(File.separatorChar, '.')
                                .replaceAll("\\.class$", "");

                        try {
                            Class<?> clazz = classLoader.loadClass(className);
                            if (PluginTool.class.isAssignableFrom(clazz) && !clazz.isInterface()) {
                                String toolName = classNameToToolName(clazz.getSimpleName());
                                toolClassMap.put(toolName, clazz);
                                log.debug("插件 {} 自动发现工具类: {} → {}", pluginKey, className, toolName);
                            }
                        } catch (ClassNotFoundException | NoClassDefFoundError e) {
                            log.warn("加载类失败: {}", className, e);
                        }
                    }
                }
            }

            classLoaders.put(pluginKey, new PluginClassLoader(classLoader, toolClassMap, classesDir));
            log.info("插件 {} 加载完成，发现 {} 个工具", pluginKey, toolClassMap.size());

        } catch (Exception e) {
            log.error("加载插件失败: {}", pluginKey, e);
            throw new RuntimeException("加载插件失败: " + pluginKey, e);
        }
    }

    /**
     * 卸载插件
     */
    public void unloadPlugin(String pluginKey) {
        PluginClassLoader pcl = classLoaders.remove(pluginKey);
        if (pcl != null) {
            try {
                pcl.classLoader.close();
                log.info("插件 {} 已卸载", pluginKey);
            } catch (Exception e) {
                log.warn("关闭 ClassLoader 失败: {}", pluginKey, e);
            }
        }
        // worker 里缓存着按 classesDir 复用的 ClassLoader，插件重传后必须作废，否则仍跑旧代码
        PluginProcessExecutor executor = this.processExecutor;
        if (executor != null) {
            executor.invalidate();
        }
    }

    /**
     * 执行插件工具
     */
    public McpSchema.CallToolResult execute(String pluginKey, String toolName, Map<String, Object> args) {
        PluginClassLoader pcl = classLoaders.get(pluginKey);
        if (pcl == null) {
            return McpResponseConverter.error("插件未加载: " + pluginKey);
        }

        Class<?> toolClass = pcl.toolClassMap.get(toolName);
        if (toolClass == null) {
            return McpResponseConverter.error("工具未找到: " + toolName + " (插件: " + pluginKey + ")");
        }

        return executeTool(pluginKey, toolName, toolClass.getName(), pcl, args);
    }

    /**
     * 检查插件是否已加载
     */
    public boolean isLoaded(String pluginKey) {
        return classLoaders.containsKey(pluginKey);
    }

    /**
     * 获取插件的工具名列表
     */
    public Set<String> getToolNames(String pluginKey) {
        PluginClassLoader pcl = classLoaders.get(pluginKey);
        return pcl != null ? pcl.toolClassMap.keySet() : Set.of();
    }

    /**
     * 检查插件中是否存在指定的类
     */
    public boolean hasClass(String pluginKey, String className) {
        PluginClassLoader pcl = classLoaders.get(pluginKey);
        if (pcl == null) return false;
        try {
            Class<?> clazz = pcl.classLoader.loadClass(className);
            return PluginTool.class.isAssignableFrom(clazz) && !clazz.isInterface();
        } catch (ClassNotFoundException e) {
            return false;
        }
    }

    /**
     * 获取插件中所有可用的类名
     */
    public Set<String> getClassNames(String pluginKey) {
        PluginClassLoader pcl = classLoaders.get(pluginKey);
        if (pcl == null) return Set.of();
        
        Set<String> classNames = new LinkedHashSet<>();
        try (Stream<Path> stream = Files.walk(pcl.classesDir)) {
            stream.filter(p -> p.toString().endsWith(".class"))
                  .forEach(p -> {
                      String relativePath = pcl.classesDir.relativize(p).toString()
                              .replace(File.separatorChar, '.').replaceAll("\\.class$", "");
                      classNames.add(relativePath);
                  });
        } catch (Exception e) {
            log.warn("获取类名列表失败: {}", pluginKey, e);
        }
        return classNames;
    }

    /**
     * 通过完整的类名执行工具
     */
    public McpSchema.CallToolResult executeByClassName(String pluginKey, String className, Map<String, Object> args) {
        PluginClassLoader pcl = classLoaders.get(pluginKey);
        if (pcl == null) {
            return McpResponseConverter.error("插件未加载: " + pluginKey);
        }

        try {
            Class<?> clazz = pcl.classLoader.loadClass(className);
            if (!PluginTool.class.isAssignableFrom(clazz)) {
                return McpResponseConverter.error("类不是 PluginTool: " + className);
            }
        } catch (ClassNotFoundException e) {
            return McpResponseConverter.error("类不是 PluginTool: " + className);
        }

        return executeTool(pluginKey, className, className, pcl, args);
    }

    /**
     * 两种隔离模式的公共前置：配置校验、会话捕获、并发名额与熔断。
     */
    private McpSchema.CallToolResult executeTool(String pluginKey, String label, String className,
                                                 PluginClassLoader pcl, Map<String, Object> args) {
        PluginRuntimeConfig runtimeConfig = pluginConfigService.runtime(pluginKey);
        if (!runtimeConfig.ready()) {
            return McpResponseConverter.error(missingConfigMessage(pluginKey, runtimeConfig));
        }

        // SessionContext 是 ThreadLocal，插件在线程池执行取不到，需在调用线程先捕获会话 ID
        final String sessionId = SessionContext.getSessionId();
        final Map<String, Object> toolArgs = args != null ? args : Map.of();

        if (inJvmMode()) {
            return executeGuarded(pluginKey, label, timeoutSeconds(), () -> invokeInJvm(
                    pluginKey, label, className, pcl, runtimeConfig, toolArgs, sessionId));
        }
        if (!processMode()) {
            return McpResponseConverter.error("未知的插件隔离模式: " + pluginProperties.getIsolation() + "，已拒绝执行: " + label);
        }

        PluginProcessExecutor executor = this.processExecutor;
        if (executor == null) {
            return McpResponseConverter.error("插件进程隔离不可用，已拒绝执行: " + label);
        }
        return executeGuarded(pluginKey, label, executor.watchdogSeconds(timeoutSeconds()), () -> invokeInProcess(
                executor, pluginKey, label, className, pcl, runtimeConfig, toolArgs, sessionId));
    }

    private McpSchema.CallToolResult invokeInJvm(String pluginKey, String label, String className,
                                                PluginClassLoader pcl, PluginRuntimeConfig runtimeConfig,
                                                Map<String, Object> args, String sessionId) {
        Class<?> toolClass;
        try {
            toolClass = pcl.classLoader.loadClass(className);
        } catch (ClassNotFoundException e) {
            return McpResponseConverter.error("工具类未找到: " + className);
        }
        PluginTool instance;
        try {
            instance = (PluginTool) toolClass.getDeclaredConstructor().newInstance();
        } catch (Exception e) {
            log.error("插件工具实例化失败: {}/{}: {}", pluginKey, label, describe(e));
            return McpResponseConverter.error(runtimeConfig.redact("工具实例化失败: " + describe(e)));
        }
        Path artifactDir = createArtifactDir(pluginKey, label);
        Path cacheDir = createPluginCacheDir(pluginKey, sessionId);
        try {
            try {
                instance.configure(configWithRuntimeDirs(runtimeConfig.snapshot(), artifactDir, cacheDir));
            } catch (Exception e) {
                String detail = describe(e);
                log.error("应用插件配置失败: {}/{}: {}", pluginKey, label, runtimeConfig.redact(detail));
                log.debug("应用插件配置失败详情: {}/{}", pluginKey, label, e);
                return McpResponseConverter.error(runtimeConfig.redact("应用插件配置失败: " + detail));
            }
            try {
                Object result = instance.execute(args);
                registerGeneratedFiles(result, args, sessionId, artifactDir);
                return McpResponseConverter.success(runtimeConfig.redactDeep(result));
            } catch (Exception e) {
                log.error("插件工具执行异常: {}/{}: {}", pluginKey, label, runtimeConfig.redact(describe(e)));
                log.debug("插件工具执行异常详情: {}/{}", pluginKey, label, e);
                return McpResponseConverter.error(runtimeConfig.redact("执行失败: " + describe(e)));
            }
        } finally {
            cleanupArtifactDir(artifactDir);
        }
    }

    private McpSchema.CallToolResult invokeInProcess(PluginProcessExecutor executor, String pluginKey, String label,
                                                    String className, PluginClassLoader pcl,
                                                    PluginRuntimeConfig runtimeConfig,
                                                    Map<String, Object> args, String sessionId) {
        Path artifactDir = createArtifactDir(pluginKey, label);
        Path cacheDir = createPluginCacheDir(pluginKey, sessionId);
        try {
            PluginProcessExecutor.Result result = executor.run(pcl.classesDir, className,
                    configWithRuntimeDirs(runtimeConfig.snapshot(), artifactDir, cacheDir), args, timeoutSeconds());

            if (result.stderr() != null && !result.stderr().isBlank()) {
                log.warn("插件 worker stderr: {}/{}: {}", pluginKey, label,
                        runtimeConfig.redact(result.stderr().strip()));
            }
            if (result.timedOut()) {
                throw new PluginTimeoutException("工具执行超时 (" + timeoutSeconds() + "s): " + label);
            }
            if (!result.ok()) {
                String detail = result.error() == null || result.error().isBlank()
                        ? "插件执行失败" : runtimeConfig.redact(result.error());
                log.error("插件工具执行失败: {}/{}: {}", pluginKey, label, detail);
                return McpResponseConverter.error(detail);
            }

            registerGeneratedFiles(result.result(), args, sessionId, artifactDir);
            return McpResponseConverter.success(runtimeConfig.redactDeep(result.result()));
        } finally {
            cleanupArtifactDir(artifactDir);
        }
    }

    /**
     * 插件调用统一出口：有界线程池 + 每插件并发名额 + 超时熔断。
     * <p>
     * 插件代码在进程内跑，没有真正的沙箱；能做的是限制它占用的资源：
     * 线程数固定（死循环不会无限建线程）、每个插件只能占几个名额（坏插件拖不垮其他插件）、
     * 连续超时后熔断一段时间（持续忽略中断的插件不再被调用）
     */
    private McpSchema.CallToolResult executeGuarded(String pluginKey, String label, long timeoutSeconds,
                                                    Callable<McpSchema.CallToolResult> task) {
        long timeout = timeoutSeconds > 0 ? timeoutSeconds : timeoutSeconds();
        PluginGuard guard = guards.computeIfAbsent(pluginKey, key -> new PluginGuard(concurrency()));
        long blockedUntil = guard.blockedUntil;
        if (blockedUntil > System.currentTimeMillis()) {
            return McpResponseConverter.error("插件 " + pluginKey + " 最近多次执行超时，已暂停调用（剩余 "
                    + ((blockedUntil - System.currentTimeMillis()) / 1000 + 1) + " 秒）: " + label);
        }
        if (!guard.slots.tryAcquire()) {
            return McpResponseConverter.error("插件 " + pluginKey + " 并发执行已达上限 (" + concurrency()
                    + ")，请稍后重试: " + label);
        }

        AtomicBoolean released = new AtomicBoolean();
        Runnable release = () -> {
            if (released.compareAndSet(false, true)) {
                guard.slots.release();
            }
        };

        Future<McpSchema.CallToolResult> future;
        try {
            future = executor().submit(() -> {
                try {
                    return task.call();
                } catch (PluginTimeoutException e) {
                    // 交给 future.get() 统一按超时处理，保证进程超时也累计熔断
                    throw e;
                } catch (Exception e) {
                    return McpResponseConverter.error("执行失败: " + describe(e));
                } finally {
                    release.run();
                }
            });
        } catch (RejectedExecutionException e) {
            // 队列满：立刻释放名额，让调用方拿到明确错误而不是无限等待
            release.run();
            return McpResponseConverter.error("插件执行队列已满，请稍后重试: " + label);
        }

        try {
            McpSchema.CallToolResult result = future.get(timeout, TimeUnit.SECONDS);
            guard.timeouts.set(0);
            return result;
        } catch (TimeoutException e) {
            future.cancel(true);
            // 任务可能还没开始跑，也可能已经卡死；两种情况下名额都要还回去，否则该插件从此不可用
            release.run();
            tripBreaker(pluginKey, guard);
            return McpResponseConverter.error("工具执行超时 (" + timeout + "s): " + label);
        } catch (InterruptedException e) {
            future.cancel(true);
            release.run();
            Thread.currentThread().interrupt();
            return McpResponseConverter.error("工具执行被中断: " + label);
        } catch (ExecutionException e) {
            release.run();
            Throwable cause = e.getCause();
            if (cause instanceof PluginTimeoutException timeoutError) {
                // worker 已被强杀；进程内路径不会抛这个异常，它专用于让进程超时也计入熔断
                tripBreaker(pluginKey, guard);
                return McpResponseConverter.error(timeoutError.getMessage());
            }
            String message = cause == null ? e.getMessage() : cause.getMessage();
            return McpResponseConverter.error("工具执行异常: " + message);
        }
    }

    private long timeoutSeconds() {
        return pluginProperties.getExecuteTimeoutSeconds() > 0 ? pluginProperties.getExecuteTimeoutSeconds() : 30;
    }

    private void tripBreaker(String pluginKey, PluginGuard guard) {
        int threshold = pluginProperties.getBreakerThreshold() > 0 ? pluginProperties.getBreakerThreshold() : 3;
        int failures = guard.timeouts.incrementAndGet();
        if (failures < threshold) {
            return;
        }
        long seconds = pluginProperties.getBreakerSeconds() > 0 ? pluginProperties.getBreakerSeconds() : 60;
        guard.blockedUntil = System.currentTimeMillis() + seconds * 1000L;
        guard.timeouts.set(0);
        log.warn("插件连续超时，暂时熔断: plugin={}, failures={}, blocked={}s", pluginKey, failures, seconds);
    }

    private int concurrency() {
        return pluginProperties.getMaxConcurrentPerPlugin() > 0 ? pluginProperties.getMaxConcurrentPerPlugin() : 2;
    }

    /**
     * 懒建线程池：线程参数来自配置，首次调用时才确定最终值（测试里直接 new 也能用默认值）
     */
    private ThreadPoolExecutor executor() {
        ThreadPoolExecutor pool = executorService;
        if (pool != null) {
            return pool;
        }
        synchronized (this) {
            if (executorService == null) {
                int threads = pluginProperties.getMaxThreads() > 0 ? pluginProperties.getMaxThreads() : 8;
                int capacity = pluginProperties.getQueueCapacity() > 0 ? pluginProperties.getQueueCapacity() : 64;
                executorService = new ThreadPoolExecutor(threads, threads, 60L, TimeUnit.SECONDS,
                        new ArrayBlockingQueue<>(capacity), r -> {
                    Thread t = new Thread(r, "plugin-tool-exec");
                    t.setDaemon(true);
                    return t;
                }, new ThreadPoolExecutor.AbortPolicy());
            }
            return executorService;
        }
    }

    private static final class PluginGuard {
        private final Semaphore slots;
        private final AtomicInteger timeouts = new AtomicInteger();
        private volatile long blockedUntil;

        private PluginGuard(int permits) {
            this.slots = new Semaphore(permits, true);
        }
    }

    /**
     * 把插件结果里的产出文件 URL 注册为会话附件并回写 fileId（仅当结果为 Map 且有会话时）。
     * 失败不影响工具主流程：内部已逐文件 try/catch，这里再兜底一层。
     */
    @SuppressWarnings("unchecked")
    private void registerGeneratedFiles(Object result, Map<String, Object> args, String sessionId, Path artifactDir) {
        if (!(result instanceof Map) || sessionId == null || sessionId.isBlank()) {
            return;
        }
        Map<String, Object> map = (Map<String, Object>) result;
        try {
            chatFileAttachmentService.attachGeneratedFiles(map, args != null ? args : Map.of(), sessionId);
        } catch (Exception e) {
            log.warn("注册插件产出文件异常: {}", e.getMessage());
        }
        try {
            chatFileAttachmentService.attachGeneratedArtifacts(map, artifactDir, sessionId);
        } catch (Exception e) {
            log.warn("注册插件产出目录文件异常: {}", e.getMessage());
        }
    }

    private Path createArtifactDir(String pluginKey, String label) {
        try {
            return Files.createTempDirectory("xj-plugin-artifacts-");
        } catch (IOException e) {
            log.warn("创建插件产出目录失败，本次调用不支持产出文件: {}/{}: {}", pluginKey, label, e.getMessage());
            return null;
        }
    }

    private Path createPluginCacheDir(String pluginKey, String sessionId) {
        try {
            String configured = pluginProperties.getCacheDir();
            if (configured == null || configured.isBlank()) {
                return null;
            }
            String sessionSegment = sessionId == null || sessionId.isBlank()
                    ? "anonymous" : sessionHash(sessionId);
            Path path = Path.of(configured.trim()).toAbsolutePath().normalize()
                    .resolve(safePathSegment(pluginKey))
                    .resolve(sessionSegment);
            Files.createDirectories(path);
            return path;
        } catch (IOException | RuntimeException e) {
            log.warn("创建插件缓存目录失败: {}/{}: {}", pluginKey, sessionId, e.getMessage());
            return null;
        }
    }

    private Map<String, Object> configWithRuntimeDirs(Map<String, Object> snapshot, Path artifactDir, Path cacheDir) {
        Map<String, Object> config = new LinkedHashMap<>(snapshot);
        config.remove(ARTIFACT_DIR_KEY);
        config.remove(CACHE_DIR_KEY);
        if (artifactDir != null) {
            config.put(ARTIFACT_DIR_KEY, artifactDir.toAbsolutePath().normalize().toString());
        }
        if (cacheDir != null) {
            config.put(CACHE_DIR_KEY, cacheDir.toAbsolutePath().normalize().toString());
        }
        // 与 snapshot() 保持一致：插件只能读配置，不能反向修改宿主缓存
        return Collections.unmodifiableMap(config);
    }

    private static String safePathSegment(String value) {
        String safe = value == null ? "" : value.replaceAll("[^A-Za-z0-9._-]", "_");
        return safe.isBlank() || ".".equals(safe) || "..".equals(safe) ? "plugin" : safe;
    }

    private static String sessionHash(String sessionId) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest(sessionId.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (Exception e) {
            throw new IllegalStateException("无法生成插件缓存会话目录", e);
        }
    }

    /**
     * 删除本次调用的产出目录（含插件留下的任何文件），失败只记日志。
     * 附件登记在 cleanup 之前完成，插件自己的临时文件不会留在磁盘上。
     */
    private void cleanupArtifactDir(Path artifactDir) {
        if (artifactDir == null) {
            return;
        }
        try (Stream<Path> stream = Files.walk(artifactDir)) {
            stream.sorted(Comparator.reverseOrder()).forEach(path -> {
                try {
                    Files.deleteIfExists(path);
                } catch (IOException ignored) {
                    // 残留文件不影响调用结果
                }
            });
        } catch (IOException e) {
            log.warn("清理插件产出目录失败: {}", e.getMessage());
        }
    }

    private String describe(Throwable e) {
        String message = e.getMessage();
        return message == null || message.isBlank() ? e.getClass().getSimpleName() : message;
    }

    private String missingConfigMessage(String pluginKey, PluginRuntimeConfig config) {
        return "插件 " + pluginKey + " 缺少必填配置: " + String.join(", ", config.missingRequired())
                + "，请在插件管理 > 配置中补全";
    }

    /**
     * 类名 → 工具名: BaiduSearchTool → baidu_search_tool
     */
    private String classNameToToolName(String className) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < className.length(); i++) {
            char c = className.charAt(i);
            if (i > 0 && Character.isUpperCase(c)) {
                sb.append('_');
            }
            sb.append(Character.toLowerCase(c));
        }
        return sb.toString();
    }

    /** worker 进程超时（进程已被强杀）。用于在 executeGuarded 中触发熔断 */
    private static final class PluginTimeoutException extends RuntimeException {
        private PluginTimeoutException(String message) {
            super(message);
        }
    }

    private record PluginClassLoader(URLClassLoader classLoader, Map<String, Class<?>> toolClassMap,
                                     Path classesDir) {}
}
