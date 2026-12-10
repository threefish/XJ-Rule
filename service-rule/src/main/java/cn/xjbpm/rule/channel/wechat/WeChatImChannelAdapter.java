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

import cn.xjbpm.rule.channel.ChannelSender;
import cn.xjbpm.rule.channel.ConversationKey;
import cn.xjbpm.rule.channel.InboundMedia;
import cn.xjbpm.rule.channel.InboundMessage;
import cn.xjbpm.rule.channel.ReplyHandle;
import cn.xjbpm.rule.common.utils.JsonUtils;
import cn.xjbpm.rule.node.enums.TriggerMode;
import lombok.extern.slf4j.Slf4j;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * iLink 消息帧 → 归一化入站消息。
 * <p>
 * 只处理扫码者本人的单聊：机器人自己的回显、群消息、陌生人都没有会话主体，
 * 放进去只会制造无法回复的会话。图片与文件提取为本轮内存媒体凭据；原始 payload
 * 会移除下载凭据与 context_token，避免密钥和签名地址进入消息流水。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
@Slf4j
public final class WeChatImChannelAdapter {

    public static final String MSG_TYPE_TEXT = "text";
    public static final String MSG_TYPE_VOICE = "voice";
    public static final String MSG_TYPE_IMAGE = "image";
    public static final String MSG_TYPE_FILE = "file";
    public static final String MSG_TYPE_VIDEO = "video";
    public static final String MSG_TYPE_UNSUPPORTED = "unsupported";

    private static final int MESSAGE_TYPE_USER = 1;
    private static final int MESSAGE_TYPE_BOT = 2;
    private static final int ITEM_TYPE_TEXT = 1;
    private static final int ITEM_TYPE_IMAGE = 2;
    private static final int ITEM_TYPE_VOICE = 3;
    private static final int ITEM_TYPE_FILE = 4;
    private static final int ITEM_TYPE_VIDEO = 5;
    private static final String DEFAULT_CDN_BASE_URL = "https://novac2c.cdn.weixin.qq.com/c2c";
    private static final Set<String> SENSITIVE_FIELDS = Set.of(
            "context_token", "aeskey", "aes_key", "encrypt_query_param", "full_url", "url", "bot_token");

    private WeChatImChannelAdapter() {
    }

    /**
     * @param connectionId 连接ID
     * @param ownerUserId  扫码者标识；非空时只接受其本人的消息
     * @param message      getupdates 返回的单条消息
     * @return 归一化消息；文字与图片/文件可同时存在，媒体凭据只在本轮内存有效
     */
    public static InboundMessage toInbound(Long connectionId, String ownerUserId, Map<String, Object> message) {
        return toInbound(connectionId, ownerUserId, message, DEFAULT_CDN_BASE_URL);
    }

    public static InboundMessage toInbound(Long connectionId, String ownerUserId, Map<String, Object> message,
                                           String cdnBaseUrl) {
        if (message == null) {
            return null;
        }
        String messageId = str(message.get("message_id"));
        if (messageId == null || messageId.isBlank()) {
            // 没有消息ID无法去重，断线重投会重复回答
            log.warn("微信消息缺少 message_id，跳过: connectionId={}", connectionId);
            return null;
        }
        Integer messageType = intVal(message.get("message_type"));
        if (messageType != null && messageType == MESSAGE_TYPE_BOT) {
            return null;
        }
        if (messageType != null && messageType != MESSAGE_TYPE_USER) {
            log.debug("微信消息类型非用户消息，跳过: connectionId={}, messageType={}", connectionId, messageType);
            return null;
        }
        String groupId = str(message.get("group_id"));
        if (groupId != null && !groupId.isBlank()) {
            log.debug("微信暂不支持群聊，跳过: connectionId={}", connectionId);
            return null;
        }
        String fromUserId = str(message.get("from_user_id"));
        if (fromUserId == null || fromUserId.isBlank()) {
            return null;
        }
        if (ownerUserId != null && !ownerUserId.isBlank() && !ownerUserId.equals(fromUserId)) {
            log.debug("非扫码者消息，忽略: connectionId={}", connectionId);
            return null;
        }

        List<String> texts = new ArrayList<>();
        List<InboundMedia> media = new ArrayList<>();
        String msgType = MSG_TYPE_UNSUPPORTED;
        Object itemList = message.get("item_list");
        if (itemList instanceof List<?> items) {
            for (Object rawItem : items) {
                if (!(rawItem instanceof Map<?, ?> item)) {
                    continue;
                }
                Integer itemType = intVal(item.get("type"));
                if (itemType == null) {
                    continue;
                }
                if (itemType == ITEM_TYPE_TEXT) {
                    String text = nestedStr(item, "text_item", "text");
                    if (text != null && !text.isBlank()) {
                        texts.add(text);
                        msgType = MSG_TYPE_TEXT;
                    }
                } else if (itemType == ITEM_TYPE_VOICE) {
                    String transcript = nestedStr(item, "voice_item", "text");
                    if (transcript != null && !transcript.isBlank()) {
                        texts.add(transcript);
                        if (!MSG_TYPE_TEXT.equals(msgType)) {
                            msgType = MSG_TYPE_VOICE;
                        }
                    } else if (MSG_TYPE_UNSUPPORTED.equals(msgType)) {
                        msgType = MSG_TYPE_VOICE;
                    }
                } else if (itemType == ITEM_TYPE_IMAGE) {
                    InboundMedia inboundMedia = imageMedia(item.get("image_item"), cdnBaseUrl);
                    if (inboundMedia != null) {
                        media.add(inboundMedia);
                        if (MSG_TYPE_UNSUPPORTED.equals(msgType)) {
                            msgType = MSG_TYPE_IMAGE;
                        }
                    }
                } else if (itemType == ITEM_TYPE_FILE) {
                    InboundMedia inboundMedia = fileMedia(item.get("file_item"), cdnBaseUrl);
                    if (inboundMedia != null) {
                        media.add(inboundMedia);
                        if (MSG_TYPE_UNSUPPORTED.equals(msgType)) {
                            msgType = MSG_TYPE_FILE;
                        }
                    }
                } else if (MSG_TYPE_UNSUPPORTED.equals(msgType) && itemType == ITEM_TYPE_VIDEO) {
                    msgType = MSG_TYPE_VIDEO;
                }
            }
        }
        if (texts.isEmpty() && media.size() == 1) {
            msgType = media.get(0).isImage() ? MSG_TYPE_IMAGE : MSG_TYPE_FILE;
        }
        String text = texts.isEmpty() ? null : String.join("\n", texts);
        String contextToken = str(message.get("context_token"));
        ConversationKey conversation = new ConversationKey(TriggerMode.WECHAT.name(),
                ConversationKey.CHAT_TYPE_DM, fromUserId);
        ReplyHandle reply = new ReplyHandle(connectionId, TriggerMode.WECHAT.name(),
                conversation.durableAddress(), conversation.chatType(), contextToken);
        ChannelSender sender = new ChannelSender(fromUserId, fromUserId);
        return new InboundMessage(connectionId, TriggerMode.WECHAT, conversation, sender, reply,
                text, msgType, media, messageId, JsonUtils.obj2Json(stripSensitive(message)), LocalDateTime.now());
    }

