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

import cn.xjbpm.rule.channel.ChannelMessageLogService;
import cn.xjbpm.rule.channel.ConversationKey;
import cn.xjbpm.rule.channel.ReplyHandle;
import cn.xjbpm.rule.manager.ResourceCacheManager;
import cn.xjbpm.rule.manager.SharedConnectionManager;
import cn.xjbpm.rule.node.enums.TriggerMode;
import cn.xjbpm.rule.properties.WeComAiBotProperties;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 企微机器人回复出口：两条出口各管一段，且失败必须留下账。
 * <p>
 * 这里不测「流式窗口过期」：过期由气泡的 openedAt 与配置窗口共同决定，两者都是私有状态，
 * 用反射去改内部字段等于给实现加隐性契约。窗口行为留给真实账号联调。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
@ExtendWith(MockitoExtension.class)
class WeComAiBotReplyPortTest {

    private static final Long CONNECTION_ID = 9L;
    private static final String CHANNEL = TriggerMode.WECOM_AIBOT.name();
    private static final String DM_KEY = CHANNEL + ":dm:zhangsan";

    @Mock
    private ChannelMessageLogService messageLogService;
    @Mock
    private WeComAiBotClient client;

    private SharedConnectionManager sharedConnectionManager;
    private WeComAiBotProperties properties;
    private WeComAiBotReplyPort port;

    @BeforeEach
    void setUp() {
        // 用真实的连接表：出口的全部意义就是「从运行时表里取活着的客户端」，桩掉它就测不到这一跳
        sharedConnectionManager = new SharedConnectionManager();
        sharedConnectionManager.createIfAbsent(CONNECTION_ID, ResourceCacheManager.ResourceType.WECOM_AIBOT);
        sharedConnectionManager.setWecomAiBotConnection(CONNECTION_ID, client);

        properties = new WeComAiBotProperties();
        port = new WeComAiBotReplyPort(sharedConnectionManager, messageLogService, properties);

        lenient().when(client.send(anyString(), any(), any())).thenReturn(true);
        lenient().when(client.request(anyString(), any(), anyInt())).thenAnswer(invocation -> {
            String cmd = invocation.getArgument(0);
            Map<String, Object> body = switch (cmd) {
                case WeComAiBotFrames.CMD_UPLOAD_MEDIA_INIT -> Map.of(WeComAiBotFrames.FIELD_UPLOAD_ID, "up_1");
                case WeComAiBotFrames.CMD_UPLOAD_MEDIA_FINISH -> Map.of(WeComAiBotFrames.FIELD_MEDIA_ID, "media_1");
                default -> Map.of();
            };
            return CompletableFuture.completedFuture(new WeComAiBotFrames.Frame(cmd, null, body, "{}"));
        });
    }

    @Test
    void streamFramesShareOneBubbleUntilTheFinishFrame() {
        port.replyStream(dmHandle("req_1"), "第一段", false);
        port.replyStream(dmHandle("req_1"), "第一段+第二段", false);
        port.replyStream(dmHandle("req_1"), "第一段+第二段（收尾）", true);

        List<Map<String, Object>> bodies = sentBodies();
        assertThat(bodies).hasSize(3);
        String bubble = streamId(bodies.get(0));
        assertThat(streamId(bodies.get(1))).isEqualTo(bubble);
        // 收尾帧仍属于同一条气泡，否则用户会看到两条各说一半的消息
        assertThat(streamId(bodies.get(2))).isEqualTo(bubble);
    }

    @Test
    void everyStreamFrameCarriesTheWholeText() {
        port.replyStream(dmHandle("req_1"), "今天共 128 单", false);

        Map<String, Object> body = sentBodies().get(0);
        assertThat(body.get("msgtype")).isEqualTo("stream");
        // 协议按整条气泡替换而非追加，把增量直接转发出去，用户只会看到最后一个碎片
        assertThat(streamContent(body)).isEqualTo("今天共 128 单");
        assertThat(streamFinish(body)).isEqualTo(false);
    }

    @Test
    void theReplyReusesTheCallbackReqId() {
        port.replyStream(dmHandle("req_callback"), "答案", true);

        verify(client).send(eq(WeComAiBotFrames.CMD_RESPOND_MSG), eq("req_callback"), any());
    }

