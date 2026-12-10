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

import cn.xjbpm.rule.channel.ConversationKey;
import cn.xjbpm.rule.channel.InboundMedia;
import cn.xjbpm.rule.channel.InboundMessage;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * iLink 帧 → 归一化消息。
 * <p>
 * 帧按参考实现构造，尚未用真实微信账号录制：这些用例证明适配器对字段的理解自洽且可回归，
 * 不能证明与腾讯线上行为一致。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
class WeChatImChannelAdapterTest {

    private static final Long CONNECTION_ID = 9L;
    private static final String OWNER = "wx_owner_001";

    @Test
    void ownerDmIsNormalizedWithDurableConversationKey() {
        Map<String, Object> frame = textFrame("7420000000000000123", OWNER, "今天有多少单", "ctx_1");

        InboundMessage message = WeChatImChannelAdapter.toInbound(CONNECTION_ID, OWNER, frame);

        assertThat(message).isNotNull();
        assertThat(message.channelType().name()).isEqualTo("WECHAT");
        assertThat(message.conversation().chatType()).isEqualTo(ConversationKey.CHAT_TYPE_DM);
        assertThat(message.conversation().key()).isEqualTo("WECHAT:dm:" + OWNER);
        // uint64 消息ID按字符串读入，数值化会丢掉精度导致去重失效
        assertThat(message.messageId()).isEqualTo("7420000000000000123");
        assertThat(message.sender().channelUserId()).isEqualTo(OWNER);
        assertThat(message.text()).isEqualTo("今天有多少单");
        assertThat(message.msgType()).isEqualTo(WeChatImChannelAdapter.MSG_TYPE_TEXT);
        assertThat(message.payload()).contains("7420000000000000123");
    }

    @Test
    void contextTokenIsAOneShotReplyCredential() {
        InboundMessage message = WeChatImChannelAdapter.toInbound(CONNECTION_ID, OWNER,
                textFrame("m1", OWNER, "hi", "ctx_secret"));

        assertThat(message.reply().reqId()).isEqualTo("ctx_secret");
        assertThat(message.reply().durableChatId()).isEqualTo(OWNER);
        assertThat(message.reply().canStreamReply()).isTrue();
        // 一次性凭据不能混进可持久化的会话键
        assertThat(message.conversation().key()).doesNotContain("ctx_secret");
        assertThat(message.conversation().sessionId(CONNECTION_ID)).doesNotContain("ctx_secret");
    }

    @Test
    void botEchoIsIgnored() {
        Map<String, Object> frame = textFrame("m1", OWNER, "机器人自己的回显", "ctx_1");
        frame.put("message_type", 2);

        assertThat(WeChatImChannelAdapter.toInbound(CONNECTION_ID, OWNER, frame)).isNull();
    }

    @Test
    void groupMessageIsIgnoredBecauseOnlyOwnerDmIsSupported() {
        Map<String, Object> frame = textFrame("m1", OWNER, "群消息", "ctx_1");
        frame.put("group_id", "group_1");

        assertThat(WeChatImChannelAdapter.toInbound(CONNECTION_ID, OWNER, frame)).isNull();
    }

    @Test
    void aStrangerIsIgnoredEvenWhenTheFrameIsWellFormed() {
        assertThat(WeChatImChannelAdapter.toInbound(CONNECTION_ID, OWNER,
                textFrame("m1", "wx_stranger", "你好", "ctx_1"))).isNull();
    }

    @Test
    void aFrameWithoutMessageIdCannotBeDeduplicated() {
        Map<String, Object> frame = textFrame(null, OWNER, "你好", "ctx_1");

        assertThat(WeChatImChannelAdapter.toInbound(CONNECTION_ID, OWNER, frame)).isNull();
    }

    @Test
    void multipleTextSegmentsAreJoinedInOrder() {
        Map<String, Object> frame = baseFrame("m1", OWNER);
        frame.put("item_list", List.of(
                textItem("第一段"),
                textItem("第二段"),
                voiceItem("语音转写")));

        InboundMessage message = WeChatImChannelAdapter.toInbound(CONNECTION_ID, OWNER, frame);

        assertThat(message.text()).isEqualTo("第一段\n第二段\n语音转写");
        assertThat(message.msgType()).isEqualTo(WeChatImChannelAdapter.MSG_TYPE_TEXT);
    }

    @Test
    void voiceTranscriptIsTreatedAsText() {
        Map<String, Object> frame = baseFrame("m1", OWNER);
        frame.put("item_list", List.of(voiceItem("帮忙查一下库存")));

        InboundMessage message = WeChatImChannelAdapter.toInbound(CONNECTION_ID, OWNER, frame);

        assertThat(message.text()).isEqualTo("帮忙查一下库存");
        assertThat(message.msgType()).isEqualTo(WeChatImChannelAdapter.MSG_TYPE_VOICE);
    }

