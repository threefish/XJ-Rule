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

package cn.xjbpm.rule.channel.wecom;

import cn.hutool.core.util.IdUtil;
import cn.xjbpm.rule.properties.WeComAiBotProperties;
import cn.xjbpm.rule.security.EgressPolicy;
import lombok.extern.slf4j.Slf4j;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.WebSocket;
import java.nio.ByteBuffer;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

/**
 * 企业微信智能机器人长连接客户端。
 * <p>
 * 建连后发送 {@code aibot_subscribe} 订阅，之后按心跳间隔 ping；断线指数退避重连。
 * 出站帧走单条串行队列，保证同一 req_id 的回复按顺序发出（协议要求）；
 * 收到 {@code disconnected_event}（同机器人已有新连接）时永久停止，
 * 否则两个实例会互相顶号形成踢线循环。
 * <p>
 * 这里只用 JDK 内置 WebSocket，不引入第三方 WS 库，也不反射改写任何库内部字段。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
@Slf4j
public class WeComAiBotClient {

    private final Long connectionId;
    private final String botId;
    private final String secret;
    private final WeComAiBotProperties properties;
    private final EgressPolicy egressPolicy;
    private final Consumer<WeComAiBotFrames.Frame> frameConsumer;

    private final URI uri;
    private final String host;
    private final HttpClient httpClient;
    private final BlockingQueue<OutboundFrame> outbound;

    /**
     * req_id -> 等待回执的请求。协议的回执帧没有 cmd，只能靠 headers.req_id 关联；
     * 素材上传是三步请求/回执，不建立这条通道就拿不到 upload_id 与 media_id。
     */
    private final Map<String, CompletableFuture<WeComAiBotFrames.Frame>> pendingRequests = new ConcurrentHashMap<>();

    private final AtomicBoolean stopped = new AtomicBoolean(false);
    private volatile WebSocket webSocket;
    private volatile String subscribeReqId;
    private volatile long backoffSeconds;
    private volatile WeComAiBotStatus status = WeComAiBotStatus.notStarted();
    private ScheduledExecutorService scheduler;
    private ScheduledFuture<?> heartbeat;
    private Thread senderThread;

    private record OutboundFrame(String reqId, String json) {
    }

    public WeComAiBotClient(Long connectionId, String botId, String secret, WeComAiBotProperties properties,
                            EgressPolicy egressPolicy, Consumer<WeComAiBotFrames.Frame> frameConsumer) {
        this.connectionId = connectionId;
        this.botId = botId;
        this.secret = secret;
        this.properties = properties;
        this.egressPolicy = egressPolicy;
        this.frameConsumer = frameConsumer;
        this.uri = URI.create(properties.getWsUrl());
        this.host = uri.getHost();
        this.httpClient = HttpClient.newHttpClient();
        this.outbound = new LinkedBlockingQueue<>(Math.max(16, properties.getSendQueueSize()));
        this.backoffSeconds = properties.getReconnectInitialSeconds();
    }

    /**
     * 启动连接。出站目标先过统一出站策略，白名单非空时必须在其中列出企微域名。
     *
     * @throws SecurityException 目标域名被出站策略拒绝
     */
    public void start() {
        if (botId == null || botId.isBlank() || secret == null || secret.isBlank()) {
            throw new IllegalStateException("企微智能机器人凭据缺少 botId 或 secret");
        }
        egressPolicy.checkHost(host);
        stopped.set(false);
        this.status = WeComAiBotStatus.connecting();
        this.scheduler = Executors.newSingleThreadScheduledExecutor(daemonFactory());
        startSender();
        startHeartbeat();
        dial();
        log.info("企微机器人长连接已启动: connectionId={}, host={}, botId={}", connectionId, host, mask(botId));
    }

    /**
     * 发送一帧。入队即返回，实际发送由串行线程完成。
     *
     * @param cmd   命令
     * @param reqId 回调回复需复用回调帧的 req_id，主动发起传 null
     * @param body  业务体
     * @return true 表示已入队
     */
    public boolean send(String cmd, String reqId, Map<String, Object> body) {
        return enqueue(cmd, reqId == null ? newReqId() : reqId, body);
    }

    /**
     * 发起一次需要回执的请求，按 headers.req_id 关联回执帧。
     * <p>
     * 素材上传的三步都要读回执里的 upload_id / media_id，而 {@link #send} 是发完即忘，
     * 上传流程只能走这里。超时、连接断开、主动停止都会让 future 异常结束，
     * 调用方不必自己再加一层等待超时。
     *
     * @param cmd            命令
     * @param body           业务体
     * @param timeoutSeconds 等待回执上限（秒）
     * @return 回执帧，errcode 由调用方判断
     */
    public CompletableFuture<WeComAiBotFrames.Frame> request(String cmd, Map<String, Object> body,
                                                            int timeoutSeconds) {
        if (stopped.get()) {
            return CompletableFuture.failedFuture(new IllegalStateException("企微机器人连接已停止"));
        }
        String reqId = newReqId();
        CompletableFuture<WeComAiBotFrames.Frame> future = new CompletableFuture<>();
        pendingRequests.put(reqId, future);
        future.whenComplete((frame, error) -> pendingRequests.remove(reqId, future));
        if (!enqueue(cmd, reqId, body)) {
            future.completeExceptionally(new IllegalStateException("企微机器人出站队列已满，无法发送 " + cmd));
            return future;
        }
        return future.orTimeout(Math.max(1, timeoutSeconds), TimeUnit.SECONDS);
    }

    private boolean enqueue(String cmd, String reqId, Map<String, Object> body) {
        if (stopped.get()) {
            return false;
        }
        String frame = WeComAiBotFrames.encode(cmd, reqId, body);
        if (!outbound.offer(new OutboundFrame(reqId, frame))) {
            log.warn("企微机器人出站队列已满，丢弃帧: connectionId={}, cmd={}", connectionId, cmd);
            return false;
        }
        return true;
    }

    /**
     * 主动断开并停止重连。
     */
    public void stop() {
        if (!stopped.compareAndSet(false, true)) {
            return;
        }
        // 被顶号与出站被拒是比「主动停止」更具体的死因，清理动作相同，但展示不能降级成普通停止
        if (status.reason() != WeComAiBotStatus.Reason.KICKED
                && status.reason() != WeComAiBotStatus.Reason.EGRESS_DENIED) {
            this.status = WeComAiBotStatus.stopped();
        }
        closeQuietly();
        failAllPending("企微机器人连接已停止");
        if (heartbeat != null) {
            heartbeat.cancel(false);
        }
        if (scheduler != null) {
            scheduler.shutdownNow();
        }
        if (senderThread != null) {
            senderThread.interrupt();
        }
        log.info("企微机器人长连接已停止: connectionId={}, botId={}", connectionId, mask(botId));
    }

    private void dial() {
        if (stopped.get()) {
            return;
        }
        httpClient.newWebSocketBuilder()
                .connectTimeout(Duration.ofSeconds(properties.getConnectTimeoutSeconds()))
                .buildAsync(uri, new Listener())
                .whenComplete((socket, error) -> {
                    if (error != null) {
                        log.warn("企微机器人建连失败: connectionId={}, host={}, error={}",
                                connectionId, host, rootMessage(error));
                        scheduleReconnect("建连失败: " + rootMessage(error));
                        return;
                    }
                    // 正常路径已在 onOpen 里挂上；这里只兜底，且不能覆盖更新后的连接
                    if (this.webSocket == null) {
                        this.webSocket = socket;
                    }
                });
    }

    /**
     * 握手成功后先订阅；官方要求订阅成功后勿反复请求，否则会触发频率限制。
     */
    private void subscribe() {
        String reqId = newReqId();
        subscribeReqId = reqId;
        send(WeComAiBotFrames.CMD_SUBSCRIBE, reqId, WeComAiBotFrames.subscribeBody(botId, secret));
    }

    private void startSender() {
        senderThread = new Thread(this::pumpOutbound, "wecom-aibot-sender-" + connectionId);
        senderThread.setDaemon(true);
        senderThread.start();
    }

    private void pumpOutbound() {
        while (!stopped.get()) {
            OutboundFrame frame;
            try {
                frame = outbound.poll(1, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            }
            if (frame == null) {
                continue;
            }
            WebSocket socket = webSocket;
            if (socket == null) {
                log.warn("企微机器人连接未就绪，丢弃出站帧: connectionId={}", connectionId);
                failPending(frame.reqId(), new IllegalStateException("企微机器人连接未就绪"));
                continue;
            }
            try {
                socket.sendText(frame.json(), true).get(properties.getSendTimeoutSeconds(), TimeUnit.SECONDS);
            } catch (Exception e) {
                log.warn("企微机器人发送失败: connectionId={}, error={}", connectionId, rootMessage(e));
                failPending(frame.reqId(), e);
            }
        }
    }

    private void failPending(String reqId, Throwable cause) {
        if (reqId == null) {
            return;
        }
        CompletableFuture<WeComAiBotFrames.Frame> pending = pendingRequests.remove(reqId);
        if (pending != null) {
            pending.completeExceptionally(cause);
        }
    }

    /**
     * 连接断开时立刻让等待方失败，而不是让每一步上传都干等超时。
     */
    private void failAllPending(String reason) {
        if (pendingRequests.isEmpty()) {
            return;
        }
        for (String reqId : pendingRequests.keySet()) {
            failPending(reqId, new IllegalStateException(reason));
        }
    }

    private void startHeartbeat() {
        long seconds = Math.max(5, properties.getHeartbeatSeconds());
        heartbeat = scheduler.scheduleWithFixedDelay(() -> {
            if (webSocket != null) {
                send(WeComAiBotFrames.CMD_PING, newReqId(), null);
            }
        }, seconds, seconds, TimeUnit.SECONDS);
    }

    void scheduleReconnect(String cause) {
        if (stopped.get()) {
            return;
        }
        this.webSocket = null;
        failAllPending("企微机器人连接已断开");
        long delay = currentBackoff();
        this.status = WeComAiBotStatus.reconnecting(cause, delay);
        log.info("企微机器人将在 {} 秒后重连: connectionId={}, cause={}", delay, connectionId, cause);
        try {
            scheduler.schedule(this::reconnect, delay, TimeUnit.SECONDS);
        } catch (Exception e) {
            log.warn("企微机器人重连调度失败: connectionId={}, error={}", connectionId, e.getMessage());
        }
    }

    void reconnect() {
        if (stopped.get()) {
            return;
        }
        try {
            egressPolicy.checkHost(host);
        } catch (Exception e) {
            log.error("企微机器人重连被出站策略拒绝，停止重连: connectionId={}, host={}, error={}",
                    connectionId, host, e.getMessage());
            this.status = WeComAiBotStatus.egressDenied(e.getMessage());
            stop();
            return;
        }
        dial();
    }

    /**
     * 退避递增：本次返回当前值，下一次翻倍，封顶 reconnectMaxSeconds；订阅成功后复位。
     */
    private long currentBackoff() {
        long delay = backoffSeconds;
        backoffSeconds = Math.min(properties.getReconnectMaxSeconds(), Math.max(1, delay * 2));
        return delay;
    }

    /**
     * 被顶号时永久停止：同一个机器人只能有一条有效长连接，新连接完成订阅会踢掉旧连接，
     * 若这里继续重连就会反过来踢掉对方，两个实例形成互相踢线的死循环。
     */
    private void handleKicked(String raw) {
        log.error("企微机器人连接被服务端断开（同一机器人已有新连接完成订阅），本实例停止重连: connectionId={}, botId={}, frame={}",
                connectionId, mask(botId), raw);
        this.status = WeComAiBotStatus.kicked();
        stop();
    }

    private void closeQuietly() {
        WebSocket socket = webSocket;
        this.webSocket = null;
        if (socket != null) {
            try {
                socket.sendClose(WebSocket.NORMAL_CLOSURE, "client stop");
            } catch (Exception e) {
                socket.abort();
            }
        }
    }

    private static String newReqId() {
        return IdUtil.getSnowflakeNextIdStr();
    }

    private ThreadFactory daemonFactory() {
        return runnable -> {
            Thread thread = new Thread(runnable, "wecom-aibot-scheduler-" + connectionId);
            thread.setDaemon(true);
            return thread;
        };
    }

    private static String mask(String value) {
        if (value == null || value.length() <= 6) {
            return "***";
        }
        return value.substring(0, 3) + "***" + value.substring(value.length() - 3);
    }

    private static String rootMessage(Throwable error) {
        Throwable cause = error;
        while (cause.getCause() != null && cause.getCause() != cause) {
            cause = cause.getCause();
        }
        return cause.getClass().getSimpleName() + ": " + cause.getMessage();
    }

    /**
     * 文本帧可能分片到达，需要聚合到 last 标记后再解析。
     */
    private class Listener implements WebSocket.Listener {

        private final StringBuilder buffer = new StringBuilder();

        @Override
        public void onOpen(WebSocket socket) {
            // buildAsync 的完成回调不保证先于 onOpen，晚一步赋值会让订阅帧被发送线程当成「连接未就绪」丢掉
            webSocket = socket;
            socket.request(1);
            subscribe();
        }

        @Override
        public CompletionStage<?> onText(WebSocket socket, CharSequence data, boolean last) {
            buffer.append(data);
            if (last) {
                String raw = buffer.toString();
                buffer.setLength(0);
                handleFrame(raw);
            }
            socket.request(1);
            return null;
        }

        @Override
        public CompletionStage<?> onPing(WebSocket socket, ByteBuffer message) {
            socket.request(1);
            try {
                socket.sendPong(message);
            } catch (Exception e) {
                log.debug("企微机器人响应 ping 失败: connectionId={}, error={}", connectionId, e.getMessage());
            }
            return null;
        }

        @Override
        public CompletionStage<?> onClose(WebSocket socket, int statusCode, String reason) {
            if (stopped.get()) {
                return null;
            }
            log.warn("企微机器人连接被关闭: connectionId={}, status={}, reason={}", connectionId, statusCode, reason);
            scheduleReconnect("连接被关闭: status=" + statusCode + (reason == null || reason.isBlank() ? "" : ", reason=" + reason));
            return null;
        }

        @Override
        public void onError(WebSocket socket, Throwable error) {
            if (stopped.get()) {
                return;
            }
            log.warn("企微机器人连接异常: connectionId={}, error={}", connectionId, rootMessage(error));
            scheduleReconnect("连接异常: " + rootMessage(error));
        }
    }

    /**
     * 处理一帧入站数据。放在外层是为了让状态迁移可单测，不必真的拨号。
     */
    void handleFrame(String raw) {
        // 录制 fixture 时把本 logger 调到 debug 抄帧；原始帧含聊天内容，脱敏前不要提交
        log.debug("企微机器人原始帧: connectionId={}, raw={}", connectionId, raw);
        WeComAiBotFrames.Frame frame = WeComAiBotFrames.parse(raw);
        if (frame == null) {
            log.warn("企微机器人收到无法解析的帧: connectionId={}, raw={}", connectionId, raw);
            return;
        }
        // 回执帧没有 cmd：订阅、心跳、素材上传的每一步回执都靠 req_id 认领
        if (frame.cmd() == null || frame.cmd().isBlank()) {
            handleAck(frame);
            return;
        }
        if (WeComAiBotFrames.CMD_SUBSCRIBE.equals(frame.cmd())) {
            onSubscribeAck(frame);
            return;
        }
        if (WeComAiBotFrames.CMD_EVENT_CALLBACK.equals(frame.cmd()) && raw.contains(WeComAiBotFrames.EVENT_DISCONNECTED)) {
            handleKicked(raw);
            return;
        }
        if (!WeComAiBotFrames.CMD_MSG_CALLBACK.equals(frame.cmd())) {
            log.debug("企微机器人收到非消息帧: connectionId={}, cmd={}, raw={}", connectionId, frame.cmd(), raw);
            return;
        }
        try {
            frameConsumer.accept(frame);
        } catch (Exception e) {
            log.error("处理企微机器人消息失败: connectionId={}, error={}", connectionId, e.getMessage(), e);
        }
    }

    private void handleAck(WeComAiBotFrames.Frame frame) {
        String reqId = frame.reqId();
        if (reqId != null && reqId.equals(subscribeReqId)) {
            onSubscribeAck(frame);
            return;
        }
        CompletableFuture<WeComAiBotFrames.Frame> pending = reqId == null ? null
                : pendingRequests.remove(reqId);
        if (pending != null) {
            pending.complete(frame);
            return;
        }
        log.debug("企微机器人收到未关联的回执帧: connectionId={}, reqId={}, errcode={}, errmsg={}",
                connectionId, reqId, frame.errcode(), frame.errmsg());
    }

    private void onSubscribeAck(WeComAiBotFrames.Frame frame) {
        Integer errcode = frame.errcode();
        if (errcode == null || errcode != 0) {
            this.status = WeComAiBotStatus.subscribeFailed(errcode, frame.errmsg());
            log.error("企微机器人订阅失败: connectionId={}, errcode={}, errmsg={}",
                    connectionId, errcode, frame.errmsg());
            return;
        }
        backoffSeconds = properties.getReconnectInitialSeconds();
        this.status = WeComAiBotStatus.online();
        log.info("企微机器人订阅成功: connectionId={}, botId={}", connectionId, mask(botId));
    }

    public Long getConnectionId() {
        return connectionId;
    }

    /**
     * 当前运行时状态，供连接列表展示；进程内状态，不落库。
     */
    public WeComAiBotStatus status() {
        return status;
    }

    /**
     * 是否已永久停止（主动断开或被顶号）。
     * <p>
     * 注册表里的条目不会因为停止而消失，回复出口必须能区分「还没连上（会重连，可以排队）」
     * 和「已经停了（排队也发不出去）」，否则用户消息会被无声吞掉。
     */
    public boolean isStopped() {
        return stopped.get();
    }
}
