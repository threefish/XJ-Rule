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

import cn.xjbpm.rule.channel.ChannelSender;
import cn.xjbpm.rule.channel.ConversationKey;
import cn.xjbpm.rule.channel.InboundMedia;
import cn.xjbpm.rule.channel.InboundMessage;
import cn.xjbpm.rule.channel.ReplyHandle;
import cn.xjbpm.rule.common.utils.JsonUtils;
import cn.xjbpm.rule.node.enums.TriggerMode;
import lombok.extern.slf4j.Slf4j;

import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * 钉钉机器人回调 → 归一化入站消息。
 * <p>
 * 与企微的关键差异：钉钉没有长连接出站通道，回复地址就是本条回调下发的 sessionWebhook。
 * 它是按会话、带时效的一次性凭据，只能放进 {@link ReplyHandle#reqId()}；
 * 可落库的长期地址是单聊的 senderStaffId 或群聊的 conversationId。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
@Slf4j
public final class DingTalkImChannelAdapter {

    private static final String FIELD_MSG_ID = "msgId";
    private static final String FIELD_MSG_TYPE = "msgtype";
    private static final String FIELD_TEXT = "text";
    private static final String FIELD_CONTENT = "content";
    private static final String FIELD_RICH_TEXT = "richText";
    private static final String FIELD_TYPE = "type";
    private static final String FIELD_DOWNLOAD_CODE = "downloadCode";
    private static final String FIELD_PICTURE_DOWNLOAD_CODE = "pictureDownloadCode";
    private static final String FIELD_FILE_NAME = "fileName";
    private static final String FIELD_RECOGNITION = "recognition";
    private static final String FIELD_ROBOT_CODE = "robotCode";
    private static final String FIELD_CONVERSATION_ID = "conversationId";
    private static final String FIELD_CONVERSATION_TYPE = "conversationType";
    private static final String FIELD_SESSION_WEBHOOK = "sessionWebhook";
    private static final String FIELD_SENDER_STAFF_ID = "senderStaffId";
    private static final String FIELD_SENDER_ID = "senderId";
    private static final String FIELD_SENDER_NICK = "senderNick";
    private static final String FIELD_CREATE_AT = "createAt";

    private static final String MSG_TYPE_TEXT = "text";
    private static final String MSG_TYPE_RICH_TEXT = "richtext";
    private static final String MSG_TYPE_PICTURE = "picture";
    private static final String MSG_TYPE_FILE = "file";
    private static final String MSG_TYPE_AUDIO = "audio";

    private static final String MEDIA_TYPE_IMAGE = "image";
    private static final String MEDIA_TYPE_FILE = "file";
    private static final String ITEM_TYPE_PICTURE = "picture";

    private static final String CONVERSATION_TYPE_GROUP = "2";

    private DingTalkImChannelAdapter() {
    }

    public static InboundMessage toInbound(Long connectionId, Map<String, Object> payload) {
        return toInbound(connectionId, payload, null);
    }

    /**
     * @param payload  钉钉回调原始业务体
     * @param resolver downloadCode 换下载链接；为 null 时媒体被忽略（测试与非媒体场景）
     * @return 归一化消息；缺去重ID、会话标识或回复地址时返回 null
     */
    public static InboundMessage toInbound(Long connectionId, Map<String, Object> payload,
                                           MediaUrlResolver resolver) {
        if (payload == null) {
            return null;
        }
        String messageId = str(payload.get(FIELD_MSG_ID));
        if (messageId == null || messageId.isBlank()) {
            log.warn("钉钉消息缺少 msgId，跳过该消息（无法去重）: connectionId={}", connectionId);
            return null;
        }
        String sessionWebhook = str(payload.get(FIELD_SESSION_WEBHOOK));
        if (sessionWebhook == null || sessionWebhook.isBlank()) {
            log.warn("钉钉消息缺少 sessionWebhook，无法回复: connectionId={}, msgId={}", connectionId, messageId);
            return null;
        }
        boolean group = CONVERSATION_TYPE_GROUP.equals(str(payload.get(FIELD_CONVERSATION_TYPE)));
        ConversationKey conversation = buildConversation(payload, group);
        if (conversation == null) {
            log.warn("钉钉消息缺少会话标识，无法归入会话: connectionId={}, msgId={}", connectionId, messageId);
            return null;
        }
        String msgType = str(payload.get(FIELD_MSG_TYPE));
        Parsed parsed = parse(payload, msgType, group);
        List<InboundMedia> media = toMedia(payload, parsed.media(), resolver);
        ReplyHandle handle = new ReplyHandle(connectionId, TriggerMode.DINGTALK.name(),
                conversation.durableAddress(), conversation.chatType(), sessionWebhook);
        String userId = senderUserId(payload);
        ChannelSender sender = new ChannelSender(userId, senderName(payload, userId));
        return new InboundMessage(connectionId, TriggerMode.DINGTALK, conversation, sender, handle,
                parsed.text(), msgType, media, messageId,
                JsonUtils.obj2Json(payload), receivedAt(payload.get(FIELD_CREATE_AT)));
    }

    /**
     * 群聊用群标识，整群共享一条上下文线；单聊用发送者。
     * <p>
     * senderStaffId 只在内部员工发消息时下发，外部联系人退化为加密的 senderId；
     * 两者都不能为空，否则无法绑定身份，也无法确定单聊会话主体。
     */
    private static ConversationKey buildConversation(Map<String, Object> payload, boolean group) {
        if (group) {
            String conversationId = str(payload.get(FIELD_CONVERSATION_ID));
            return conversationId == null || conversationId.isBlank() ? null
                    : new ConversationKey(TriggerMode.DINGTALK.name(),
                    ConversationKey.CHAT_TYPE_GROUP, conversationId);
        }
        String userId = senderUserId(payload);
        return userId == null || userId.isBlank() ? null
                : new ConversationKey(TriggerMode.DINGTALK.name(), ConversationKey.CHAT_TYPE_DM, userId);
    }

    private static String senderUserId(Map<String, Object> payload) {
        String staffId = str(payload.get(FIELD_SENDER_STAFF_ID));
        return staffId == null || staffId.isBlank() ? str(payload.get(FIELD_SENDER_ID)) : staffId;
    }

    private static String senderName(Map<String, Object> payload, String userId) {
        String nick = str(payload.get(FIELD_SENDER_NICK));
        return nick == null || nick.isBlank() ? userId : nick;
    }

    private static Parsed parse(Map<String, Object> payload, String msgType, boolean group) {
        if (msgType == null) {
            return Parsed.EMPTY;
        }
        // 文本消息的业务体在 text 下，其余媒体类型在 content 下，这是钉钉回调的固定分层
        Object contentRaw = msgType.equalsIgnoreCase(MSG_TYPE_TEXT)
                ? payload.get(FIELD_TEXT) : payload.get(FIELD_CONTENT);
        Map<?, ?> content = contentRaw instanceof Map<?, ?> map ? map : null;
        return switch (msgType.toLowerCase()) {
            case MSG_TYPE_TEXT -> new Parsed(textOf(content, group), List.of());
            case MSG_TYPE_RICH_TEXT -> richTextOf(content, group);
            case MSG_TYPE_PICTURE -> new Parsed(null, imageRef(content == null ? null
                    : content.get(FIELD_DOWNLOAD_CODE)));
            case MSG_TYPE_FILE -> new Parsed(null, fileRef(content));
            // 语音不下载音频：钉钉已给出识别文本，直接当用户输入用
            case MSG_TYPE_AUDIO -> new Parsed(blankToNull(str(content == null ? null
                    : content.get(FIELD_RECOGNITION))), List.of());
            default -> new Parsed(null, List.of());
        };
    }

    private static String textOf(Map<?, ?> content, boolean group) {
        String contentText = content == null ? null : str(content.get(FIELD_CONTENT));
        return group ? stripLeadingMention(contentText) : contentText;
    }

    /**
     * 富文本是「文本块 + 图片块」的有序数组，文本块要按原顺序拼回去，
     * 图片块各登记一份附件；实时帧里图片块带 type=picture。
     */
    private static Parsed richTextOf(Map<?, ?> content, boolean group) {
        Object raw = content == null ? null : content.get(FIELD_RICH_TEXT);
        if (!(raw instanceof List<?> items)) {
            return Parsed.EMPTY;
        }
        StringBuilder text = new StringBuilder();
        List<MediaRef> media = new ArrayList<>();
        for (Object item : items) {
            if (!(item instanceof Map<?, ?> block)) {
                continue;
            }
            String type = str(block.get(FIELD_TYPE));
            String downloadCode = firstNonBlank(str(block.get(FIELD_DOWNLOAD_CODE)),
                    str(block.get(FIELD_PICTURE_DOWNLOAD_CODE)));
            if (ITEM_TYPE_PICTURE.equalsIgnoreCase(type) || (type == null && !blank(downloadCode))) {
                if (!blank(downloadCode)) {
                    media.add(new MediaRef(MEDIA_TYPE_IMAGE, downloadCode, null));
                }
                continue;
            }
            String piece = str(block.get(FIELD_TEXT));
            if (piece != null) {
                text.append(piece);
            }
        }
        String joined = blankToNull(text.toString().strip());
        return new Parsed(group ? stripLeadingMention(joined) : joined, media);
    }

    private static List<MediaRef> imageRef(Object downloadCodeRaw) {
        String downloadCode = str(downloadCodeRaw);
        return blank(downloadCode) ? List.of()
                : List.of(new MediaRef(MEDIA_TYPE_IMAGE, downloadCode, null));
    }

    private static List<MediaRef> fileRef(Map<?, ?> content) {
        if (content == null) {
            return List.of();
        }
        String downloadCode = str(content.get(FIELD_DOWNLOAD_CODE));
        return blank(downloadCode) ? List.of()
                : List.of(new MediaRef(MEDIA_TYPE_FILE, downloadCode,
                blankToNull(str(content.get(FIELD_FILE_NAME)))));
    }

    private static List<InboundMedia> toMedia(Map<String, Object> payload, List<MediaRef> refs,
                                              MediaUrlResolver resolver) {
        if (refs.isEmpty()) {
            return List.of();
        }
        if (resolver == null) {
            log.warn("钉钉媒体没有下载地址解析器，本轮忽略媒体: count={}", refs.size());
            return List.of();
        }
        String robotCode = str(payload.get(FIELD_ROBOT_CODE));
        List<InboundMedia> media = new ArrayList<>(refs.size());
        for (MediaRef ref : refs) {
            media.add(new InboundMedia(ref.mediaType(), null, null, ref.fileName(),
                    () -> resolver.resolve(robotCode, ref.downloadCode())));
        }
        return media;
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

    private static LocalDateTime receivedAt(Object raw) {
        Long epochMillis = asLong(raw);
        if (epochMillis == null || epochMillis <= 0) {
            return LocalDateTime.now();
        }
        return LocalDateTime.ofInstant(Instant.ofEpochMilli(epochMillis), ZoneId.systemDefault());
    }

    private static Long asLong(Object value) {
        if (value instanceof Number number) {
            return number.longValue();
        }
        if (value == null) {
            return null;
        }
        try {
            return Long.parseLong(String.valueOf(value).trim());
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static String firstNonBlank(String first, String second) {
        return blank(first) ? second : first;
    }

    private static String blankToNull(String value) {
        return blank(value) ? null : value;
    }

    private static boolean blank(String value) {
        return value == null || value.isBlank();
    }

    private static String str(Object value) {
        return value == null ? null : String.valueOf(value);
    }

    /**
     * downloadCode 换临时下载链接。生产实现需要企业凭据，由消费者闭包注入。
     */
    @FunctionalInterface
    public interface MediaUrlResolver {
        String resolve(String robotCode, String downloadCode);
    }

    private record Parsed(String text, List<MediaRef> media) {
        private static final Parsed EMPTY = new Parsed(null, List.of());
    }

    private record MediaRef(String mediaType, String downloadCode, String fileName) {
    }
}
