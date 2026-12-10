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

package cn.xjbpm.rule.channel.wechat;

import cn.xjbpm.rule.channel.ChannelInboundRouter;
import cn.xjbpm.rule.channel.ChannelMessageLogService;
import cn.xjbpm.rule.channel.ChannelReplyPort.MediaSource;
import cn.xjbpm.rule.channel.ConversationKey;
import cn.xjbpm.rule.channel.InboundMessage;
import cn.xjbpm.rule.engine.runtime.model.credentials.WeChatBotCredential;
import cn.xjbpm.rule.node.enums.TriggerMode;
import cn.xjbpm.rule.properties.WeChatProperties;
import cn.xjbpm.rule.service.ConnectionStateService;
import lombok.extern.slf4j.Slf4j;

import java.io.IOException;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 个人微信 iLink 长轮询客户端。
 * <p>
 * 收：游标随批落库，重复投递由消息流水唯一键兜底；-14 表示登录态失效，
 * 在原线程暂停后继续轮询，避免「槽位还在、任务已死」导致管理端无法自愈。
 * 发：单线程串行队列，保证同一会话的回复按序发出；出站结果在真正发送后写流水，
 * 不用「入队成功」冒充「送达成功」。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
@Slf4j
public class WeChatILinkClient {

    private static final int MAX_CONSECUTIVE_FAILURES = 3;
    private static final long RETRY_DELAY_MS = 2_000L;
    private static final long BACKOFF_DELAY_MS = 30_000L;
    private static final int MIN_POLL_TIMEOUT_MS = 10_000;
    private static final int MAX_POLL_TIMEOUT_MS = 120_000;

    private final Long connectionId;
    private final WeChatBotCredential credential;
    private final WeChatProperties properties;
    private final WeChatILinkApi iLinkApi;
    private final WeChatMediaUploader mediaUploader;
    private final ChannelInboundRouter inboundRouter;
    private final ChannelMessageLogService messageLogService;
    private final ConnectionStateService connectionStateService;

    private final AtomicBoolean stopped = new AtomicBoolean(true);
    private final Map<String, String> contextTokens = new ConcurrentHashMap<>();
    private final BlockingQueue<OutboundMessage> outboundQueue;

    private volatile WeChatBotStatus status = WeChatBotStatus.notStarted();
    private volatile String baseUrl;
    private volatile String cursor = "";
    private volatile int pollTimeoutMs;
    private Thread poller;
    private Thread sender;

    private record OutboundMessage(String chatId, String contextToken, String text,
                                   String fileName, String mimeType, MediaSource source) {
    }

    public WeChatILinkClient(Long connectionId, WeChatBotCredential credential, WeChatProperties properties,
                             WeChatILinkApi iLinkApi, WeChatMediaUploader mediaUploader,
                             ChannelInboundRouter inboundRouter, ChannelMessageLogService messageLogService,
                             ConnectionStateService connectionStateService) {
        this.connectionId = connectionId;
        this.credential = credential;
        this.properties = properties;
        this.iLinkApi = iLinkApi;
        this.mediaUploader = mediaUploader;
        this.inboundRouter = inboundRouter;
        this.messageLogService = messageLogService;
        this.connectionStateService = connectionStateService;
        this.pollTimeoutMs = Math.max(MIN_POLL_TIMEOUT_MS, properties.getInitialLongPollTimeoutMs());
        this.outboundQueue = new LinkedBlockingQueue<>(Math.max(16, properties.getOutboundQueueSize()));
    }

    /**
     * 启动轮询与出站线程。凭据或接入地址不可用时只置状态，不抛异常：
     * 管理端需要看到失败原因，而不是连接槽位被清掉后什么都不显示。
     */
    public void start() {
        if (!stopped.get()) {
            return;
        }
        if (credential == null || credential.getBotToken() == null || credential.getBotToken().isBlank()) {
            status = WeChatBotStatus.loginExpired("凭据缺少 botToken，请重新扫码");
            log.warn("微信连接缺少凭据，未启动: connectionId={}", connectionId);
            return;
        }
        try {
            baseUrl = iLinkApi.normalizeBaseUrl(credential.getBaseUrl());
        } catch (RuntimeException e) {
            status = WeChatBotStatus.egressDenied(e.getMessage());
            log.warn("微信连接接入地址被拒绝，未启动: connectionId={}, error={}", connectionId, e.getMessage());
            return;
        }
        stopped.set(false);
        status = WeChatBotStatus.connecting();
        cursor = loadCursor();
        startSender();
        startPoller();
        log.info("微信长轮询已启动: connectionId={}, baseUrl={}", connectionId, baseUrl);
    }

