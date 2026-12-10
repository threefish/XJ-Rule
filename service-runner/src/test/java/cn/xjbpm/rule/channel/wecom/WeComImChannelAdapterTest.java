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

import cn.xjbpm.rule.channel.ConversationKey;
import cn.xjbpm.rule.channel.InboundMessage;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 企微帧编解码与 durable/ephemeral 分治。
 * <p>
 * 帧内容按官方长连接协议文档构造，尚未用真实企微账号录制（方案 Phase 0 待用户实测）：
 * 这些用例证明的是「适配器对字段的理解自洽且可回归」，不能证明与腾讯线上行为一致。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
class WeComImChannelAdapterTest {

    private static final String GROUP_FRAME = """
            {
              "cmd": "aibot_msg_callback",
              "headers": {"req_id": "req_20261104_0001"},
              "body": {
                "msgid": "msg_group_001",
                "aibotid": "bot_xj_rule",
                "chatid": "wr_chatid_group_a",
                "chattype": "group",
                "from": {"userid": "zhangsan", "name": "张三"},
                "msgtype": "text",
                "text": {"content": "帮我看下今天的订单量"}
              }
            }
            """;

    private static final String DM_FRAME = """
            {
              "cmd": "aibot_msg_callback",
              "headers": {"req_id": "req_dm_0002"},
              "body": {
                "msgid": "msg_dm_002",
                "chattype": "single",
                "from": {"userid": "lisi"},
                "msgtype": "text",
                "text": {"content": "我是谁"}
              }
            }
            """;

    @Test
    void groupMessageUsesGroupIdAsConversationSubject() {
        InboundMessage message = WeComImChannelAdapter.toInbound(9L, WeComAiBotFrames.parse(GROUP_FRAME));

        assertThat(message).isNotNull();
        assertThat(message.connectionId()).isEqualTo(9L);
        assertThat(message.channelType().name()).isEqualTo("WECOM_AIBOT");
        assertThat(message.conversation().chatType()).isEqualTo(ConversationKey.CHAT_TYPE_GROUP);
        // 整群共享一条上下文线：主体是群标识，不是第一个说话的成员
        assertThat(message.conversation().subjectId()).isEqualTo("wr_chatid_group_a");
        assertThat(message.conversation().key()).isEqualTo("WECOM_AIBOT:group:wr_chatid_group_a");
        assertThat(message.sender().channelUserId()).isEqualTo("zhangsan");
        assertThat(message.sender().displayName()).isEqualTo("张三");
        assertThat(message.text()).isEqualTo("帮我看下今天的订单量");
        assertThat(message.messageId()).isEqualTo("msg_group_001");
        assertThat(message.payload()).contains("wr_chatid_group_a");
    }

    @Test
    void groupMentionPrefixIsNotPartOfTheUserText() {
        String frame = """
                {"cmd":"aibot_msg_callback","headers":{"req_id":"req_at"},
                 "body":{"msgid":"msg_group_at","chatid":"wr_chatid_group_a","chattype":"group",
                         "from":{"userid":"zhangsan"},"msgtype":"text",
                         "text":{"content":"@测试智能机器人 1"}}}
                """;

        InboundMessage message = WeComImChannelAdapter.toInbound(9L, WeComAiBotFrames.parse(frame));

        // 平台加的 @ 称呼不进入正文，否则「1」会被当成附言导致交互答复解析失败
        assertThat(message.text()).isEqualTo("1");
    }

    @Test
    void dmMessageUsesSenderAsConversationSubject() {
        InboundMessage message = WeComImChannelAdapter.toInbound(9L, WeComAiBotFrames.parse(DM_FRAME));

        assertThat(message).isNotNull();
        assertThat(message.conversation().chatType()).isEqualTo(ConversationKey.CHAT_TYPE_DM);
        assertThat(message.conversation().subjectId()).isEqualTo("lisi");
        assertThat(message.text()).isEqualTo("我是谁");
    }

