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
import cn.xjbpm.rule.channel.ChannelReplyPort.MediaSource;
import cn.xjbpm.rule.channel.ConversationKey;
import cn.xjbpm.rule.channel.ReplyHandle;
import cn.xjbpm.rule.manager.ResourceCacheManager;
import cn.xjbpm.rule.manager.SharedConnectionManager;
import cn.xjbpm.rule.properties.WeChatProperties;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.atLeast;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.same;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * 个人微信回复出口：平台无法编辑已发消息，长文本只能分条，且没送出去必须留账。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
@ExtendWith(MockitoExtension.class)
class WeChatReplyPortTest {

    private static final Long CONNECTION_ID = 9L;
    private static final String CHANNEL = "WECHAT";
    private static final String OWNER = "wx_owner_001";
    private static final String DM_KEY = CHANNEL + ":dm:" + OWNER;

    @Mock
    private ChannelMessageLogService messageLogService;
    @Mock
    private WeChatILinkClient client;

    private SharedConnectionManager sharedConnectionManager;
    private WeChatProperties properties;
    private WeChatReplyPort port;

    @BeforeEach
    void setUp() {
        // 用真实的连接表：出口的意义就是从运行时槽位取活着的客户端，桩掉它就测不到这一跳
        sharedConnectionManager = new SharedConnectionManager();
        sharedConnectionManager.createIfAbsent(CONNECTION_ID, ResourceCacheManager.ResourceType.WECHAT);
        sharedConnectionManager.setWeChatConnection(CONNECTION_ID, client);

        properties = new WeChatProperties();
        port = new WeChatReplyPort(sharedConnectionManager, messageLogService, properties);

        lenient().when(client.sendText(anyString(), any(), anyString())).thenReturn(true);
    }

    @Test
    void streamingFramesAreNotSentUntilTheFinishFrame() {
        boolean accepted = port.replyStream(handle("ctx_1"), "第一段", false);

        assertThat(accepted).isTrue();
        // 微信没有编辑已发消息的能力，中途推一次就会让用户收到半截答案
        verify(client, never()).sendText(anyString(), any(), anyString());

        assertThat(port.replyStream(handle("ctx_1"), "第一段+第二段", true)).isTrue();
        verify(client).sendText(OWNER, "ctx_1", "第一段+第二段");
    }

    @Test
    void longTextIsSplitWithAContinuationMark() {
        properties.setMaxTextChars(20);
        String content = "段落内容。\n\n".repeat(40);

        assertThat(port.push(handle(null), null, content)).isTrue();

        ArgumentCaptor<String> chunks = ArgumentCaptor.forClass(String.class);
        verify(client, atLeast(2)).sendText(eq(OWNER), any(), chunks.capture());
        List<String> sent = chunks.getAllValues();
        assertThat(sent.get(0)).doesNotStartWith("（续）");
        // 续段带标记，用户才知道这是上一条的延续；长度也不能因标记而超限
        assertThat(sent.subList(1, sent.size())).allSatisfy(chunk ->
                assertThat(chunk).startsWith("（续）"));
        assertThat(sent).allSatisfy(chunk -> assertThat(chunk.length()).isLessThanOrEqualTo(20));
    }

    @Test
    void theTitleOnlyGoesOnTheFirstChunk() {
        properties.setMaxTextChars(20);

        port.push(handle(null), "每日小结", "正文内容。".repeat(30));

        ArgumentCaptor<String> chunks = ArgumentCaptor.forClass(String.class);
        verify(client, atLeast(2)).sendText(eq(OWNER), any(), chunks.capture());
        assertThat(chunks.getAllValues().get(0)).startsWith("每日小结");
        assertThat(chunks.getAllValues().subList(1, chunks.getAllValues().size()))
                .allSatisfy(chunk -> assertThat(chunk).doesNotContain("每日小结"));
    }

    @Test
    void aMissingClientIsRecordedInsteadOfGoingSilent() {
        sharedConnectionManager.removeConnection(CONNECTION_ID);

        assertThat(port.replyStream(handle("ctx_1"), "答案", true)).isFalse();

        verify(messageLogService).recordOutbound(eq(CONNECTION_ID), eq(CHANNEL), eq(DM_KEY),
                eq("答案"), eq(false), eq("连接不可用"), isNull());
    }