    @Test
    void aHandleWithoutAReqIdPushesInsteadOfReplying() {
        port.replyStream(dmHandle(null), "定时任务的结果", false);

        verify(client).send(eq(WeComAiBotFrames.CMD_SEND_MSG), isNull(), any());
        Map<String, Object> body = sentBodies().get(0);
        assertThat(body.get(WeComAiBotFrames.FIELD_CHAT_ID)).isEqualTo("zhangsan");
        assertThat(body.get("chat_type")).isEqualTo(WeComAiBotFrames.CHAT_TYPE_DM);
    }

    @Test
    void groupPushAddressesTheGroupAndMarksItAsGroup() {
        port.push(groupHandle(), null, "今天的订单");

        Map<String, Object> body = sentBodies().get(0);
        assertThat(body.get(WeComAiBotFrames.FIELD_CHAT_ID)).isEqualTo("wr_group_1");
        assertThat(body.get("chat_type")).isEqualTo(WeComAiBotFrames.CHAT_TYPE_GROUP);
    }

    @Test
    void everyChunkFitsTheByteLimitIncludingTheContinuationMark() {
        properties.setMaxMarkdownBytes(200);

        port.push(dmHandle(null), null, "段落内容。\n\n".repeat(40));

        List<Map<String, Object>> bodies = sentBodies();
        assertThat(bodies).hasSizeGreaterThanOrEqualTo(2);
        // 标记是切完之后才补上的，不预留就会让每条「（续）」超出上限几个字节，而超长帧会被通道直接拒绝
        assertThat(bodies).allSatisfy(body -> assertThat(markdownOf(body).getBytes(StandardCharsets.UTF_8).length)
                .isLessThanOrEqualTo(200));
        assertThat(markdownOf(bodies.get(0))).doesNotStartWith("（续）");
        assertThat(bodies.subList(1, bodies.size())).allSatisfy(body ->
                assertThat(markdownOf(body)).startsWith("（续）"));
    }

    @Test
    void theTitleOnlyGoesOnTheFirstMessage() {
        properties.setMaxMarkdownBytes(200);

        port.push(dmHandle(null), "每日小结", "正文内容。".repeat(60));

        List<Map<String, Object>> bodies = sentBodies();
        assertThat(bodies).hasSizeGreaterThanOrEqualTo(2);
        assertThat(markdownOf(bodies.get(0))).startsWith("### 每日小结");
        assertThat(bodies.subList(1, bodies.size())).allSatisfy(body ->
                assertThat(markdownOf(body)).doesNotContain("每日小结"));
    }

    @Test
    void overBudgetStreamContentIsTruncatedWithAnExplicitNote() {
        properties.setMaxMarkdownBytes(120);

        port.replyStream(dmHandle("req_1"), "很长".repeat(200), false);

        String content = streamContent(sentBodies().get(0));
        assertThat(content).contains("内容较长，余下部分另起一条");
        assertThat(content.getBytes(StandardCharsets.UTF_8).length).isLessThanOrEqualTo(120);
    }

    @Test
    void aMissingClientIsRecordedInsteadOfGoingSilent() {
        sharedConnectionManager.removeConnection(CONNECTION_ID);

        boolean sent = port.replyStream(dmHandle("req_1"), "答案", true);

        assertThat(sent).isFalse();
        verify(messageLogService).recordOutbound(eq(CONNECTION_ID), eq(CHANNEL), eq(DM_KEY), eq("答案"),
                eq(false), eq("连接不可用"), isNull());
    }

    @Test
    void aKickedClientIsNotTreatedAsLive() {
        // 被顶号的条目仍留在注册表里，判不出 stopped 就会把回复静默吞掉
        lenient().when(client.isStopped()).thenReturn(true);

        assertThat(port.replyStream(dmHandle("req_1"), "答案", true)).isFalse();
        verify(messageLogService).recordOutbound(eq(CONNECTION_ID), eq(CHANNEL), eq(DM_KEY), eq("答案"),
                eq(false), eq("连接不可用"), isNull());
    }

    @Test
    void aFullOutboundQueueIsToldToTheCaller() {
        lenient().when(client.send(anyString(), any(), any())).thenReturn(false);

        assertThat(port.replyStream(dmHandle("req_1"), "答案", true)).isFalse();
        verify(messageLogService).recordOutbound(eq(CONNECTION_ID), eq(CHANNEL), eq(DM_KEY), eq("答案"),
                eq(false), eq("出站队列已满"), isNull());
    }

    @Test
    void successfulOutboundIsLoggedAgainstTheDurableConversationKey() {
        port.replyStream(dmHandle("req_1"), "答案", true);

        // 一次性句柄不进会话键：落库的键必须在重启后仍然可寻址
        verify(messageLogService).recordOutbound(eq(CONNECTION_ID), eq(CHANNEL), eq(DM_KEY), eq("答案"),
                eq(true), isNull(), isNull());
        assertThat(DM_KEY).doesNotContain("req_");
    }