    private static InboundMedia imageMedia(Object rawImage, String cdnBaseUrl) {
        if (!(rawImage instanceof Map<?, ?> image)) {
            return null;
        }
        Map<?, ?> media = asMap(image.get("media"));
        if (media == null) {
            media = Map.of();
        }
        String key = firstText(image.get("aeskey"), media.get("aes_key"));
        String url = firstText(media.get("full_url"));
        if (url.isBlank()) {
            url = downloadUrl(cdnBaseUrl, firstText(media.get("encrypt_query_param")));
        }
        if (url.isBlank()) {
            url = firstText(image.get("url"));
        }
        if (url.isBlank()) {
            return null;
        }
        return new InboundMedia(MSG_TYPE_IMAGE, url, key.isBlank() ? null : key, null, null,
                InboundMedia.CryptoAlgorithm.WECHAT_AES_ECB);
    }

    private static InboundMedia fileMedia(Object rawFile, String cdnBaseUrl) {
        if (!(rawFile instanceof Map<?, ?> file)) {
            return null;
        }
        Map<?, ?> media = asMap(file.get("media"));
        if (media == null) {
            return null;
        }
        String key = firstText(media.get("aes_key"), file.get("aeskey"));
        if (key.isBlank()) {
            return null;
        }
        String url = firstText(media.get("full_url"));
        if (url.isBlank()) {
            url = downloadUrl(cdnBaseUrl, firstText(media.get("encrypt_query_param")));
        }
        if (url.isBlank()) {
            return null;
        }
        String fileName = firstText(file.get("file_name"), file.get("filename"));
        return new InboundMedia(MSG_TYPE_FILE, url, key, fileName.isBlank() ? null : fileName, null,
                InboundMedia.CryptoAlgorithm.WECHAT_AES_ECB);
    }

    private static String downloadUrl(String cdnBaseUrl, String queryParam) {
        if (queryParam.isBlank()) {
            return "";
        }
        String base = cdnBaseUrl == null || cdnBaseUrl.isBlank() ? DEFAULT_CDN_BASE_URL : cdnBaseUrl.strip();
        return base.replaceAll("/+$", "") + "/download?encrypted_query_param="
                + URLEncoder.encode(queryParam, StandardCharsets.UTF_8);
    }

    private static Map<?, ?> asMap(Object value) {
        return value instanceof Map<?, ?> map ? map : null;
    }

    private static String firstText(Object... values) {
        for (Object value : values) {
            String text = str(value);
            if (text != null && !text.isBlank()) {
                return text;
            }
        }
        return "";
    }

    private static Object stripSensitive(Object value) {
        if (value instanceof Map<?, ?> map) {
            Map<String, Object> result = new LinkedHashMap<>();
            map.forEach((key, item) -> {
                String name = key == null ? "" : String.valueOf(key);
                if (!SENSITIVE_FIELDS.contains(name.toLowerCase(java.util.Locale.ROOT))) {
                    result.put(name, stripSensitive(item));
                }
            });
            return result;
        }
        if (value instanceof List<?> list) {
            return list.stream().map(WeChatImChannelAdapter::stripSensitive).toList();
        }
        return value;
    }

    private static String nestedStr(Map<?, ?> map, String parent, String child) {
        Object node = map.get(parent);
        if (node instanceof Map<?, ?> nested) {
            return str(nested.get(child));
        }
        return null;
    }

    private static Integer intVal(Object value) {
        if (value instanceof Number number) {
            return number.intValue();
        }
        if (value == null) {
            return null;
        }
        try {
            return Integer.parseInt(String.valueOf(value).trim());
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static String str(Object value) {
        return value == null ? null : String.valueOf(value);
    }
}