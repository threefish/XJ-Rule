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
import cn.xjbpm.rule.channel.ChannelMessageLogService;
import cn.xjbpm.rule.channel.ChannelReplyPort;
import cn.xjbpm.rule.channel.ChannelTextSplitter;
import cn.xjbpm.rule.channel.ConversationKey;
import cn.xjbpm.rule.channel.ReplyHandle;
import cn.xjbpm.rule.constant.FileTypes;
import cn.xjbpm.rule.manager.SharedConnectionManager;
import cn.xjbpm.rule.node.enums.TriggerMode;
import cn.xjbpm.rule.properties.WeComAiBotProperties;
import cn.xjbpm.rule.utils.FileMimeTypes;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 企微智能机器人回复出口。
 * <p>
 * 两条出口各自解决不同的问题：{@code aibot_respond_msg} 只在本轮还握着回调帧的 req_id 时可用，
 * 能把回复贴回用户消息所在的那条会话线；{@code aibot_send_msg} 不依赖回调，
 * 用于定时任务、审批通知这类没有入站消息可回的场合。句柄里没有 req_id 时自动走后者。
 * <p>
 * 出站帧一律交给 {@link WeComAiBotClient} 的串行队列，不在这里同步等网络：
 * 协议要求同一 req_id 的回复按序发出，队列已经保证了这一点，调用方再各写一套等待只会打乱顺序。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
@Component
@RequiredArgsConstructor
@Slf4j
public class WeComAiBotReplyPort implements ChannelReplyPort {

    /**
     * 一条气泡的收尾标记；正文超过它会被拆成多条消息，用户会看到「（续）」
     */
    private static final String MORE_SUFFIX = "\n\n（内容较长，余下部分另起一条）";

    /**
     * 分片后补在第二条起的标记。分片预算要提前扣掉它：标记是切完之后才加的，
     * 不预留就会让每一条「（续）」恰好超出上限几个字节，而超长消息是被通道直接拒绝的。
     */
    private static final String CONTINUATION_PREFIX = "（续）\n\n";

    /**
     * 进行中的流式气泡数量上限。正常情况下每轮收尾都会删除，
     * 走到上限说明有异常残留，宁可新开一条气泡也不能无界增长。
     */
    private static final int STREAM_TRACK_LIMIT = 4096;

    private final SharedConnectionManager sharedConnectionManager;
    private final ChannelMessageLogService messageLogService;
    private final WeComAiBotProperties properties;

    /**
     * req_id -> 本轮气泡。同一条气泡的所有帧共用一个 stream_id，内容按全量替换；
     * openedAt 用来判断流式窗口是否已经过期。
     */
    private final Map<String, Bubble> bubbles = new ConcurrentHashMap<>();

    private record Bubble(String streamId, long openedAt) {
    }

    @Override
    public TriggerMode channelType() {
        return TriggerMode.WECOM_AIBOT;
    }

    @Override
    public int maxContentBytes() {
        return properties.getMaxMarkdownBytes();
    }

    @Override
    public boolean replyStream(ReplyHandle handle, String text, boolean finish) {
        if (handle == null || !handle.canStreamReply()) {
            log.warn("流式回复缺少回调句柄，改用主动推送: connectionId={}",
                    handle == null ? null : handle.connectionId());
            return push(handle, null, text);
        }
        if (isWindowExpired(handle.reqId())) {
            // 气泡已经过期，继续往里写用户看不到；换一条路把内容送到，比守着一条发不出去的气泡好
            log.info("流式气泡超出可用窗口，改用主动推送收尾: connectionId={}, reqId={}",
                    handle.connectionId(), handle.reqId());
            bubbles.remove(handle.reqId());
            return push(handle, null, text);
        }
        WeComAiBotClient client = liveClient(handle.connectionId());
        if (client == null) {
            log.warn("企微机器人连接不可用，流式回复放弃: connectionId={}", handle.connectionId());
            recordOutbound(handle, text, false, "连接不可用");
            return false;
        }
        String content = withinBudget(text);
        Map<String, Object> body = WeComAiBotFrames.streamBody(bubble(handle.reqId(), finish).streamId(),
                content, finish);
        boolean queued = client.send(WeComAiBotFrames.CMD_RESPOND_MSG, handle.reqId(), body);
        recordOutbound(handle, content, queued, queued ? null : "出站队列已满");
        return queued;
    }

