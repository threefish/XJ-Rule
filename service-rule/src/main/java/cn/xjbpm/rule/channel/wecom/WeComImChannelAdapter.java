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

import cn.xjbpm.rule.channel.ChannelSender;
import cn.xjbpm.rule.channel.ConversationKey;
import cn.xjbpm.rule.channel.InboundMedia;
import cn.xjbpm.rule.channel.InboundMessage;
import cn.xjbpm.rule.channel.ReplyHandle;
import cn.xjbpm.rule.common.utils.JsonUtils;
import cn.xjbpm.rule.node.enums.TriggerMode;
import lombok.extern.slf4j.Slf4j;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

/**
 * 企微智能机器人帧 → 归一化入站消息。
 * <p>
 * durable 与 ephemeral 元数据的分治只在这一处生效：会话寻址用的 chatid / chattype / from.userid / msgid
 * 允许进入会话与句柄，一次性回复凭据（req_id、stream_id、response_url）只随本轮消息在内存里传递，
 * 一旦持久化就会留下「看着还能用其实已失效」的地址。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
@Slf4j
public final class WeComImChannelAdapter {

    private static final String MSG_TYPE_TEXT = "text";

    private WeComImChannelAdapter() {
    }

    /**
     * @param frame 回调帧
     * @return 归一化消息；缺关键字段（会话标识或发送者）时返回 null
     */
    public static InboundMessage toInbound(Long connectionId, WeComAiBotFrames.Frame frame) {
        Map<String, Object> body = frame.body();
        String userId = str(path(body, WeComAiBotFrames.FIELD_FROM, WeComAiBotFrames.FIELD_USER_ID));
        String chatId = str(body.get(WeComAiBotFrames.FIELD_CHAT_ID));
        String messageId = str(body.get(WeComAiBotFrames.FIELD_MSG_ID));
        if (messageId == null || messageId.isBlank()) {
            // 没有消息ID就没法去重，重连重复投递会重复回答
            log.warn("企微消息缺少 msgid，跳过该消息（无法去重）: connectionId={}", connectionId);
            return null;
        }
        ConversationKey conversation = buildConversation(chatId, userId, body.get(WeComAiBotFrames.FIELD_CHAT_TYPE));
        if (conversation == null) {
            log.warn("企微消息缺少会话标识，无法归入会话: connectionId={}, msgid={}", connectionId, messageId);
            return null;
        }
        String msgType = str(body.get(WeComAiBotFrames.FIELD_MSG_TYPE));
        // 会话主体本身就是可长期寻址的会话地址，一次性凭据只有 req_id，它不进会话表
        ReplyHandle handle = new ReplyHandle(connectionId, TriggerMode.WECOM_AIBOT.name(),
                conversation.durableAddress(), conversation.chatType(), frame.reqId());
        ChannelSender sender = new ChannelSender(userId, displayName(body, userId));
        String content = MSG_TYPE_TEXT.equals(msgType) ? text(body, conversation.isGroup()) : null;
        return new InboundMessage(connectionId, TriggerMode.WECOM_AIBOT, conversation, sender, handle,
                content, msgType, media(body, msgType), messageId,
                JsonUtils.obj2Json(body), LocalDateTime.now());
    }

    /**
     * 图片与文件的下载地址是五分钟有效的临时地址，密钥随消息体下发。
     * 这里只提取凭据，下载与解密由平台侧在会话登记后统一做——适配器不碰网络。
     */
    private static List<InboundMedia> media(Map<String, Object> body, String msgType) {
        if (msgType == null) {
            return List.of();
        }
        String type = msgType.toLowerCase();
        if (!WeComAiBotFrames.MEDIA_TYPE_IMAGE.equals(type) && !WeComAiBotFrames.MEDIA_TYPE_FILE.equals(type)) {
            return List.of();
        }
        Object raw = body.get(type);
        if (!(raw instanceof Map)) {
            return List.of();
        }
        String url = str(path(body, type, WeComAiBotFrames.FIELD_URL));
        if (url == null || url.isBlank()) {
            log.warn("企微{}消息缺少下载地址: msgid={}", type, body.get(WeComAiBotFrames.FIELD_MSG_ID));
            return List.of();
        }
        return List.of(new InboundMedia(type, url, str(path(body, type, WeComAiBotFrames.FIELD_AES_KEY))));
    }

    /**
     * 会话主体：群聊用群标识（整群共享一条上下文线），单聊用发送者。
     * <p>
     * 官方回调里 chatid 只在群聊时给出，单聊的会话地址就是发送者 userid——
     * 主动推送接口也按这个规则填 chatid，所以两种形态都能拿到可复用的地址。
     */
    private static ConversationKey buildConversation(String chatId, String userId, Object rawChatType) {
        if (isGroup(rawChatType)) {
            return chatId == null || chatId.isBlank() ? null
                    : new ConversationKey(TriggerMode.WECOM_AIBOT.name(), ConversationKey.CHAT_TYPE_GROUP, chatId);
        }
        return userId == null || userId.isBlank() ? null
                : new ConversationKey(TriggerMode.WECOM_AIBOT.name(), ConversationKey.CHAT_TYPE_DM, userId);
    }

    /**
     * 官方取值为 single / group。大小写与空值都归到单聊，只有明确是群才按群处理，
     * 因为把单聊误判成群会让回复地址指向一个不存在的群。
     */
    private static boolean isGroup(Object rawChatType) {
        String value = rawChatType == null ? "" : String.valueOf(rawChatType).strip();
        return WeComAiBotFrames.CHAT_VALUE_GROUP.equalsIgnoreCase(value);
    }

    @SuppressWarnings("unchecked")
    private static Object path(Map<String, Object> map, String first, String second) {
        Object node = map.get(first);
        if (node instanceof Map) {
            return ((Map<String, Object>) node).get(second);
        }
        return null;
    }

    @SuppressWarnings("unchecked")
    private static String text(Map<String, Object> body, boolean group) {
        Object text = body.get(WeComAiBotFrames.FIELD_TEXT);
        String content = null;
        if (text instanceof Map) {
            content = str(((Map<String, Object>) text).get(WeComAiBotFrames.FIELD_CONTENT));
        } else if (text != null) {
            content = String.valueOf(text);
        }
        return group ? stripLeadingMention(content) : content;
    }

    /**
     * 群消息正文以「@机器人名」开头，这是平台加的称呼，不属于用户说的话。
     */
    private static String stripLeadingMention(String content) {
        if (content == null) {
            return null;
        }
        String trimmed = content.stripLeading();
        if (!trimmed.startsWith("@")) {
            return content;
        }
        int end = 1;
        while (end < trimmed.length() && !Character.isWhitespace(trimmed.charAt(end))) {
            end++;
        }
        return trimmed.substring(end).stripLeading();
    }

    private static String displayName(Map<String, Object> body, String userId) {
        Object name = path(body, WeComAiBotFrames.FIELD_FROM, "name");
        return name == null ? userId : String.valueOf(name);
    }

    private static String str(Object value) {
        return value == null ? null : String.valueOf(value);
    }
}