    @Test
    void pushWithoutADurableAddressIsRefusedWithoutTouchingTheWire() {
        ReplyHandle addressless = new ReplyHandle(CONNECTION_ID, CHANNEL, null,
                ConversationKey.CHAT_TYPE_DM, "req_1");

        assertThat(port.push(addressless, null, "答案")).isFalse();
        verify(client, never()).send(anyString(), any(), any());
    }

    @Test
    void producedImageIsUploadedThenSentAsAnImageBubble() {
        byte[] data = "png-bytes".getBytes(StandardCharsets.UTF_8);

        assertThat(port.pushMedia(dmHandle("req_1"), "chart.png", "image/png", data.length, () -> data)).isTrue();

        Map<String, Object> init = uploadBody(WeComAiBotFrames.CMD_UPLOAD_MEDIA_INIT);
        assertThat(init).containsEntry(WeComAiBotFrames.FIELD_MEDIA_TYPE, "image")
                .containsEntry(WeComAiBotFrames.FIELD_FILENAME, "chart.png")
                .containsEntry(WeComAiBotFrames.FIELD_TOTAL_SIZE, (long) data.length)
                .containsEntry(WeComAiBotFrames.FIELD_TOTAL_CHUNKS, 1);
        assertThat(String.valueOf(init.get(WeComAiBotFrames.FIELD_MD5))).hasSize(32);

        Map<String, Object> chunk = uploadBody(WeComAiBotFrames.CMD_UPLOAD_MEDIA_CHUNK);
        assertThat(chunk).containsEntry(WeComAiBotFrames.FIELD_UPLOAD_ID, "up_1")
                .containsEntry(WeComAiBotFrames.FIELD_CHUNK_INDEX, 0)
                .containsEntry(WeComAiBotFrames.FIELD_BASE64_DATA, Base64.getEncoder().encodeToString(data));

        Map<String, Object> sent = sentBodies().get(0);
        assertThat(sent).containsEntry(WeComAiBotFrames.FIELD_MSG_TYPE, "image")
                .containsEntry(WeComAiBotFrames.FIELD_CHAT_ID, "zhangsan")
                .containsEntry("chat_type", WeComAiBotFrames.CHAT_TYPE_DM);
        assertThat(asMap(sent.get(WeComAiBotFrames.FIELD_IMAGE)))
                .containsEntry(WeComAiBotFrames.FIELD_MEDIA_ID, "media_1");
    }

    @Test
    void nonImageMediaIsSentAsAFileMessage() {
        byte[] data = new byte[]{1, 2, 3};

        assertThat(port.pushMedia(dmHandle("req_1"), "report.pdf", "application/pdf", data.length, () -> data))
                .isTrue();

        assertThat(uploadBody(WeComAiBotFrames.CMD_UPLOAD_MEDIA_INIT))
                .containsEntry(WeComAiBotFrames.FIELD_MEDIA_TYPE, "file");
        Map<String, Object> sent = sentBodies().get(0);
        assertThat(sent).containsEntry(WeComAiBotFrames.FIELD_MSG_TYPE, "file");
        assertThat(asMap(sent.get(WeComAiBotFrames.FIELD_FILE)))
                .containsEntry(WeComAiBotFrames.FIELD_MEDIA_ID, "media_1");
    }

    @Test
    void unsupportedImageFormatsAreSentAsFilesInsteadOfBeingRejected() {
        // 企微图片消息只收 png/jpeg/gif；webp 整条按图片发会被平台拒绝，用户连文件都收不到
        assertThat(port.pushMedia(dmHandle("req_1"), "photo.webp", "image/webp", 4, () -> new byte[]{1, 2, 3, 4}))
                .isTrue();

        assertThat(uploadBody(WeComAiBotFrames.CMD_UPLOAD_MEDIA_INIT))
                .containsEntry(WeComAiBotFrames.FIELD_MEDIA_TYPE, "file");
        assertThat(sentBodies().get(0)).containsEntry(WeComAiBotFrames.FIELD_MSG_TYPE, "file");
    }