    @Test
    void oneShotReplyHandleCarriesReqIdButConversationAddressDoesNot() {
        InboundMessage message = WeComImChannelAdapter.toInbound(9L, WeComAiBotFrames.parse(GROUP_FRAME));

        // req_id 只随本轮消息在内存里传递，可复用地址只有群标识
        assertThat(message.reply().reqId()).isEqualTo("req_20261104_0001");
        assertThat(message.reply().canStreamReply()).isTrue();
        assertThat(message.reply().durableChatId()).isEqualTo("wr_chatid_group_a");
        assertThat(message.reply().isGroup()).isTrue();
        assertThat(message.conversation().durableAddress()).isEqualTo("wr_chatid_group_a");
        // 落库的会话键与派生的会话 ID 都不允许混进一次性凭据
        assertThat(message.conversation().key()).doesNotContain("req_");
        assertThat(message.conversation().sessionId(9L)).doesNotContain("req_");
    }

    @Test
    void sessionIdIsDeterministicAndFitsAgentXSessionColumn() {
        InboundMessage first = WeComImChannelAdapter.toInbound(9L, WeComAiBotFrames.parse(GROUP_FRAME));
        InboundMessage again = WeComImChannelAdapter.toInbound(9L, WeComAiBotFrames.parse(SAME_GROUP_OTHER_MSG));

        String sessionId = first.conversation().sessionId(9L);
        assertThat(again.conversation().sessionId(9L)).isEqualTo(sessionId);
        // agentx_session.session_id 为 varchar(36)：确定性 UUID，且不暴露第三方原始 ID
        assertThat(sessionId).hasSize(36)
                .matches("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}");
        // 不同连接落到不同转轮，同一个机器人服务两个连接不会互相串历史
        assertThat(first.conversation().sessionId(10L)).isNotEqualTo(sessionId);
    }

    @Test
    void missingMessageIdIsSkippedBecauseItCannotBeDeduplicated() {
        String frame = """
                {"cmd":"aibot_msg_callback","headers":{"req_id":"r1"},
                 "body":{"chatid":"wr_a","chattype":"group","from":{"userid":"zhangsan"},"msgtype":"text"}}
                """;

        assertThat(WeComImChannelAdapter.toInbound(9L, WeComAiBotFrames.parse(frame))).isNull();
    }

    @Test
    void groupWithoutChatIdIsSkippedBecauseReplyHasNoAddress() {
        String frame = """
                {"cmd":"aibot_msg_callback","headers":{"req_id":"r1"},
                 "body":{"msgid":"m1","chattype":"group","from":{"userid":"zhangsan"},"msgtype":"text"}}
                """;

        assertThat(WeComImChannelAdapter.toInbound(9L, WeComAiBotFrames.parse(frame))).isNull();
    }

    @Test
    void nonTextMessageKeepsItsTypeAndLosesNoText() {
        String frame = """
                {"cmd":"aibot_msg_callback","headers":{"req_id":"r1"},
                 "body":{"msgid":"m1","chatid":"wr_a","chattype":"group","from":{"userid":"zhangsan"},
                         "msgtype":"voice","voice":{"content":"..."},"aeskey":"k1"}}
                """;
        InboundMessage message = WeComImChannelAdapter.toInbound(9L, WeComAiBotFrames.parse(frame));

        // 语音没有 STT，一期按非文本降级；msgType 保留原文才能回出「你的语音我读不到」
        assertThat(message.text()).isNull();
        assertThat(message.msgType()).isEqualTo("voice");
        assertThat(message.conversation().subjectId()).isEqualTo("wr_a");
    }

