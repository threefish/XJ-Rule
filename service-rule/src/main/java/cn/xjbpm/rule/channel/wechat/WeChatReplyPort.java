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

import cn.xjbpm.rule.channel.ChannelMessageLogService;
import cn.xjbpm.rule.channel.ChannelReplyPort;
import cn.xjbpm.rule.channel.ChannelReplyPort.MediaSource;
import cn.xjbpm.rule.channel.ChannelTextSplitter;
import cn.xjbpm.rule.channel.ConversationKey;
import cn.xjbpm.rule.channel.ReplyHandle;
import cn.xjbpm.rule.manager.SharedConnectionManager;
import cn.xjbpm.rule.node.enums.TriggerMode;
import cn.xjbpm.rule.properties.WeChatProperties;
import cn.xjbpm.rule.utils.FileNameUtil;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Locale;

/**
 * 个人微信回复出口。
 * <p>
 * 微信没有「编辑已发消息」的能力，所以没有流式气泡：流式帧直接丢弃，收尾时才整段发出。
 * 出站流水由 {@link WeChatILinkClient} 在真正调用接口后记录，这里只登记
 * 「连接不可用 / 队列已满」这类没送出去的事实，避免一条消息写两行流水。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
@Component
@RequiredArgsConstructor
@Slf4j
public class WeChatReplyPort implements ChannelReplyPort {

    private static final String CONTINUATION_PREFIX = "（续）\n\n";

    private final SharedConnectionManager sharedConnectionManager;
    private final ChannelMessageLogService messageLogService;
    private final WeChatProperties properties;

    @Override
    public TriggerMode channelType() {
        return TriggerMode.WECHAT;
    }

    @Override
    public int maxContentBytes() {
        return Math.max(1, properties.getMaxTextChars()) * 3;
    }

    @Override
    public boolean replyStream(ReplyHandle handle, String text, boolean finish) {
        if (!finish) {
            return true;
        }
        return deliver(handle, null, text);
    }

    @Override
    public boolean push(ReplyHandle handle, String title, String text) {
        return deliver(handle, title, text);
    }

    @Override
    public boolean pushMedia(ReplyHandle handle, String fileName, String mimeType, long fileSize,
                             MediaSource source) {
        if (handle == null || !handle.hasDurableAddress() || source == null || fileSize < 0) {
            log.warn("缺少有效的微信媒体回复参数: connectionId={}",
                    handle == null ? null : handle.connectionId());
            return false;
        }
        boolean image = mimeType != null && mimeType.toLowerCase(Locale.ROOT).startsWith("image/");
        long limit = image ? properties.getMaxImageBytes() : properties.getMaxFileBytes();
        String label = (image ? "图片" : "文件") + "：" + fallbackName(fileName, image);
        if (fileSize > limit) {
            deliver(handle, null, label + " 超过微信大小限制（" + (limit / 1024 / 1024) + "MB），未发送。");
            return false;
        }
        WeChatILinkClient client = sharedConnectionManager.getWeChatClient(handle.connectionId());
        if (client == null) {
            recordFailure(handle, label, "连接不可用");
            return false;
        }
        boolean queued = client.sendMedia(handle.durableChatId(), handle.reqId(), fallbackName(fileName, image),
                mimeType, fileSize, source);
        if (!queued) {
            recordFailure(handle, label, "出站队列已满或连接已停止");
        }
        return queued;
    }

    private String fallbackName(String fileName, boolean image) {
        String sanitized = FileNameUtil.sanitize(fileName);
        if (!sanitized.isBlank()) {
            return sanitized;
        }
        return image ? "image.jpg" : "file.bin";
    }

    private boolean deliver(ReplyHandle handle, String title, String text) {
        if (handle == null || !handle.hasDurableAddress()) {
            log.warn("缺少会话寻址标识，无法回复微信: connectionId={}",
                    handle == null ? null : handle.connectionId());
            return false;
        }
        WeChatILinkClient client = sharedConnectionManager.getWeChatClient(handle.connectionId());
        if (client == null) {
            log.warn("微信连接不可用，回复放弃: connectionId={}, chatId={}",
                    handle.connectionId(), handle.durableChatId());
            recordFailure(handle, text, "连接不可用");
            return false;
        }
        int prefixChars = CONTINUATION_PREFIX.length();
        int budget = Math.max(1, properties.getMaxTextChars() - prefixChars);
        List<String> chunks = ChannelTextSplitter.split(withTitle(title, text), budget);
        if (chunks.isEmpty()) {
            return false;
        }
        boolean anyQueued = false;
        for (int i = 0; i < chunks.size(); i++) {
            String chunk = i == 0 ? chunks.get(i) : CONTINUATION_PREFIX + chunks.get(i);
            boolean queued = client.sendText(handle.durableChatId(), handle.reqId(), chunk);
            if (!queued) {
                recordFailure(handle, chunk, "出站队列已满或连接已停止");
            }
            anyQueued = anyQueued || queued;
        }
        return anyQueued;
    }

    private String withTitle(String title, String text) {
        if (title == null || title.isBlank()) {
            return text == null ? "" : text;
        }
        return title + "\n\n" + (text == null ? "" : text);
    }

    private void recordFailure(ReplyHandle handle, String content, String error) {
        try {
            String conversationKey = new ConversationKey(handle.channelType(), handle.chatType(),
                    handle.durableChatId()).key();
            messageLogService.recordOutbound(handle.connectionId(), handle.channelType(), conversationKey,
                    content, false, error, null);
        } catch (RuntimeException e) {
            log.warn("微信出站失败流水写入异常: connectionId={}, error={}", handle.connectionId(), e.getMessage());
        }
    }
}