    @Override
    public boolean push(ReplyHandle handle, String title, String text) {
        if (handle == null || !handle.hasDurableAddress()) {
            log.warn("缺少会话寻址标识，无法主动推送: connectionId={}", handle == null ? null : handle.connectionId());
            return false;
        }
        WeComAiBotClient client = liveClient(handle.connectionId());
        if (client == null) {
            log.warn("企微机器人连接不可用，主动推送放弃: connectionId={}, chatId={}",
                    handle.connectionId(), handle.durableChatId());
            recordOutbound(handle, text, false, "连接不可用");
            return false;
        }
        List<String> chunks = ChannelTextSplitter.splitBytes(withTitle(title, text), chunkBudget());
        if (chunks.isEmpty()) {
            return false;
        }
        boolean anyQueued = false;
        for (int i = 0; i < chunks.size(); i++) {
            String chunk = i == 0 ? chunks.get(i) : CONTINUATION_PREFIX + chunks.get(i);
            Map<String, Object> body = WeComAiBotFrames.sendMarkdownBody(
                    handle.durableChatId(), handle.isGroup(), chunk);
            boolean queued = client.send(WeComAiBotFrames.CMD_SEND_MSG, null, body);
            recordOutbound(handle, chunk, queued, queued ? null : "出站队列已满");
            anyQueued = anyQueued || queued;
        }
        return anyQueued;
    }

    @Override
    public boolean pushMedia(ReplyHandle handle, String fileName, String mimeType, long fileSize,
                             MediaSource source) {
        if (handle == null || !handle.hasDurableAddress()) {
            log.warn("缺少会话寻址标识，无法推送媒体: connectionId={}", handle == null ? null : handle.connectionId());
            return false;
        }
        String mediaType = mediaTypeOf(mimeType);
        String label = (WeComAiBotFrames.MEDIA_TYPE_IMAGE.equals(mediaType) ? "[图片] " : "[文件] ")
                + (fileName == null ? "" : fileName);
        if (!WeComAiBotMediaUploader.withinLimit(mediaType, fileSize)) {
            // 超限不是故障而是一条送不出去的事实，回一句说明比静默丢弃有用
            log.warn("产出媒体超出企微素材上限，改为文字说明: connectionId={}, name={}, size={}",
                    handle.connectionId(), fileName, fileSize);
            recordOutbound(handle, label, false, "超出通道素材上限");
            push(handle, null, "「" + (fileName == null ? "产出文件" : fileName) + "」超过企微素材上限"
                    + "（图片 10MB、文件 20MB），无法在微信里直接发送；它已保存在会话附件中，可在 Web 端下载。");
            return false;
        }
        WeComAiBotClient client = liveClient(handle.connectionId());
        if (client == null) {
            log.warn("企微机器人连接不可用，媒体推送放弃: connectionId={}, chatId={}",
                    handle.connectionId(), handle.durableChatId());
            recordOutbound(handle, label, false, "连接不可用");
            return false;
        }
        try {
            // 上传是三步请求/回执，必须等 media_id；这是唯一需要阻塞等待的出口
            String mediaId = new WeComAiBotMediaUploader(client::request).upload(mediaType, fileName, source.read());
            boolean queued = client.send(WeComAiBotFrames.CMD_SEND_MSG, null,
                    WeComAiBotFrames.sendMediaBody(handle.durableChatId(), handle.isGroup(), mediaType, mediaId));
            recordOutbound(handle, label, queued, queued ? null : "出站队列已满");
            return queued;
        } catch (Exception e) {
            log.warn("产出媒体推送失败: connectionId={}, name={}, error={}",
                    handle.connectionId(), fileName, e.getMessage());
            recordOutbound(handle, label, false, e.getMessage());
            return false;
        }
    }

