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

import cn.xjbpm.rule.channel.ConversationKey;
import cn.xjbpm.rule.channel.InboundMessage;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 钉钉回调 → 归一化消息。
 * <p>
 * 回调字段按用户真实回调日志构造，sessionWebhook 已替换为示例地址：
 * 这些用例证明适配器对字段的理解与 durable/ephemeral 分治正确，不代表真实网络已联调。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
class DingTalkImChannelAdapterTest {

    private static final Long CONNECTION_ID = 1L;
    private static final String WEBHOOK = "https://oapi.dingtalk.com/robot/sendBySession?session=example";

    @Test
    void dmMessageUsesSenderStaffIdAsConversationSubject() {
        InboundMessage message = DingTalkImChannelAdapter.toInbound(CONNECTION_ID, dmPayload());

        assertThat(message).isNotNull();
        assertThat(message.channelType().name()).isEqualTo("DINGTALK");
        assertThat(message.conversation().chatType()).isEqualTo(ConversationKey.CHAT_TYPE_DM);
        assertThat(message.conversation().subjectId()).isEqualTo("manager284");
        assertThat(message.conversation().key()).isEqualTo("DINGTALK:dm:manager284");
        assertThat(message.sender().channelUserId()).isEqualTo("manager284");
        assertThat(message.sender().displayName()).isEqualTo("黄川");
        assertThat(message.text()).isEqualTo("你好");
        assertThat(message.msgType()).isEqualTo("text");
        assertThat(message.messageId()).isEqualTo("msg_001");
        assertThat(message.media()).isEmpty();
        assertThat(message.payload()).contains("\"sessionWebhook\"");
    }

    @Test
    void sessionWebhookIsOneShotReplyAddressNotDurableAddress() {
        InboundMessage message = DingTalkImChannelAdapter.toInbound(CONNECTION_ID, dmPayload());

        // 一次性回复地址只随本轮内存传递；会话表能落库的是 senderStaffId
        assertThat(message.reply().canStreamReply()).isTrue();
        assertThat(message.reply().reqId()).isEqualTo(WEBHOOK);
        assertThat(message.reply().durableChatId()).isEqualTo("manager284");
        assertThat(message.conversation().durableAddress()).isEqualTo("manager284");
        assertThat(message.conversation().sessionId(CONNECTION_ID)).doesNotContain("session=");
    }

    @Test
    void groupMessageUsesConversationIdAndStripsMention() {
        Map<String, Object> payload = dmPayload();
        payload.put("conversationType", "2");
        payload.put("conversationId", "cid_group_001");
        payload.put("senderStaffId", "member_01");
        payload.put("text", Map.of("content", "@测试机器人 查一下库存"));

        InboundMessage message = DingTalkImChannelAdapter.toInbound(CONNECTION_ID, payload);

        assertThat(message).isNotNull();
        assertThat(message.conversation().chatType()).isEqualTo(ConversationKey.CHAT_TYPE_GROUP);
        assertThat(message.conversation().subjectId()).isEqualTo("cid_group_001");
        // 平台加的 @ 称呼不属于用户输入，否则会影响编号答复等解析
        assertThat(message.text()).isEqualTo("查一下库存");
        assertThat(message.reply().isGroup()).isTrue();
    }

    @Test
    void messageWithoutMsgIdIsIgnored() {
        Map<String, Object> payload = dmPayload();
        payload.remove("msgId");

        assertThat(DingTalkImChannelAdapter.toInbound(CONNECTION_ID, payload)).isNull();
    }

    @Test
    void messageWithoutSessionWebhookIsIgnored() {
        Map<String, Object> payload = dmPayload();
        payload.remove("sessionWebhook");

        // 没有回复地址的智能助手轮次只会让用户白等，不如直接跳过
        assertThat(DingTalkImChannelAdapter.toInbound(CONNECTION_ID, payload)).isNull();
    }

    @Test
    void nonTextMessageHasNoTextSoRouterCanExplainDegradation() {
        Map<String, Object> payload = dmPayload();
        payload.put("msgtype", "picture");
        payload.put("text", Map.of());

        InboundMessage message = DingTalkImChannelAdapter.toInbound(CONNECTION_ID, payload);

        assertThat(message).isNotNull();
        assertThat(message.text()).isNull();
        assertThat(message.msgType()).isEqualTo("picture");
    }

    @Test
    void receivedAtUsesCreateAtInsteadOfArrivalTime() {
        Map<String, Object> payload = dmPayload();
        payload.put("createAt", 1793850454164L);

        InboundMessage message = DingTalkImChannelAdapter.toInbound(CONNECTION_ID, payload);

        assertThat(message.receivedAt()).isNotNull();
        assertThat(message.receivedAt().getYear()).isEqualTo(2026);
    }