    @Test
    void streamIdNeverEntersTheNormalizedMessage() {
        String frame = """
                {"cmd":"aibot_msg_callback","headers":{"req_id":"r1","stream_id":"stream_should_not_persist"},
                 "body":{"msgid":"m1","chattype":"single","from":{"userid":"zhangsan"},
                         "msgtype":"text","text":{"content":"hi"},"stream_id":"stream_should_not_persist"}}
                """;
        InboundMessage message = WeComImChannelAdapter.toInbound(9L, WeComAiBotFrames.parse(frame));

        // 会话键与句柄的可持久部分都不携带 stream_id；payload 是原始业务体，只用于规则流入参
        assertThat(message.conversation().key()).doesNotContain("stream");
        assertThat(message.reply().durableChatId()).doesNotContain("stream");
        assertThat(message.reply().chatType()).isEqualTo(ConversationKey.CHAT_TYPE_DM);
    }

    @Test
    void unparsableFrameYieldsNoMessage() {
        assertThat(WeComAiBotFrames.parse("not json")).isNull();
        assertThat(WeComAiBotFrames.parse(null)).isNull();
        assertThat(WeComAiBotFrames.parse("")).isNull();
    }

    @Test
    void streamFramesCarryFullContentAndFinishFlag() {
        Map<String, Object> body = WeComAiBotFrames.streamBody("stream_1", "已累计的全文", true);

        assertThat(body).containsEntry("msgtype", "stream");
        assertThat(asMap(body.get("stream"))).containsEntry("id", "stream_1")
                .containsEntry("content", "已累计的全文")
                .containsEntry("finish", true);
    }

    @Test
    void proactivePushAddressesConversationByChatTypeNumber() {
        assertThat(WeComAiBotFrames.sendMarkdownBody("wr_group", true, "**hi**"))
                .containsEntry("chatid", "wr_group")
                .containsEntry("chat_type", WeComAiBotFrames.CHAT_TYPE_GROUP)
                .containsEntry("msgtype", "markdown");
        // 单聊的会话地址就是发送者 userid，chat_type 为 1
        assertThat(WeComAiBotFrames.sendMarkdownBody("zhangsan", false, "hi"))
                .containsEntry("chatid", "zhangsan")
                .containsEntry("chat_type", WeComAiBotFrames.CHAT_TYPE_DM);
    }

    @Test
    void encodedFrameKeepsReqIdInHeadersOnly() {
        String json = WeComAiBotFrames.encode(WeComAiBotFrames.CMD_RESPOND_MSG, "req_1",
                WeComAiBotFrames.streamBody("stream_1", "内容", false));

        WeComAiBotFrames.Frame frame = WeComAiBotFrames.parse(json);
        assertThat(frame.cmd()).isEqualTo(WeComAiBotFrames.CMD_RESPOND_MSG);
        assertThat(frame.reqId()).isEqualTo("req_1");
        assertThat(frame.body()).containsEntry("msgtype", "stream");
        assertThat(frame.errcode()).isNull();
    }

    @Test
    void subscribeAckExposesErrcodeAndErrmsgForLogging() {
        WeComAiBotFrames.Frame ok = WeComAiBotFrames.parse(
                "{\"cmd\":\"aibot_subscribe\",\"headers\":{\"req_id\":\"r1\"},\"body\":{\"errcode\":0,\"errmsg\":\"ok\"}}");
        assertThat(ok.errcode()).isZero();
        assertThat(ok.errmsg()).isEqualTo("ok");

        WeComAiBotFrames.Frame bad = WeComAiBotFrames.parse(
                "{\"cmd\":\"aibot_subscribe\",\"body\":{\"errcode\":\"40013\",\"errmsg\":\"invalid secret\"}}");
        assertThat(bad.errcode()).isEqualTo(40013);
    }