    /**
     * 停止轮询与出站线程。可重复调用。
     */
    public void stop() {
        if (stopped.getAndSet(true)) {
            return;
        }
        status = WeChatBotStatus.stopped();
        if (poller != null) {
            poller.interrupt();
        }
        if (sender != null) {
            sender.interrupt();
        }
        log.info("微信长轮询已停止: connectionId={}", connectionId);
    }

    public WeChatBotStatus status() {
        return status;
    }

    public boolean isRunning() {
        return !stopped.get();
    }

    /**
     * 提交一条文本。入队只代表已受理，实际结果由发送线程记录流水。
     */
    public boolean sendText(String chatId, String contextToken, String text) {
        if (chatId == null || chatId.isBlank() || text == null || text.isEmpty()) {
            return false;
        }
        if (stopped.get() || status.reason() == WeChatBotStatus.Reason.LOGIN_EXPIRED) {
            log.debug("微信连接不可用，放弃发送: connectionId={}", connectionId);
            return false;
        }
        String token = contextToken == null || contextToken.isBlank() ? contextTokens.get(chatId) : contextToken;
        return outboundQueue.offer(new OutboundMessage(chatId, token, text, null, null, null));
    }

    public boolean sendMedia(String chatId, String contextToken, String fileName, String mimeType,
                             long fileSize, MediaSource source) {
        if (chatId == null || chatId.isBlank() || source == null || fileSize < 0) {
            return false;
        }
        if (stopped.get() || status.reason() == WeChatBotStatus.Reason.LOGIN_EXPIRED) {
            return false;
        }
        boolean image = mimeType != null && mimeType.toLowerCase(Locale.ROOT).startsWith("image/");
        long limit = image ? properties.getMaxImageBytes() : properties.getMaxFileBytes();
        if (fileSize > limit) {
            return false;
        }
        String token = contextToken == null || contextToken.isBlank() ? contextTokens.get(chatId) : contextToken;
        String name = fileName == null || fileName.isBlank() ? (image ? "image" : "file") : fileName;
        return outboundQueue.offer(new OutboundMessage(chatId, token, null, name, mimeType, source));
    }

    private String loadCursor() {
        try {
            String stored = connectionStateService.loadCursor(connectionId);
            return stored == null ? "" : stored;
        } catch (RuntimeException e) {
            log.warn("微信游标读取失败，从头拉取: connectionId={}, error={}", connectionId, e.getMessage());
            return "";
        }
    }

    private void startPoller() {
        poller = new Thread(this::pollLoop, "wechat-poll-" + connectionId);
        poller.setDaemon(true);
        poller.start();
    }

    private void startSender() {
        sender = new Thread(this::sendLoop, "wechat-send-" + connectionId);
        sender.setDaemon(true);
        sender.start();
    }