    @Test
    void aRejectedEnqueueIsToldToTheCaller() {
        when(client.sendText(anyString(), any(), anyString())).thenReturn(false);

        assertThat(port.replyStream(handle("ctx_1"), "答案", true)).isFalse();

        verify(messageLogService).recordOutbound(eq(CONNECTION_ID), eq(CHANNEL), eq(DM_KEY),
                eq("答案"), eq(false), eq("出站队列已满或连接已停止"), isNull());
    }

    @Test
    void successfulDeliveriesAreLoggedOnlyOnceByTheClient() {
        assertThat(port.replyStream(handle("ctx_1"), "答案", true)).isTrue();

        // 出口再记一次成功会得到两行同一消息的流水；实际发送结果由客户端在发送后写
        verifyNoInteractions(messageLogService);
    }

    @Test
    void anAddresslessHandleIsRefusedWithoutTouchingTheClient() {
        ReplyHandle addressless = new ReplyHandle(CONNECTION_ID, CHANNEL, null,
                ConversationKey.CHAT_TYPE_DM, "ctx_1");

        assertThat(port.push(addressless, null, "答案")).isFalse();
        verify(client, never()).sendText(anyString(), any(), anyString());
    }

    @Test
    void theByteBudgetMatchesTheConfiguredCharacterLimit() {
        properties.setMaxTextChars(4000);

        // 一个汉字最多 3 字节，给调用方一个偏保守的预算
        assertThat(port.maxContentBytes()).isEqualTo(12_000);
        assertThat(port.channelType().name()).isEqualTo(CHANNEL);
    }

    @Test
    void mediaIsQueuedWithASanitizedNameWithoutReadingItInTheReplyThread() {
        AtomicBoolean read = new AtomicBoolean();
        MediaSource source = () -> {
            read.set(true);
            return new byte[]{1, 2, 3};
        };
        when(client.sendMedia(eq(OWNER), eq("ctx_1"), eq(".._photo.png"), eq("image/png"), eq(3L), same(source)))
                .thenReturn(true);

        assertThat(port.pushMedia(handle("ctx_1"), "../photo.png", "image/png", 3, source)).isTrue();

        assertThat(read).isFalse();
        verify(client).sendMedia(OWNER, "ctx_1", ".._photo.png", "image/png", 3, source);
        verifyNoInteractions(messageLogService);
    }

    @Test
    void oversizedMediaIsRejectedBeforeTheSourceIsRead() {
        AtomicBoolean read = new AtomicBoolean();
        MediaSource source = () -> {
            read.set(true);
            return new byte[0];
        };
        properties.setMaxImageBytes(2);

        assertThat(port.pushMedia(handle("ctx_1"), "large.png", "image/png", 3, source)).isFalse();

        assertThat(read).isFalse();
        verify(client, never()).sendMedia(anyString(), any(), anyString(), any(), anyLong(), any());
        verify(client).sendText(eq(OWNER), eq("ctx_1"), contains("超过微信大小限制"));
    }

    @Test
    void aRejectedMediaEnqueueIsRecordedWithoutReadingTheSource() {
        AtomicBoolean read = new AtomicBoolean();
        MediaSource source = () -> {
            read.set(true);
            return new byte[0];
        };
        when(client.sendMedia(anyString(), any(), anyString(), any(), anyLong(), any())).thenReturn(false);

        assertThat(port.pushMedia(handle(null), "report.pdf", "application/pdf", 10, source)).isFalse();

        assertThat(read).isFalse();
        verify(messageLogService).recordOutbound(eq(CONNECTION_ID), eq(CHANNEL), eq(DM_KEY),
                eq("文件：report.pdf"), eq(false), eq("出站队列已满或连接已停止"), isNull());
    }

    private ReplyHandle handle(String contextToken) {
        return new ReplyHandle(CONNECTION_ID, CHANNEL, OWNER, ConversationKey.CHAT_TYPE_DM, contextToken);
    }
}