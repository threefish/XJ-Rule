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

package cn.xjbpm.rule.channel.dingtalk;

import cn.xjbpm.rule.channel.ChannelMessageLogService;
import cn.xjbpm.rule.channel.ChannelReplyPort;
import cn.xjbpm.rule.channel.ChannelTextSplitter;
import cn.xjbpm.rule.channel.ConversationKey;
import cn.xjbpm.rule.channel.ReplyHandle;
import cn.xjbpm.rule.node.enums.TriggerMode;
import cn.xjbpm.rule.utils.FileMimeTypes;
import com.dingtalk.api.DefaultDingTalkClient;
import com.dingtalk.api.DingTalkClient;
import com.dingtalk.api.request.OapiRobotSendRequest;
import com.dingtalk.api.response.OapiRobotSendResponse;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.util.List;

/**
 * 钉钉回复出口：本轮有 sessionWebhook 就当场回复，没有则按落库的会话地址走 OpenAPI。
 * <p>
 * 钉钉机器人没有「编辑已发消息」的协议，所以流式与主动推送在这里是同一件事——
 * 每调用一次就发一条独立消息。一次性地址只在 {@link ReplyHandle#reqId()} 里，
 * 出本轮即作废；挂起恢复、重启后的推送拿不到它，改用 durable 地址：
 * 群聊按 openConversationId、单聊按 staffId，由 {@link DingTalkOutboundMediaSender} 发送。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
@Slf4j
@Component
public class DingTalkReplyPort implements ChannelReplyPort {

    /**
     * 单条消息上限。钉钉机器人硬限比这更宽，取更小的值只为让聊天窗口里的消息可读。
     */
    private static final int MAX_CONTENT_BYTES = 4000;

    private static final String CONTINUATION_PREFIX = "（续）\n\n";
    private static final String DEFAULT_TITLE = "智能助手";

    private final ChannelMessageLogService messageLogService;
    private final WebhookSender sender;
    private final DingTalkOutboundMediaSender mediaSender;

    @Autowired
    public DingTalkReplyPort(ChannelMessageLogService messageLogService,
                             DingTalkOutboundMediaSender mediaSender) {
        this(messageLogService, DingTalkReplyPort::sendMarkdown, mediaSender);
    }

    DingTalkReplyPort(ChannelMessageLogService messageLogService, WebhookSender sender) {
        this(messageLogService, sender, null);
    }

    DingTalkReplyPort(ChannelMessageLogService messageLogService, WebhookSender sender,
                      DingTalkOutboundMediaSender mediaSender) {
        this.messageLogService = messageLogService;
        this.sender = sender;
        this.mediaSender = mediaSender;
    }

    @Override
    public TriggerMode channelType() {
        return TriggerMode.DINGTALK;
    }

    @Override
    public int maxContentBytes() {
        return MAX_CONTENT_BYTES;
    }

    @Override
    public boolean replyStream(ReplyHandle handle, String text, boolean finish) {
        return push(handle, null, text);
    }

    @Override
    public boolean push(ReplyHandle handle, String title, String text) {
        if (handle != null && handle.canStreamReply()) {
            return pushByWebhook(handle, title, text);
        }
        if (handle != null && handle.hasDurableAddress() && mediaSender != null) {
            return pushByOpenApi(handle, title, text);
        }
        log.warn("钉钉会话缺少可用的发送地址: connectionId={}, chatId={}",
                handle == null ? null : handle.connectionId(),
                handle == null ? null : handle.durableChatId());
        return false;
    }

    private boolean pushByWebhook(ReplyHandle handle, String title, String text) {
        String webhook = handle.reqId();
        List<String> chunks = ChannelTextSplitter.splitBytes(text, chunkBudget());
        if (chunks.isEmpty()) {
            return false;
        }
        boolean anySent = false;
        for (int i = 0; i < chunks.size(); i++) {
            String chunk = i == 0 ? chunks.get(i) : CONTINUATION_PREFIX + chunks.get(i);
            Result result = sender.send(webhook, title, chunk);
            recordOutbound(handle, chunk, result.success(), result.error());
            anySent = anySent || result.success();
        }
        return anySent;
    }

    /**
     * 长期句柄没有 reqId，只能按 durable 地址走 OpenAPI；
     * 与 webhook 路径同样分段，避免一条长回答被通道整条拒绝。
     */
    private boolean pushByOpenApi(ReplyHandle handle, String title, String text) {
        List<String> chunks = ChannelTextSplitter.splitBytes(text, chunkBudget());
        if (chunks.isEmpty()) {
            return false;
        }
        boolean anySent = false;
        for (int i = 0; i < chunks.size(); i++) {
            String chunk = i == 0 ? chunks.get(i) : CONTINUATION_PREFIX + chunks.get(i);
            DingTalkOutboundMediaSender.Result result;
            try {
                result = mediaSender.sendText(handle, i == 0 ? title : null, chunk);
            } catch (Exception e) {
                result = new DingTalkOutboundMediaSender.Result(false, e.getMessage());
            }
            recordOutbound(handle, chunk, result.success(), result.error());
            anySent = anySent || result.success();
        }
        return anySent;
    }

    private int chunkBudget() {
        return Math.max(1, MAX_CONTENT_BYTES - CONTINUATION_PREFIX.getBytes(StandardCharsets.UTF_8).length);
    }

    /**
     * 产物优先走原生媒体消息：字节上传成 mediaId 后由钉钉托管，
     * 不需要钉钉客户端能访问本服务的地址，内网部署也能显示图片、下载文件。
     * <p>
     * 上传或发送失败时退回 markdown 访问码链接：链接在公网可达的部署里仍然可用，
     * 也让一次接口抖动不至于把产物整个丢掉。
     */
    @Override
    public boolean pushMedia(ReplyHandle handle, String fileName, String mimeType, long fileSize,
                             MediaSource source) {
        String name = fileName == null || fileName.isBlank() ? "产出文件" : fileName;
        if (mediaSender != null && handle != null && handle.hasDurableAddress()) {
            try {
                DingTalkOutboundMediaSender.Result nativeResult =
                        mediaSender.send(handle, name, mimeType, source.read());
                if (nativeResult.success()) {
                    recordOutbound(handle, "[媒体] " + name, true, null);
                    return true;
                }
                log.warn("钉钉原生媒体发送失败，回退为访问链接: name={}, error={}", name, nativeResult.error());
            } catch (Exception e) {
                log.warn("钉钉原生媒体发送异常，回退为访问链接: name={}, error={}", name, e.getMessage());
            }
        }
        String webhook = handle == null ? null : handle.reqId();
        if (webhook == null || webhook.isBlank()) {
            log.warn("钉钉会话缺少一次性回复地址，无法推送产物: connectionId={}, chatId={}",
                    handle == null ? null : handle.connectionId(),
                    handle == null ? null : handle.durableChatId());
            return false;
        }
        String url;
        try {
            url = source.accessUrl();
        } catch (Exception e) {
            log.warn("钉钉产物访问地址生成失败: name={}, error={}", fileName, e.getMessage());
            return false;
        }
        if (url == null || url.isBlank()) {
            log.warn("钉钉产物缺少可访问的外链地址: name={}", fileName);
            return false;
        }
        boolean image = mimeType != null && mimeType.toLowerCase().startsWith(FileMimeTypes.IMAGE_PREFIX);
        // 图片附一条原图链接：客户端不渲染内嵌图时仍可点开，不至于只剩一个破图
        String text = image
                ? "![" + escapeMarkdown(name) + "](" + url + ")\n\n[下载原图](" + url + ")"
                : "[" + escapeMarkdown(name) + "](" + url + ")";
        Result result = sender.send(webhook, name, text);
        recordOutbound(handle, text, result.success(), result.error());
        return result.success();
    }

    private static String escapeMarkdown(String text) {
        return text.replace("\\", "\\\\").replace("[", "\\[").replace("]", "\\]");
    }

    private void recordOutbound(ReplyHandle handle, String content, boolean success, String error) {
        String conversationKey = handle.durableChatId() == null ? null
                : new ConversationKey(handle.channelType(), handle.chatType(), handle.durableChatId()).key();
        messageLogService.recordOutbound(handle.connectionId(), handle.channelType(), conversationKey,
                content, success, error, null);
    }

    /**
     * 生产实现：调用钉钉会话 Webhook。
     */
    private static Result sendMarkdown(String webhook, String title, String text) {
        try {
            DingTalkClient client = new DefaultDingTalkClient(webhook);
            OapiRobotSendRequest request = new OapiRobotSendRequest();
            request.setMsgtype("markdown");
            OapiRobotSendRequest.Markdown markdown = new OapiRobotSendRequest.Markdown();
            markdown.setTitle(title == null || title.isBlank() ? DEFAULT_TITLE : title);
            markdown.setText(text);
            request.setMarkdown(markdown);
            OapiRobotSendResponse response = client.execute(request);
            if (response == null) {
                return new Result(false, "钉钉返回空响应");
            }
            if (response.isSuccess()) {
                return new Result(true, null);
            }
            return new Result(false, "errcode=" + response.getErrcode() + ", " + response.getErrmsg());
        } catch (Exception e) {
            return new Result(false, e.getMessage());
        }
    }

    /**
     * 发送缝隙只为让分段与失败路径可测，不改变生产路径。
     */
    @FunctionalInterface
    interface WebhookSender {
        Result send(String webhook, String title, String text);
    }

    record Result(boolean success, String error) {
    }
}