    private void pollLoop() {
        int consecutiveFailures = 0;
        while (!stopped.get()) {
            try {
                WeChatILinkApi.Updates updates = iLinkApi.getUpdates(baseUrl, credential.getBotToken(),
                        cursor, pollTimeoutMs);
                if (stopped.get()) {
                    break;
                }
                if (updates.timedOut()) {
                    consecutiveFailures = 0;
                    markOnline();
                    continue;
                }
                if (updates.apiError()) {
                    if (updates.staleToken()) {
                        status = WeChatBotStatus.loginExpired("登录态已失效，请重新扫码");
                        log.error("微信登录态失效(-14)，暂停 {} 分钟后继续: connectionId={}",
                                properties.getStaleTokenPauseMinutes(), connectionId);
                        sleep(Math.max(1, properties.getStaleTokenPauseMinutes()) * 60_000L);
                        continue;
                    }
                    consecutiveFailures++;
                    String detail = "ret=" + updates.ret() + " errcode=" + updates.errcode();
                    log.warn("微信长轮询失败({}/{}): connectionId={}, {}",
                            consecutiveFailures, MAX_CONSECUTIVE_FAILURES, connectionId, detail);
                    status = WeChatBotStatus.reconnecting(detail, (int) (delayFor(consecutiveFailures) / 1000));
                    sleep(delayFor(consecutiveFailures));
                    continue;
                }

                consecutiveFailures = 0;
                markOnline();
                if (updates.longPollTimeoutMs() != null && updates.longPollTimeoutMs() > 0) {
                    pollTimeoutMs = clampPollTimeout(updates.longPollTimeoutMs());
                }
                process(updates.messages());
                if (updates.cursor() != null && !updates.cursor().isBlank()
                        && !updates.cursor().equals(cursor)) {
                    cursor = updates.cursor();
                    connectionStateService.saveCursorQuietly(connectionId, cursor);
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                break;
            } catch (WeChatApiException e) {
                if (e.staleToken()) {
                    status = WeChatBotStatus.loginExpired("登录态已失效，请重新扫码");
                    log.error("微信长轮询登录态失效(-14)，暂停 {} 分钟后继续: connectionId={}",
                            properties.getStaleTokenPauseMinutes(), connectionId);
                    if (!sleep(Math.max(1, properties.getStaleTokenPauseMinutes()) * 60_000L)) {
                        break;
                    }
                    continue;
                }
                consecutiveFailures++;
                log.warn("微信长轮询异常({}/{}): connectionId={}, error={}",
                        consecutiveFailures, MAX_CONSECUTIVE_FAILURES, connectionId, e.getMessage());
                status = WeChatBotStatus.reconnecting(e.getMessage(), (int) (delayFor(consecutiveFailures) / 1000));
                if (!sleep(delayFor(consecutiveFailures))) {
                    break;
                }
            } catch (IOException e) {
                consecutiveFailures++;
                log.warn("微信长轮询网络异常({}/{}): connectionId={}, error={}",
                        consecutiveFailures, MAX_CONSECUTIVE_FAILURES, connectionId, e.getMessage());
                status = WeChatBotStatus.reconnecting(e.getMessage(), (int) (delayFor(consecutiveFailures) / 1000));
                if (!sleep(delayFor(consecutiveFailures))) {
                    break;
                }
            } catch (RuntimeException e) {
                consecutiveFailures++;
                log.error("微信长轮询未知异常({}/{}): connectionId={}, exceptionType={}",
                        consecutiveFailures, MAX_CONSECUTIVE_FAILURES, connectionId, e.getClass().getSimpleName());
                status = WeChatBotStatus.reconnecting("微信长轮询处理异常", (int) (delayFor(consecutiveFailures) / 1000));
                if (!sleep(delayFor(consecutiveFailures))) {
                    break;
                }
            }
        }
        log.info("微信长轮询线程结束: connectionId={}", connectionId);
    }

    private void process(List<Map<String, Object>> messages) {
        for (Map<String, Object> message : messages) {
            if (stopped.get()) {
                return;
            }
            try {
                handleMessage(message);
            } catch (Exception e) {
                log.error("微信消息处理失败: connectionId={}, error={}", connectionId, e.getMessage(), e);
            }
        }
    }

    private void handleMessage(Map<String, Object> message) {
        InboundMessage inbound = WeChatImChannelAdapter.toInbound(connectionId,
                credential.getIlinkUserId(), message, properties.getCdnBaseUrl());
        if (inbound == null) {
            return;
        }
        String contextToken = inbound.reply() == null ? null : inbound.reply().reqId();
        if (contextToken != null && !contextToken.isBlank()) {
            contextTokens.put(inbound.conversation().durableAddress(), contextToken);
        }
        if ((inbound.text() == null || inbound.text().isBlank()) && !inbound.hasMedia()) {
            if (!messageLogService.recordInbound(inbound, null)) {
                return;
            }
            sendText(inbound.conversation().durableAddress(), contextToken, promptFor(inbound.msgType()));
            return;
        }
        inboundRouter.route(inbound);
    }

    private String promptFor(String msgType) {
        if (WeChatImChannelAdapter.MSG_TYPE_VOICE.equals(msgType)) {
            return "语音未能识别，请改发文字。";
        }
        if (WeChatImChannelAdapter.MSG_TYPE_IMAGE.equals(msgType)
                || WeChatImChannelAdapter.MSG_TYPE_FILE.equals(msgType)) {
            return "附件暂时无法读取，请重新发送。";
        }
        if (WeChatImChannelAdapter.MSG_TYPE_VIDEO.equals(msgType)) {
            return "暂不支持视频消息，请发送文字、图片或文件。";
        }
        return "暂不支持该类型消息，请发送文字。";
    }

    private void sendLoop() {
        while (!stopped.get()) {
            try {
                OutboundMessage outbound = outboundQueue.take();
                boolean success = false;
                String error = null;
                try {
                    if (outbound.text() != null) {
                        iLinkApi.sendText(baseUrl, credential.getBotToken(), outbound.chatId(),
                                outbound.contextToken(), outbound.text());
                    } else {
                        WeChatILinkApi.UploadedMedia uploaded = mediaUploader.upload(baseUrl,
                                credential.getBotToken(), outbound.chatId(), outbound.mimeType(), outbound.source());
                        boolean image = outbound.mimeType() != null
                                && outbound.mimeType().toLowerCase(Locale.ROOT).startsWith("image/");
                        iLinkApi.sendMedia(baseUrl, credential.getBotToken(), outbound.chatId(),
                                outbound.contextToken(), image, outbound.fileName(), uploaded);
                    }
                    success = true;
                } catch (InterruptedException e) {
                    error = "发送已中断";
                    Thread.currentThread().interrupt();
                    return;
                } catch (WeChatApiException e) {
                    error = e.getMessage();
                    if (e.staleToken()) {
                        status = WeChatBotStatus.loginExpired("登录态已失效，请重新扫码");
                    }
                    log.warn("微信消息发送失败: connectionId={}, media={}, error={}",
                            connectionId, outbound.text() == null, e.getMessage());
                } catch (IOException e) {
                    error = e.getMessage();
                    log.warn("微信消息发送网络异常: connectionId={}, media={}, error={}",
                            connectionId, outbound.text() == null, e.getMessage());
                } catch (RuntimeException e) {
                    error = e.getMessage();
                    log.warn("微信消息发送处理异常: connectionId={}, media={}, error={}",
                            connectionId, outbound.text() == null, e.getMessage());
                } finally {
                    recordOutbound(outbound, success, error);
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            }
        }
    }

    private void recordOutbound(OutboundMessage outbound, boolean success, String error) {
        try {
            String conversationKey = new ConversationKey(TriggerMode.WECHAT.name(),
                    ConversationKey.CHAT_TYPE_DM, outbound.chatId()).key();
            String content = outbound.text();
            if (content == null) {
                boolean image = outbound.mimeType() != null
                        && outbound.mimeType().toLowerCase(Locale.ROOT).startsWith("image/");
                content = (image ? "[图片] " : "[文件] ") + outbound.fileName();
            }
            messageLogService.recordOutbound(connectionId, TriggerMode.WECHAT.name(), conversationKey,
                    content, success, error, null);
        } catch (RuntimeException e) {
            log.warn("微信出站流水写入失败: connectionId={}, error={}", connectionId, e.getMessage());
        }
    }

    private void markOnline() {
        if (status.reason() != WeChatBotStatus.Reason.ONLINE) {
            status = WeChatBotStatus.online();
        }
    }

    private int clampPollTimeout(int timeoutMs) {
        return Math.min(MAX_POLL_TIMEOUT_MS, Math.max(MIN_POLL_TIMEOUT_MS, timeoutMs));
    }

    private long delayFor(int failures) {
        return failures >= MAX_CONSECUTIVE_FAILURES ? BACKOFF_DELAY_MS : RETRY_DELAY_MS;
    }

    /**
     * @return false 表示线程已被中断，调用方应退出循环
     */
    private boolean sleep(long millis) {
        try {
            Thread.sleep(millis);
            return !stopped.get();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        }
    }
}