    /**
     * 只有 png / jpeg / gif 能作为企微图片消息；其余图片类型按文件发送，
     * 否则平台会整条拒绝，用户连文件都收不到。
     */
    private static String mediaTypeOf(String mimeType) {
        String mime = mimeType == null ? "" : mimeType.toLowerCase();
        boolean image = FileMimeTypes.IMAGE_PNG.equals(mime) || FileMimeTypes.IMAGE_JPEG.equals(mime) || FileMimeTypes.IMAGE_GIF.equals(mime);
        return image ? WeComAiBotFrames.MEDIA_TYPE_IMAGE : WeComAiBotFrames.MEDIA_TYPE_FILE;
    }

    /**
     * 从既有运行时注册表取活着的客户端。
     * <p>
     * 不另建一套连接表：连接的生命周期已经由 SharedConnectionManager 管，
     * 这里再造一份就会出现「两份状态不一致时以谁为准」的问题。
     * 被顶号或已停用的条目仍留在表里，所以必须判 isStopped，否则回复会静默消失。
     */
    private WeComAiBotClient liveClient(Long connectionId) {
        if (connectionId == null) {
            return null;
        }
        SharedConnectionManager.SharedConnection shared = sharedConnectionManager.getSharedConnection(connectionId);
        WeComAiBotClient client = shared == null ? null : shared.getWecomAiBotClient();
        if (client == null || client.isStopped()) {
            return null;
        }
        return client;
    }

    private Bubble bubble(String reqId, boolean finish) {
        if (finish) {
            // 收尾后这条气泡锁定、不可再编辑，登记随即作废
            Bubble removed = bubbles.remove(reqId);
            return removed != null ? removed : new Bubble("stream_" + reqId, System.currentTimeMillis());
        }
        if (!bubbles.containsKey(reqId)) {
            if (bubbles.size() > STREAM_TRACK_LIMIT) {
                log.warn("进行中的流式气泡数量达到上限，清理残留: size={}", bubbles.size());
                bubbles.clear();
            }
            return bubbles.computeIfAbsent(reqId,
                    k -> new Bubble("stream_" + IdUtil.getSnowflakeNextIdStr(), System.currentTimeMillis()));
        }
        return bubbles.get(reqId);
    }

    /**
     * 流式窗口是否已过期。没登记过的气泡视为未过期——首帧由调用方发起，时间从这里开始算。
     */
    private boolean isWindowExpired(String reqId) {
        Bubble bubble = bubbles.get(reqId);
        if (bubble == null) {
            return false;
        }
        long windowMillis = Math.max(1, properties.getStreamWindowSeconds()) * 1000L;
        return System.currentTimeMillis() - bubble.openedAt() > windowMillis;
    }

    /**
     * 分片时每帧的字节预算：先给「（续）」标记留出位置，保证每一帧都在上限内。
     */
    private int chunkBudget() {
        return Math.max(1, properties.getMaxMarkdownBytes()
                - CONTINUATION_PREFIX.getBytes(StandardCharsets.UTF_8).length);
    }

    /**
     * 超预算时截断并留下明确提示。
     * <p>
     * 正常调用方会先按预算分段，走到这里说明调用方把整段塞进了一帧；
     * 企微对超长消息是直接拒绝的，静默发出去比截断更糟——用户永远等不到回复。
     */
    private String withinBudget(String text) {
        String value = text == null ? "" : text;
        byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
        if (bytes.length <= properties.getMaxMarkdownBytes()) {
            return value;
        }
        log.warn("流式内容超出单条上限，已截断: bytes={}, limit={}", bytes.length, properties.getMaxMarkdownBytes());
        List<String> chunks = ChannelTextSplitter.splitBytes(value,
                properties.getMaxMarkdownBytes() - MORE_SUFFIX.length() * 3);
        return (chunks.isEmpty() ? value : chunks.get(0)) + MORE_SUFFIX;
    }

    private String withTitle(String title, String text) {
        if (title == null || title.isBlank()) {
            return text == null ? "" : text;
        }
        return "### " + title + "\n\n" + (text == null ? "" : text);
    }

    private void recordOutbound(ReplyHandle handle, String content, boolean success, String error) {
        String conversationKey = handle.durableChatId() == null ? null
                : new ConversationKey(handle.channelType(), handle.chatType(), handle.durableChatId()).key();
        messageLogService.recordOutbound(handle.connectionId(), handle.channelType(), conversationKey,
                content, success, error, null);
    }
}