    @Test
    void richTextKeepsTextAndDefersPictureDownload() {
        Map<String, Object> payload = dmPayload();
        payload.put("msgtype", "richText");
        payload.put("content", Map.of("richText", List.of(
                Map.of("pictureDownloadCode", "pic_code", "downloadCode", "img_code", "type", "picture"),
                Map.of("text", "\n"),
                Map.of("text", "这是什么"))));

        InboundMessage message = DingTalkImChannelAdapter.toInbound(CONNECTION_ID, payload,
                (robotCode, downloadCode) -> "https://down.example/" + robotCode + "/" + downloadCode);

        // 图片块与文本块在同一数组里：文本照常进正文，图片成为本轮附件
        assertThat(message.text()).isEqualTo("这是什么");
        assertThat(message.media()).hasSize(1);
        assertThat(message.media().get(0).isImage()).isTrue();
        assertThat(message.media().get(0).resolveUrl())
                .isEqualTo("https://down.example/ding_example/img_code");
    }

    @Test
    void plainPictureMessageBecomesAnImageWithoutText() {
        Map<String, Object> payload = dmPayload();
        payload.put("msgtype", "picture");
        payload.put("content", Map.of("downloadCode", "img_code"));

        InboundMessage message = DingTalkImChannelAdapter.toInbound(CONNECTION_ID, payload,
                (robotCode, downloadCode) -> "https://down.example/" + downloadCode);

        assertThat(message.text()).isNull();
        assertThat(message.media()).hasSize(1);
        assertThat(message.media().get(0).isImage()).isTrue();
        assertThat(message.media().get(0).resolveUrl()).isEqualTo("https://down.example/img_code");
    }

    @Test
    void fileMessageKeepsTheOriginalFileName() {
        Map<String, Object> payload = dmPayload();
        payload.put("msgtype", "file");
        payload.put("content", Map.of("downloadCode", "file_code", "fileName", "钉钉让进步发生.pdf"));

        InboundMessage message = DingTalkImChannelAdapter.toInbound(CONNECTION_ID, payload,
                (robotCode, downloadCode) -> "https://down.example/" + downloadCode);

        assertThat(message.text()).isNull();
        assertThat(message.media()).hasSize(1);
        assertThat(message.media().get(0).isFile()).isTrue();
        // 钉钉下载链接本身没有扩展名，原始文件名必须一路带到附件登记
        assertThat(message.media().get(0).fileName()).isEqualTo("钉钉让进步发生.pdf");
    }

    @Test
    void audioMessageUsesThePlatformRecognitionText() {
        Map<String, Object> payload = dmPayload();
        payload.put("msgtype", "audio");
        payload.put("content", Map.of("downloadCode", "audio_code", "duration", 4000,
                "recognition", "钉钉，让进步发生"));

        InboundMessage message = DingTalkImChannelAdapter.toInbound(CONNECTION_ID, payload);

        assertThat(message.text()).isEqualTo("钉钉，让进步发生");
        assertThat(message.media()).isEmpty();
    }

    @Test
    void groupRichTextAlsoStripsThePlatformMention() {
        Map<String, Object> payload = dmPayload();
        payload.put("conversationType", "2");
        payload.put("conversationId", "cid_group_001");
        payload.put("msgtype", "richText");
        payload.put("content", Map.of("richText", List.of(
                Map.of("text", "@测试机器人 你好"),
                Map.of("downloadCode", "img_code", "type", "picture"))));

        InboundMessage message = DingTalkImChannelAdapter.toInbound(CONNECTION_ID, payload,
                (robotCode, downloadCode) -> "https://down.example/" + downloadCode);

        assertThat(message.text()).isEqualTo("你好");
        assertThat(message.media()).hasSize(1);
    }

    private static Map<String, Object> dmPayload() {
        Map<String, Object> payload = new HashMap<>();
        payload.put("senderPlatform", "Android");
        payload.put("conversationId", "cid_dm_001");
        payload.put("openThreadId", "cid_dm_001");
        payload.put("msgId", "msg_001");
        payload.put("senderNick", "黄川");
        payload.put("senderStaffId", "manager284");
        payload.put("conversationType", "1");
        payload.put("senderId", "$:LWCP_v1:$exampleSender");
        payload.put("sessionWebhook", WEBHOOK);
        payload.put("text", Map.of("content", "你好"));
        payload.put("robotCode", "ding_example");
        payload.put("msgtype", "text");
        return payload;
    }
}