    @Test
    void imageMessageCarriesTemporaryDownloadCredentialsOnlyInMemory() {
        String frame = """
                {"cmd":"aibot_msg_callback","headers":{"req_id":"r1"},
                 "body":{"msgid":"m_img","chattype":"single","from":{"userid":"lisi"},"msgtype":"image",
                         "image":{"url":"https://ww.example.invalid/aes/img?k=1","aeskey":"S0VZ"}}}
                """;

        InboundMessage message = WeComImChannelAdapter.toInbound(9L, WeComAiBotFrames.parse(frame));

        assertThat(message.text()).isNull();
        assertThat(message.msgType()).isEqualTo("image");
        assertThat(message.media()).hasSize(1);
        assertThat(message.media().get(0).isImage()).isTrue();
        assertThat(message.media().get(0).url()).isEqualTo("https://ww.example.invalid/aes/img?k=1");
        assertThat(message.media().get(0).aesKey()).isEqualTo("S0VZ");
        // 临时地址与密钥不进入会话键与可持久句柄
        assertThat(message.conversation().key()).doesNotContain("aeskey").doesNotContain("http");
        assertThat(message.reply().durableChatId()).isEqualTo("lisi");
    }

    @Test
    void fileMessageKeepsTheFileKind() {
        String frame = """
                {"cmd":"aibot_msg_callback","headers":{"req_id":"r1"},
                 "body":{"msgid":"m_file","chattype":"single","from":{"userid":"lisi"},"msgtype":"file",
                         "file":{"url":"https://ww.example.invalid/aes/report","aeskey":"S0VZ"}}}
                """;

        InboundMessage message = WeComImChannelAdapter.toInbound(9L, WeComAiBotFrames.parse(frame));

        assertThat(message.media()).hasSize(1);
        assertThat(message.media().get(0).isFile()).isTrue();
        assertThat(message.media().get(0).url()).isEqualTo("https://ww.example.invalid/aes/report");
    }

    @Test
    void mediaMessageWithoutADownloadUrlStillReachesTheRouter() {
        String frame = """
                {"cmd":"aibot_msg_callback","headers":{"req_id":"r1"},
                 "body":{"msgid":"m_bad","chattype":"single","from":{"userid":"lisi"},"msgtype":"image",
                         "image":{"aeskey":"S0VZ"}}}
                """;

        InboundMessage message = WeComImChannelAdapter.toInbound(9L, WeComAiBotFrames.parse(frame));

        // 没有地址就没法登记附件，但消息本身仍然要如实上报，让路由给出「读不到内容」的解释
        assertThat(message).isNotNull();
        assertThat(message.media()).isEmpty();
        assertThat(message.msgType()).isEqualTo("image");
    }

    @Test
    void ackErrcodeAtTopLevelIsVisibleToCallers() {
        WeComAiBotFrames.Frame ack = WeComAiBotFrames.parse(
                "{\"headers\":{\"req_id\":\"r1\"},\"errcode\":40001,\"errmsg\":\"upload failed\"}");

        // 回执帧没有 cmd，errcode/errmsg 在顶层；上传流程靠这一层判断每一步是否成功
        assertThat(ack.cmd()).isNull();
        assertThat(ack.errcode()).isEqualTo(40001);
        assertThat(ack.errmsg()).isEqualTo("upload failed");
    }

    @Test
    void mediaBodyTargetsTheConversationWithTheUploadedMediaId() {
        Map<String, Object> body = WeComAiBotFrames.sendMediaBody("wr_group", true,
                WeComAiBotFrames.MEDIA_TYPE_IMAGE, "media_1");

        assertThat(body).containsEntry("chatid", "wr_group")
                .containsEntry("chat_type", WeComAiBotFrames.CHAT_TYPE_GROUP)
                .containsEntry("msgtype", "image");
        assertThat(asMap(body.get("image"))).containsEntry("media_id", "media_1");
    }

    private static final String SAME_GROUP_OTHER_MSG = """
            {"cmd":"aibot_msg_callback","headers":{"req_id":"another_req"},
             "body":{"msgid":"msg_other","chatid":"wr_chatid_group_a","chattype":"group",
                     "from":{"userid":"zhangsan"},"msgtype":"text","text":{"content":"再问一次"}}}
            """;

    @SuppressWarnings("unchecked")
    private static Map<String, Object> asMap(Object value) {
        return (Map<String, Object>) value;
    }
}
