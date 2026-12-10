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

import cn.xjbpm.rule.chat.dto.OpenAiChatRequest;
import cn.xjbpm.rule.common.utils.JsonUtils;
import cn.xjbpm.rule.common.utils.LogMaskUtils;
import cn.xjbpm.rule.converter.ConverterHolder;
import cn.xjbpm.rule.mcp.config.McpServerProperties;
import cn.xjbpm.rule.repository.McpServerRepository;
import cn.xjbpm.rule.repository.entity.McpServerEntity;
import cn.xjbpm.rule.security.EgressPolicy;
import cn.xjbpm.rule.vo.McpServerVO;
import cn.xjbpm.rule.constant.HttpHeaders;
import io.modelcontextprotocol.client.McpClient;
import io.modelcontextprotocol.client.McpSyncClient;
import io.modelcontextprotocol.client.transport.HttpClientSseClientTransport;
import io.modelcontextprotocol.client.transport.HttpClientStreamableHttpTransport;
import io.modelcontextprotocol.spec.McpSchema;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.net.http.HttpRequest;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;

/**
 * 外部 MCP 客户端连接管理器
 * <p>
 * 管理与所有外部 MCP 服务器的连接生命周期，
 * 提供工具发现和执行能力。
 * <p>
 * 连接与探活都是网络 IO：启动时放到后台线程，心跳则并发执行，避免一个连不上的服务器
 * 把启动或整轮心跳按服务器数量线性拖慢；连接池与客户端表的替换在锁内完成，IO 一律在锁外。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class McpClientManager {

    /** clientInfo 声明的客户端版本 */
    private static final String MCP_CLIENT_VERSION = "1.0.0";

    private final McpServerRepository mcpServerRepository;
    @SuppressWarnings("unused")
    private final ConverterHolder converterHolder;
    private final EgressPolicy egressPolicy;
    /** 心跳开关、熔断阈值与 IO 线程数；每次心跳/失败时读取，改配置后立即生效 */
    private final McpServerProperties mcpProperties;

    /** 飞书 TAT 动态获取（authType=LARK_TAT 时使用） */
    private final LarkTenantTokenProvider larkTenantTokenProvider;

    /** 活跃的 MCP 客户端连接，key = serverId */
    private final Map<Long, McpSyncClient> clients = new ConcurrentHashMap<>();

    /** 缓存的工具定义，key = serverId */
    private final Map<Long, List<ExternalToolInfo>> toolCache = new ConcurrentHashMap<>();

    /** 服务器 key -> serverId 的映射，用于快速查找 */
    private final Map<String, Long> keyToIdMap = new ConcurrentHashMap<>();

    /** 执行失败计数与熔断状态，key = serverId */
    private final Map<Long, CircuitState> circuits = new ConcurrentHashMap<>();

    /** 只保护 clients/keyToIdMap 的替换，不做任何网络 IO */
    private final Object clientLock = new Object();

    private volatile ExecutorService ioExecutor;

    @PostConstruct
    public void init() {
        List<McpServerEntity> enabledServers = mcpServerRepository.findByEnabledTrueOrderBySortOrderAscIdAsc();
        if (enabledServers.isEmpty()) {
            return;
        }
        log.info("发现 {} 个已启用的外部 MCP 服务器，后台连接中...", enabledServers.size());
        for (McpServerEntity server : enabledServers) {
            submitIo(() -> {
                try {
                    connect(server);
                    log.info("外部 MCP 服务器连接成功: {} ({})", server.getName(), LogMaskUtils.maskUrl(server.getUrl()));
                } catch (Exception e) {
                    log.warn("连接外部 MCP 服务器失败: {} ({}), 错误: {}", server.getName(),
                            LogMaskUtils.maskUrl(server.getUrl()), e.getMessage());
                    updateServerStatus(server.getId(), McpServerEntity.STATUS_ERROR, e.getMessage());
                }
            });
        }
    }

    /**
     * 定时心跳检测：探活已连接服务器，自动重连断开的服务器。
     * 每台服务器的探活/重连都是独立任务，慢服务器不会排队拖住其他服务器
     */
    @Scheduled(fixedDelayString = "#{${rule.mcp.heartbeat.interval-seconds:60} * 1000}", initialDelayString = "#{${rule.mcp.heartbeat.interval-seconds:60} * 1000}")
    public void heartbeat() {
        if (!mcpProperties.getHeartbeat().isEnabled()) {
            return;
        }

        List<McpServerEntity> enabledServers = mcpServerRepository.findByEnabledTrueOrderBySortOrderAscIdAsc();
        if (enabledServers.isEmpty()) {
            return;
        }
        for (McpServerEntity server : enabledServers) {
            submitIo(() -> heartbeatServer(server));
        }
    }

    private void heartbeatServer(McpServerEntity server) {
        Long serverId = server.getId();
        try {
            if (clients.containsKey(serverId)) {
                if (probe(serverId)) {
                    return;
                }
                log.warn("MCP 心跳检测失败，断开连接: {} (serverId={})", server.getName(), serverId);
                disconnect(serverId);
                updateServerStatus(serverId, McpServerEntity.STATUS_ERROR, "心跳检测失败");
            }
            tryReconnect(server);
        } catch (Exception e) {
            log.warn("MCP 心跳任务异常: serverId={}, error={}", serverId, e.getMessage());
        }
    }

    /**
     * 探测服务器连接是否存活；探活成功即认为服务器已恢复，清空熔断计数
     */
    private boolean probe(Long serverId) {
        McpSyncClient client = clients.get(serverId);
        if (client == null) {
            return false;
        }
        try {
            client.listTools();
            CircuitState circuit = circuits.computeIfAbsent(serverId, key -> new CircuitState());
            circuit.failures.set(0);
            circuit.openUntil = 0L;
            return true;
        } catch (Exception e) {
            log.debug("MCP 探活失败: serverId={}, error={}", serverId, e.getMessage());
            return false;
        }
    }

    /**
     * 尝试重连服务器
     */
    private void tryReconnect(McpServerEntity server) {
        try {
            connect(server);
            log.info("MCP 自动重连成功: {} (serverId={})", server.getName(), server.getId());
        } catch (Exception e) {
            log.warn("MCP 自动重连失败: {} (serverId={}), error={}", server.getName(), server.getId(), e.getMessage());
            updateServerStatus(server.getId(), McpServerEntity.STATUS_ERROR, e.getMessage());
        }
    }

    @PreDestroy
    public void destroy() {
        log.info("关闭所有外部 MCP 客户端连接...");
        ExecutorService pool = ioExecutor;
        if (pool != null) {
            pool.shutdownNow();
        }
        for (var entry : clients.entrySet()) {
            try {
                entry.getValue().close();
                log.debug("已关闭 MCP 客户端: serverId={}", entry.getKey());
            } catch (Exception e) {
                log.warn("关闭 MCP 客户端异常: serverId={}", entry.getKey(), e);
            }
        }
        clients.clear();
        toolCache.clear();
        keyToIdMap.clear();
        circuits.clear();
    }

    /**
     * 连接到外部 MCP 服务器。
     * <p>
     * 建连与 initialize 都是网络调用，全部在锁外完成，成功后才替换客户端表；
     * 旧客户端在新连接就绪后才关闭，连接失败时原有可用连接不受影响
     */
    public void connect(McpServerEntity server) {
        egressPolicy.checkMcp(server.getUrl());

        String transportType = server.getTransportType() != null ? server.getTransportType() : "STREAMABLE_HTTP";
        log.info("正在连接外部 MCP 服务器: {} ({}) [{}] authType={}", server.getName(), LogMaskUtils.maskUrl(server.getUrl()), transportType, server.getAuthType());

        Consumer<HttpRequest.Builder> customizer = buildRequestCustomizer(server);

        int timeoutSec = server.getTimeoutSeconds() != null ? server.getTimeoutSeconds() : 30;
        McpSyncClient client;
        if ("SSE".equalsIgnoreCase(transportType)) {
            var transport = HttpClientSseClientTransport.builder(server.getUrl())
                    .customizeRequest(customizer)
                    .build();
            client = McpClient.sync(transport)
                    .requestTimeout(java.time.Duration.ofSeconds(timeoutSec))
                    .clientInfo(new McpSchema.Implementation("xj-rule-engine", MCP_CLIENT_VERSION))
                    .build();
        } else {
            var transport = HttpClientStreamableHttpTransport.builder(server.getUrl())
                    .customizeRequest(customizer)
                    .build();
            client = McpClient.sync(transport)
                    .requestTimeout(java.time.Duration.ofSeconds(timeoutSec))
                    .clientInfo(new McpSchema.Implementation("xj-rule-engine", MCP_CLIENT_VERSION))
                    .build();
        }

        client.initialize();
        log.info("外部 MCP 服务器连接成功: {} ({})", server.getName(), LogMaskUtils.maskUrl(server.getUrl()));

        McpSyncClient previous;
        synchronized (clientLock) {
            previous = clients.put(server.getId(), client);
            keyToIdMap.values().remove(server.getId());
            keyToIdMap.put(server.getServerKey(), server.getId());
        }
        closeQuietly(previous, server.getId());
        circuits.remove(server.getId());
        updateServerStatus(server.getId(), McpServerEntity.STATUS_CONNECTED, null);

        // 发现工具
        discoverTools(server.getId());
    }

    /**
     * 断开与外部 MCP 服务器的连接。关客户端在锁外进行，不阻塞其他服务器的连接/调用
     */
    public void disconnect(Long serverId) {
        McpSyncClient existing;
        synchronized (clientLock) {
            existing = clients.remove(serverId);
            keyToIdMap.values().remove(serverId);
        }
        toolCache.remove(serverId);
        circuits.remove(serverId);
        closeQuietly(existing, serverId);
    }

    private void closeQuietly(McpSyncClient client, Long serverId) {
        if (client == null) {
            return;
        }
        try {
            client.close();
        } catch (Exception e) {
            log.warn("关闭 MCP 客户端异常: serverId={}", serverId, e);
        }
    }

    private void submitIo(Runnable task) {
        try {
            ioExecutor().execute(task);
        } catch (RejectedExecutionException e) {
            log.warn("MCP 后台任务队列已满，本轮跳过（等待下一轮心跳）");
        }
    }

    /**
     * 连接/探活线程池：数量固定，所有任务都是“可能卡在网络上”的，不能无限扩
     */
    private ExecutorService ioExecutor() {
        ExecutorService pool = ioExecutor;
        if (pool != null) {
            return pool;
        }
        synchronized (this) {
            if (ioExecutor == null) {
                int threads = mcpProperties.getIoThreads() > 0 ? mcpProperties.getIoThreads() : 4;
                ioExecutor = new ThreadPoolExecutor(threads, threads, 60L, TimeUnit.SECONDS,
                        new LinkedBlockingQueue<>(threads * 8), r -> {
                    Thread thread = new Thread(r, "mcp-io");
                    thread.setDaemon(true);
                    return thread;
                }, new ThreadPoolExecutor.AbortPolicy());
            }
            return ioExecutor;
        }
    }

    /**
     * 发现外部 MCP 服务器的工具
     */
    public List<ExternalToolInfo> discoverTools(Long serverId) {
        McpSyncClient client = clients.get(serverId);
        if (client == null) {
            log.warn("MCP 客户端不存在: serverId={}", serverId);
            return List.of();
        }

        try {
            McpSchema.ListToolsResult result = client.listTools();
            List<ExternalToolInfo> tools = new ArrayList<>();
            if (result.tools() != null) {
                for (McpSchema.Tool tool : result.tools()) {
                    ExternalToolInfo info = new ExternalToolInfo();
                    info.name = tool.name();
                    info.description = tool.description();
                    info.inputSchema = tool.inputSchema();
                    tools.add(info);
                }
            }
            toolCache.put(serverId, tools);

            // 更新最后同步时间
            mcpServerRepository.findById(serverId).ifPresent(entity -> {
                entity.setLastSyncTime(java.time.LocalDateTime.now());
                mcpServerRepository.save(entity);
            });

            log.info("从 MCP 服务器 (serverId={}) 发现 {} 个工具", serverId, tools.size());
            return tools;
        } catch (Exception e) {
            log.error("发现 MCP 工具失败: serverId={}", serverId, e);
            updateServerStatus(serverId, McpServerEntity.STATUS_ERROR, e.getMessage());
            return List.of();
        }
    }

    /**
     * 执行外部 MCP 工具
     */
    public String executeTool(Long serverId, String toolName, Map<String, Object> arguments) {
        McpSyncClient client = clients.get(serverId);
        if (client == null) {
            return "错误: MCP 服务器未连接 (serverId=" + serverId + ")";
        }

        CircuitState circuit = circuits.computeIfAbsent(serverId, key -> new CircuitState());
        long openUntil = circuit.openUntil;
        if (openUntil > System.currentTimeMillis()) {
            // 熔断期间直接失败：别再让每次工具调用都陪服务器等一遍网络超时
            return "错误: MCP 服务器连续失败，暂时不可用（剩余 "
                    + ((openUntil - System.currentTimeMillis()) / 1000 + 1) + " 秒，serverId=" + serverId + "）";
        }

        try {
            log.info("调用外部 MCP 工具: serverId={}, tool={}, args={}", serverId, toolName,
                    LogMaskUtils.maskAndAbbreviate(String.valueOf(arguments), 500));
            McpSchema.CallToolResult result = client.callTool(new McpSchema.CallToolRequest(toolName, arguments));
            circuit.failures.set(0);

            if (result.content() != null && !result.content().isEmpty()) {
                McpSchema.Content content = result.content().get(0);
                if (content instanceof McpSchema.TextContent tc) {
                    return tc.text();
                }
            }
            return result.isError() ? "工具执行失败" : "{}";
        } catch (Exception e) {
            log.error("外部 MCP 工具执行异常: serverId={}, tool={}", serverId, toolName, e);
            if (isTimeoutException(e)) {
                log.warn("MCP 工具调用超时 (serverId={}, tool={}): {}", serverId, toolName, e.getMessage());
                tripCircuit(serverId, circuit, "调用超时");
                return "执行超时: " + e.getMessage();
            }
            tripCircuit(serverId, circuit, e.getMessage());
            updateServerStatus(serverId, McpServerEntity.STATUS_ERROR, e.getMessage());
            return "执行异常: " + e.getMessage();
        }
    }

    /**
     * 连续失败达到阈值就熔断一段时间。心跳探活成功会清掉熔断状态，
     * 所以这里不需要单独的“半开”状态：恢复由探活负责
     */
    private void tripCircuit(Long serverId, CircuitState circuit, String reason) {
        int threshold = mcpProperties.getBreakerThreshold() > 0 ? mcpProperties.getBreakerThreshold() : 3;
        int failures = circuit.failures.incrementAndGet();
        if (failures < threshold) {
            return;
        }
        long seconds = mcpProperties.getBreakerSeconds() > 0 ? mcpProperties.getBreakerSeconds() : 120;
        circuit.openUntil = System.currentTimeMillis() + seconds * 1000L;
        circuit.failures.set(0);
        log.warn("MCP 服务器连续失败，熔断 {}s: serverId={}, reason={}", seconds, serverId, reason);
    }

    private static final class CircuitState {
        private final AtomicInteger failures = new AtomicInteger();
        private volatile long openUntil;
    }

    /**
     * 测试连接（不持久化状态）
     */
    public McpServerVO.TestResult testConnection(McpServerEntity server) {
        McpServerVO.TestResult result = new McpServerVO.TestResult();
        McpSyncClient testClient = null;

        try {
            egressPolicy.checkMcp(server.getUrl());
            Consumer<HttpRequest.Builder> customizer = buildRequestCustomizer(server);

            String transportType = server.getTransportType() != null ? server.getTransportType() : "STREAMABLE_HTTP";

            int timeoutSec = server.getTimeoutSeconds() != null ? server.getTimeoutSeconds() : 30;
            if ("SSE".equalsIgnoreCase(transportType)) {
                var transport = HttpClientSseClientTransport.builder(server.getUrl())
                        .customizeRequest(customizer)
                        .build();
                testClient = McpClient.sync(transport)
                        .requestTimeout(java.time.Duration.ofSeconds(timeoutSec))
                        .clientInfo(new McpSchema.Implementation("xj-rule-engine-test", MCP_CLIENT_VERSION))
                        .build();
            } else {
                var transport = HttpClientStreamableHttpTransport.builder(server.getUrl())
                        .customizeRequest(customizer)
                        .build();
                testClient = McpClient.sync(transport)
                        .requestTimeout(java.time.Duration.ofSeconds(timeoutSec))
                        .clientInfo(new McpSchema.Implementation("xj-rule-engine-test", MCP_CLIENT_VERSION))
                        .build();
            }

            testClient.initialize();

            McpSchema.ListToolsResult toolsResult = testClient.listTools();
            List<McpServerVO.TestResult.ToolInfo> toolInfos = new ArrayList<>();
            if (toolsResult.tools() != null) {
                for (McpSchema.Tool tool : toolsResult.tools()) {
                    McpServerVO.TestResult.ToolInfo info = new McpServerVO.TestResult.ToolInfo();
                    info.setName(tool.name());
                    info.setDescription(tool.description());
                    toolInfos.add(info);
                }
            }

            result.setSuccess(true);
            result.setMessage("连接成功");
            result.setToolCount(toolInfos.size());
            result.setTools(toolInfos);
            
            // 更新服务器状态为已连接
            if (server.getId() != null) {
                circuits.remove(server.getId());
                updateServerStatus(server.getId(), McpServerEntity.STATUS_CONNECTED, null);
            }
        } catch (Exception e) {
            log.warn("测试 MCP 连接失败: {} ({})", server.getName(), LogMaskUtils.maskUrl(server.getUrl()), e);
            result.setSuccess(false);
            result.setMessage("连接失败: " + e.getMessage());
            result.setToolCount(0);
            result.setTools(List.of());
            
            // 更新服务器状态为异常
            if (server.getId() != null) {
                updateServerStatus(server.getId(), McpServerEntity.STATUS_ERROR, e.getMessage());
            }
        } finally {
            if (testClient != null) {
                try {
                    testClient.close();
                } catch (Exception ignored) {
                }
            }
        }

        return result;
    }

    /**
     * 获取所有外部工具定义（转换为 OpenAI 格式）
     */
    public List<OpenAiChatRequest.ToolDefinition> getAllExternalToolDefinitions() {
        List<OpenAiChatRequest.ToolDefinition> defs = new ArrayList<>();
        for (var entry : toolCache.entrySet()) {
            Long serverId = entry.getKey();
            String serverKey = findServerKey(serverId);
            if (serverKey == null) continue;

            // 获取工具过滤列表
            Set<String> filter = getToolFilter(serverId);

            for (ExternalToolInfo tool : entry.getValue()) {
                if (!filter.isEmpty() && !filter.contains(tool.name)) {
                    continue;
                }
                defs.add(toOpenAiTool(serverKey, tool));
            }
        }
        return defs;
    }

    /**
     * 外部工具路由：serverId + 原始工具名的精确组合。
     * <p>
     * 不能用“前缀匹配”推断归属：serverKey 之间可能互为前缀（如 git 与 git_lab），
     * 前缀匹配会把 mcp_git_lab_x 错路由到 git。必须与已注册工具定义逐项精确比对。
     */
    public record ExternalToolRoute(Long serverId, String serverKey, String originalName) {
    }

    /**
     * 解析外部工具路由；工具名不存在、所属服务已删除或被过滤时返回 null。
     */
    public ExternalToolRoute resolveExternalToolRoute(String toolName) {
        if (toolName == null || !toolName.startsWith("mcp_")) {
            return null;
        }
        for (var entry : toolCache.entrySet()) {
            Long serverId = entry.getKey();
            String serverKey = findServerKey(serverId);
            if (serverKey == null) {
                continue;
            }
            String prefix = "mcp_" + serverKey + "_";
            if (!toolName.startsWith(prefix)) {
                continue;
            }
            String originalName = toolName.substring(prefix.length());
            Set<String> filter = getToolFilter(serverId);
            for (ExternalToolInfo tool : entry.getValue()) {
                if (tool.name.equals(originalName)
                        && (filter.isEmpty() || filter.contains(tool.name))) {
                    return new ExternalToolRoute(serverId, serverKey, originalName);
                }
            }
        }
        return null;
    }

    /**
     * 检查工具名是否是外部工具，如果是则返回 serverId，否则返回 null
     */
    public Long resolveExternalTool(String toolName) {
        ExternalToolRoute route = resolveExternalToolRoute(toolName);
        return route == null ? null : route.serverId();
    }

    /**
     * 从外部工具名中解析出 serverKey
     * <p>
     * 工具名格式: mcp_{serverKey}_{originalToolName}
     */
    public String resolveServerKeyForTool(String toolName) {
        ExternalToolRoute route = resolveExternalToolRoute(toolName);
        return route == null ? null : route.serverKey();
    }

    /**
     * 从外部工具名中提取原始工具名
     */
    public String extractOriginalToolName(String toolName, String serverKey) {
        ExternalToolRoute route = resolveExternalToolRoute(toolName);
        if (route != null) {
            return route.originalName();
        }
        String prefix = "mcp_" + serverKey + "_";
        if (toolName.startsWith(prefix)) {
            return toolName.substring(prefix.length());
        }
        return toolName;
    }

    public boolean isConnected(Long serverId) {
        return clients.containsKey(serverId);
    }

    public int getToolCount(Long serverId) {
        List<ExternalToolInfo> tools = toolCache.get(serverId);
        return tools != null ? tools.size() : 0;
    }

    public List<ExternalToolInfo> getTools(Long serverId) {
        List<ExternalToolInfo> tools = toolCache.get(serverId);
        return tools != null ? tools : List.of();
    }

    // ---- 内部方法 ----

    /**
     * 根据 serverId 查找 serverKey
     */
    public String findServerKey(Long serverId) {
        for (var entry : keyToIdMap.entrySet()) {
            if (entry.getValue().equals(serverId)) {
                return entry.getKey();
            }
        }
        return null;
    }

    /**
     * 获取工具缓存（供 ToolRegistryService 使用）
     */
    public Map<Long, List<ExternalToolInfo>> getToolCache() {
        return toolCache;
    }

    private Set<String> getToolFilter(Long serverId) {
        return mcpServerRepository.findById(serverId)
                .map(entity -> {
                    if (entity.getToolFilter() != null && !entity.getToolFilter().isBlank()) {
                        try {
                            List<String> list = JsonUtils.json2List(entity.getToolFilter(), String.class);
                            return new HashSet<>(list);
                        } catch (Exception e) {
                            return Set.<String>of();
                        }
                    }
                    return Set.<String>of();
                })
                .orElse(Set.of());
    }

    private boolean isTimeoutException(Throwable e) {
        Throwable current = e;
        while (current != null) {
            if (current instanceof java.util.concurrent.TimeoutException) {
                return true;
            }
            String msg = current.getMessage();
            if (msg != null && (msg.contains("timeout") || msg.contains("Timeout") || msg.contains("timed out"))) {
                return true;
            }
            current = current.getCause();
        }
        return false;
    }

    private void updateServerStatus(Long serverId, String status, String error) {
        mcpServerRepository.findById(serverId).ifPresent(entity -> {
            entity.setStatus(status);
            entity.setLastError(error != null && error.length() > 1000 ? error.substring(0, 1000) : error);
            mcpServerRepository.save(entity);
        });
    }

    private Consumer<HttpRequest.Builder> buildRequestCustomizer(McpServerEntity server) {
        return request -> {
            log.debug("MCP 请求定制开始: serverId={}, authType={}, url={}", server.getId(), server.getAuthType(), LogMaskUtils.maskUrl(server.getUrl()));
            applyAuth(request, server);
            applyHeaders(request, server);
        };
    }

    @SuppressWarnings("unchecked")
    private void applyAuth(HttpRequest.Builder request, McpServerEntity server) {
        if (server.getAuthType() == null || "NONE".equalsIgnoreCase(server.getAuthType())) {
            log.debug("MCP 认证跳过: serverId={}, authType=NONE", server.getId());
            return;
        }
        if (server.getAuthConfig() == null || server.getAuthConfig().isBlank()) {
            log.warn("MCP 认证配置为空: serverId={}, authType={}", server.getId(), server.getAuthType());
            return;
        }
        Map<String, Object> config;
        try {
            config = JsonUtils.json2Obj(server.getAuthConfig(), Map.class);
        } catch (Exception e) {
            log.warn("解析认证配置失败: serverId={}, authType={}", server.getId(), server.getAuthType(), e);
            return;
        }
        log.debug("MCP 认证配置(serverId={}): authType={}, keys={}", server.getId(), server.getAuthType(),
                config == null ? "[]" : config.keySet());
        if (config == null || config.isEmpty()) {
            log.warn("MCP 认证配置解析结果为空: serverId={}", server.getId());
            return;
        }
        String authType = server.getAuthType().toUpperCase();
        if ("API_KEY".equals(authType)) {
            String keyName = (String) config.getOrDefault("keyName", "X-API-Key");
            String keyValue = (String) config.get("apiKey");
            if (keyValue != null) {
                request.header(keyName, keyValue);
                log.info("MCP 认证头已设置: serverId={}, header={}", server.getId(), keyName);
            } else {
                log.warn("MCP API Key 值为null: serverId={}, config keys={}", server.getId(), config.keySet());
            }
        } else if ("BEARER_TOKEN".equals(authType)) {
            String token = (String) config.get("token");
            if (token != null) {
                request.header(HttpHeaders.AUTHORIZATION, HttpHeaders.BEARER_PREFIX + token);
                log.info("MCP Bearer Token 已设置: serverId={}", server.getId());
            } else {
                log.warn("MCP Bearer Token 值为null: serverId={}", server.getId());
            }
        } else if ("LARK_TAT".equals(authType)) {
            String appId = (String) config.get("appId");
            String appSecret = (String) config.get("appSecret");
            if (appId == null || appId.isBlank() || appSecret == null || appSecret.isBlank()) {
                throw new IllegalStateException("飞书认证缺少 appId/appSecret 配置");
            }
            // token 获取失败直接抛给调用方，避免请求带着空凭证出去只得到模糊的 401
            request.header("X-Lark-MCP-TAT", larkTenantTokenProvider.getToken(appId, appSecret));
            log.debug("MCP 飞书 TAT 已设置: serverId={}", server.getId());
        } else {
            log.warn("MCP 未知认证类型: serverId={}, authType={}", server.getId(), authType);
        }
    }

    private void applyHeaders(HttpRequest.Builder request, McpServerEntity server) {
        if (server.getHeaders() == null || server.getHeaders().isBlank()) {
            return;
        }
        try {
            @SuppressWarnings("unchecked")
            Map<String, String> headers = JsonUtils.json2Obj(server.getHeaders(), Map.class);
            for (var entry : headers.entrySet()) {
                request.header(entry.getKey(), entry.getValue());
            }
        } catch (Exception e) {
            log.warn("解析自定义请求头失败: serverId={}", server.getId(), e);
        }
    }

    private OpenAiChatRequest.ToolDefinition toOpenAiTool(String serverKey, ExternalToolInfo tool) {
        Map<String, Object> function = new LinkedHashMap<>();
        function.put("name", "mcp_" + serverKey + "_" + tool.name);
        function.put("description", "[MCP:" + serverKey + "] " + (tool.description != null ? tool.description : tool.name));

        Map<String, Object> parameters = new LinkedHashMap<>();
        if (tool.inputSchema != null) {
            Map<String, Object> defs = tool.inputSchema.defs();
            Map<String, Object> properties = tool.inputSchema.properties() != null
                    ? new LinkedHashMap<>(tool.inputSchema.properties()) : Map.of();
            List<String> required = tool.inputSchema.required() != null
                    ? new ArrayList<>(tool.inputSchema.required()) : List.of();

            if (defs != null && !defs.isEmpty()) {
                properties = resolveRefsInMap(properties, defs);
            }

            parameters.put("type", "object");
            parameters.put("properties", properties);
            parameters.put("required", required);
        } else {
            parameters.put("type", "object");
            parameters.put("properties", Map.of());
            parameters.put("required", List.of());
        }

        function.put("parameters", parameters);

        OpenAiChatRequest.ToolDefinition def = new OpenAiChatRequest.ToolDefinition();
        def.setType("function");
        def.setFunction(function);
        return def;
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> resolveRefsInMap(Map<String, Object> map, Map<String, Object> defs) {
        Map<String, Object> resolved = new LinkedHashMap<>();
        for (var entry : map.entrySet()) {
            String key = entry.getKey();
            Object value = entry.getValue();
            if (key.equals("$defs") || key.equals("definitions")) {
                continue;
            }
            resolved.put(key, resolveRefsInValue(value, defs));
        }
        return resolved;
    }

    @SuppressWarnings("unchecked")
    private Object resolveRefsInValue(Object value, Map<String, Object> defs) {
        if (value instanceof Map<?, ?> map) {
            String ref = (String) map.get("$ref");
            if (ref != null) {
                String defName = ref.substring(ref.lastIndexOf('/') + 1);
                Object defSchema = defs.get(defName);
                if (defSchema instanceof Map<?, ?> defMap) {
                    return resolveRefsInMap(new LinkedHashMap<>((Map<String, Object>) defMap), defs);
                }
                return Map.of("type", "object");
            }
            return resolveRefsInMap(new LinkedHashMap<>((Map<String, Object>) map), defs);
        }
        if (value instanceof List<?> list) {
            List<Object> resolved = new ArrayList<>();
            for (Object item : list) {
                resolved.add(resolveRefsInValue(item, defs));
            }
            return resolved;
        }
        return value;
    }

    /**
     * 外部工具信息
     */
    public static class ExternalToolInfo {
        public String name;
        public String description;
        public McpSchema.JsonSchema inputSchema;
    }
}