    @Test
    void oversizedMediaIsRejectedBeforeTouchingTheDiskOrTheWire() {
        AtomicBoolean read = new AtomicBoolean(false);

        boolean sent = port.pushMedia(dmHandle("req_1"), "big.png", "image/png",
                WeComAiBotMediaUploader.MAX_IMAGE_BYTES + 1, () -> {
                    read.set(true);
                    return new byte[0];
                });

        assertThat(sent).isFalse();
        assertThat(read).isFalse();
        verify(client, never()).request(anyString(), any(), anyInt());
        // 送不出去也要有交代：用户知道去哪拿，而不是以为助手漏了文件
        assertThat(sentBodies()).hasSize(1);
        assertThat(markdownOf(sentBodies().get(0)))
                .contains("big.png").contains("超过企微素材上限").contains("Web 端下载");
        verify(messageLogService).recordOutbound(eq(CONNECTION_ID), eq(CHANNEL), eq(DM_KEY),
                eq("[图片] big.png"), eq(false), eq("超出通道素材上限"), isNull());
    }

    @Test
    void aRejectedUploadIsRecordedAndNothingIsSent() {
        when(client.request(eq(WeComAiBotFrames.CMD_UPLOAD_MEDIA_INIT), any(), anyInt()))
                .thenReturn(CompletableFuture.completedFuture(new WeComAiBotFrames.Frame(
                        WeComAiBotFrames.CMD_UPLOAD_MEDIA_INIT, null,
                        Map.of(WeComAiBotFrames.FIELD_ERRCODE, 40013, WeComAiBotFrames.FIELD_ERRMSG, "invalid media"),
                        "{}")));

        boolean sent = port.pushMedia(dmHandle("req_1"), "chart.png", "image/png", 3, () -> new byte[]{1, 2, 3});

        assertThat(sent).isFalse();
        verify(client, never()).send(eq(WeComAiBotFrames.CMD_SEND_MSG), any(), any());
        verify(messageLogService).recordOutbound(eq(CONNECTION_ID), eq(CHANNEL), eq(DM_KEY),
                eq("[图片] chart.png"), eq(false), contains("errcode=40013"), isNull());
    }

    @Test
    void mediaPushWithoutADurableAddressReadsNothing() {
        ReplyHandle addressless = new ReplyHandle(CONNECTION_ID, CHANNEL, null,
                ConversationKey.CHAT_TYPE_DM, "req_1");
        AtomicBoolean read = new AtomicBoolean(false);

        boolean sent = port.pushMedia(addressless, "chart.png", "image/png", 3, () -> {
            read.set(true);
            return new byte[]{1, 2, 3};
        });

        assertThat(sent).isFalse();
        assertThat(read).isFalse();
        verify(client, never()).request(anyString(), any(), anyInt());
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> uploadBody(String cmd) {
        ArgumentCaptor<Map<String, Object>> captor = ArgumentCaptor.forClass(Map.class);
        verify(client).request(eq(cmd), captor.capture(), eq(WeComAiBotMediaUploader.ACK_TIMEOUT_SECONDS));
        return captor.getValue();
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> asMap(Object value) {
        return (Map<String, Object>) value;
    }

    private ReplyHandle dmHandle(String reqId) {
        return new ReplyHandle(CONNECTION_ID, CHANNEL, "zhangsan", ConversationKey.CHAT_TYPE_DM, reqId);
    }

    private ReplyHandle groupHandle() {
        return new ReplyHandle(CONNECTION_ID, CHANNEL, "wr_group_1", ConversationKey.CHAT_TYPE_GROUP, "req_2");
    }

    /**
     * 捕获到目前为止实际发出的每一帧业务体
     */
    @SuppressWarnings("unchecked")
    private List<Map<String, Object>> sentBodies() {
        ArgumentCaptor<Map<String, Object>> captor = ArgumentCaptor.forClass(Map.class);
        verify(client, atLeastOnce()).send(anyString(), any(), captor.capture());
        return captor.getAllValues();
    }

    @SuppressWarnings("unchecked")
    private static String streamId(Map<String, Object> body) {
        return String.valueOf(((Map<String, Object>) body.get("stream")).get("id"));
    }

    @SuppressWarnings("unchecked")
    private static String streamContent(Map<String, Object> body) {
        return String.valueOf(((Map<String, Object>) body.get("stream")).get(WeComAiBotFrames.FIELD_CONTENT));
    }

    @SuppressWarnings("unchecked")
    private static Object streamFinish(Map<String, Object> body) {
        return ((Map<String, Object>) body.get("stream")).get("finish");
    }

    @SuppressWarnings("unchecked")
    private static String markdownOf(Map<String, Object> body) {
        return String.valueOf(((Map<String, Object>) body.get("markdown")).get(WeComAiBotFrames.FIELD_CONTENT));
    }
}