    @Test
    void voiceWithoutTranscriptKeepsItsTypeAndHasNoText() {
        Map<String, Object> frame = baseFrame("m1", OWNER);
        frame.put("item_list", List.of(Map.of("type", 3, "voice_item", Map.of())));

        InboundMessage message = WeChatImChannelAdapter.toInbound(CONNECTION_ID, OWNER, frame);

        assertThat(message.text()).isNull();
        assertThat(message.msgType()).isEqualTo(WeChatImChannelAdapter.MSG_TYPE_VOICE);
    }

    @Test
    void imageIsExtractedAsAnEphemeralEncryptedMediaCredential() {
        Map<String, Object> frame = baseFrame("m1", OWNER);
        frame.put("context_token", "ctx_img");
        frame.put("item_list", List.of(Map.of("type", 2, "image_item", Map.of(
                "aeskey", "0123456789abcdef0123456789abcdef",
                "media", Map.of("encrypt_query_param", "signed+param/=")))));

        InboundMessage message = WeChatImChannelAdapter.toInbound(CONNECTION_ID, OWNER, frame,
                "https://cdn.example/c2c/");

        assertThat(message.text()).isNull();
        assertThat(message.msgType()).isEqualTo(WeChatImChannelAdapter.MSG_TYPE_IMAGE);
        assertThat(message.hasMedia()).isTrue();
        assertThat(message.media()).hasSize(1);
        InboundMedia media = message.media().get(0);
        assertThat(media.isImage()).isTrue();
        assertThat(media.cryptoAlgorithm()).isEqualTo(InboundMedia.CryptoAlgorithm.WECHAT_AES_ECB);
        assertThat(media.aesKey()).isEqualTo("0123456789abcdef0123456789abcdef");
        assertThat(media.url()).isEqualTo("https://cdn.example/c2c/download?encrypted_query_param=signed%2Bparam%2F%3D");
        assertThat(message.payload()).doesNotContain("ctx_img", "signed+param", "0123456789abcdef");
    }

    @Test
    void mixedTextImageAndFileKeepTheirOrderAndFileName() {
        Map<String, Object> frame = baseFrame("m2", OWNER);
        frame.put("item_list", List.of(
                textItem("看这两份材料"),
                Map.of("type", 2, "image_item", Map.of("url", "https://cdn.example/image")),
                Map.of("type", 4, "file_item", Map.of(
                        "file_name", "报表.pdf",
                        "media", Map.of("full_url", "https://cdn.example/file", "aes_key", "file-key")))));

        InboundMessage message = WeChatImChannelAdapter.toInbound(CONNECTION_ID, OWNER, frame);

        assertThat(message.text()).isEqualTo("看这两份材料");
        assertThat(message.media()).extracting(InboundMedia::mediaType).containsExactly("image", "file");
        assertThat(message.media().get(1).fileName()).isEqualTo("报表.pdf");
        assertThat(message.media().get(1).aesKey()).isEqualTo("file-key");
        assertThat(message.payload()).contains("报表.pdf").doesNotContain("https://cdn.example/file", "file-key");
    }

    @Test
    void aFileWithoutDecryptionKeyIsNotRegisteredAsUsableMedia() {
        Map<String, Object> frame = baseFrame("m3", OWNER);
        frame.put("item_list", List.of(Map.of("type", 4, "file_item", Map.of(
                "file_name", "broken.pdf",
                "media", Map.of("full_url", "https://cdn.example/file")))));

        InboundMessage message = WeChatImChannelAdapter.toInbound(CONNECTION_ID, OWNER, frame);

        assertThat(message.hasMedia()).isFalse();
        assertThat(message.payload()).doesNotContain("https://cdn.example/file");
    }

    @Test
    void withoutAnOwnerTokenAnyDmIsAccepted() {
        InboundMessage message = WeChatImChannelAdapter.toInbound(CONNECTION_ID, null,
                textFrame("m1", "wx_any", "hi", "ctx_1"));

        assertThat(message).isNotNull();
        assertThat(message.conversation().subjectId()).isEqualTo("wx_any");
    }

    private static Map<String, Object> baseFrame(String messageId, String fromUserId) {
        Map<String, Object> frame = new LinkedHashMap<>();
        if (messageId != null) {
            frame.put("message_id", messageId);
        }
        frame.put("message_type", 1);
        frame.put("from_user_id", fromUserId);
        frame.put("context_token", "ctx_1");
        return frame;
    }

    private static Map<String, Object> textFrame(String messageId, String fromUserId, String text,
                                                 String contextToken) {
        Map<String, Object> frame = baseFrame(messageId, fromUserId);
        frame.put("context_token", contextToken);
        frame.put("item_list", List.of(textItem(text)));
        return frame;
    }

    private static Map<String, Object> textItem(String text) {
        return Map.of("type", 1, "text_item", Map.of("text", text));
    }

    private static Map<String, Object> voiceItem(String transcript) {
        return Map.of("type", 3, "voice_item", Map.of("text", transcript));
    }
}