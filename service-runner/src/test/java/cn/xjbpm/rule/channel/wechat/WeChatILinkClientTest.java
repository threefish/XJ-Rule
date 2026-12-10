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

import cn.xjbpm.rule.channel.ChannelInboundRouter;
import cn.xjbpm.rule.channel.ChannelMessageLogService;
import cn.xjbpm.rule.channel.ChannelReplyPort.MediaSource;
import cn.xjbpm.rule.channel.InboundMessage;
import cn.xjbpm.rule.engine.runtime.model.credentials.WeChatBotCredential;
import cn.xjbpm.rule.properties.WeChatProperties;
import cn.xjbpm.rule.service.ConnectionStateService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.ArgumentMatchers.nullable;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.same;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * 长轮询客户端生命周期与入站分流。
 * <p>
 * 上游全部用桩替代：这里验证的是本地状态机、附件入站分流与出站串行队列，
 * 不代表腾讯线上行为已经验证。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
@ExtendWith(MockitoExtension.class)
class WeChatILinkClientTest {

    private static final Long CONNECTION_ID = 9L;
    private static final String BASE_URL = "https://ilinkai.weixin.qq.com";
    private static final String BOT_TOKEN = "bot-token-should-not-appear-in-status";
    private static final String OWNER = "wx_owner_001";

    @Mock
    private WeChatILinkApi iLinkApi;
    @Mock
    private WeChatMediaUploader mediaUploader;
    @Mock
    private ChannelInboundRouter inboundRouter;
    @Mock
    private ChannelMessageLogService messageLogService;
    @Mock
    private ConnectionStateService connectionStateService;

    private WeChatILinkClient client;

    @AfterEach
    void tearDown() {
        if (client != null) {
            client.stop();
        }
    }

    @Test
    void aCredentialWithoutTokenIsReportedInsteadOfThrown() {
        client = client(credential(null));

        client.start();

        assertThat(client.isRunning()).isFalse();
        assertThat(client.status().reason()).isEqualTo(WeChatBotStatus.Reason.LOGIN_EXPIRED);
        assertThat(client.status().detail()).contains("重新扫码");
        verifyNoInteractions(iLinkApi);
    }

    @Test
    void anEgressRejectionKeepsItsCauseOnTheConnectionList() {
        when(iLinkApi.normalizeBaseUrl(nullable(String.class)))
                .thenThrow(new IllegalArgumentException("微信接入地址必须使用 https"));
        client = client(credential(BOT_TOKEN));

        client.start();

        assertThat(client.isRunning()).isFalse();
        assertThat(client.status().reason()).isEqualTo(WeChatBotStatus.Reason.EGRESS_DENIED);
        assertThat(client.status().detail()).contains("https");
    }

    @Test
    void aTimedOutLongPollStillCountsAsOnlineAndStopIsExplicit() throws Exception {
        when(iLinkApi.normalizeBaseUrl(nullable(String.class))).thenReturn(BASE_URL);
        AtomicInteger calls = new AtomicInteger();
        when(iLinkApi.getUpdates(anyString(), anyString(), anyString(), anyInt())).thenAnswer(invocation -> {
            if (calls.incrementAndGet() == 1) {
                // 长轮询超时属于正常控制流：没有新消息不代表连接失败
                return new WeChatILinkApi.Updates(List.of(), "", null, true, 0, null, null);
            }
            Thread.sleep(60_000);
            return null;
        });
        client = client(credential(BOT_TOKEN));

        client.start();

        await("进入 ONLINE", () -> client.status().reason() == WeChatBotStatus.Reason.ONLINE);
        assertThat(client.isRunning()).isTrue();

        client.stop();

        assertThat(client.isRunning()).isFalse();
        assertThat(client.status().reason()).isEqualTo(WeChatBotStatus.Reason.STOPPED);
    }

    @Test
    void aStaleTokenMarksLoginExpiredAndRefusesFurtherSends() throws Exception {
        when(iLinkApi.normalizeBaseUrl(nullable(String.class))).thenReturn(BASE_URL);
        when(iLinkApi.getUpdates(anyString(), anyString(), anyString(), anyInt()))
                .thenReturn(new WeChatILinkApi.Updates(List.of(), "", null, false, -14, -14, "stale"));
        client = client(credential(BOT_TOKEN));

        client.start();

        await("进入 LOGIN_EXPIRED", () -> client.status().reason() == WeChatBotStatus.Reason.LOGIN_EXPIRED);
        // 失效后不再排队：排进去也发不出去，只会延迟用户看到「请重新扫码」的时机
        assertThat(client.sendText(OWNER, "ctx", "hi")).isFalse();
        verify(iLinkApi, never()).sendText(anyString(), anyString(), anyString(), any(), any());
    }

    @Test
    void unexpectedPollingFailureDoesNotExposeSensitiveRuntimeMessages() throws Exception {
        when(iLinkApi.normalizeBaseUrl(nullable(String.class))).thenReturn(BASE_URL);
        when(iLinkApi.getUpdates(anyString(), anyString(), anyString(), anyInt()))
                .thenThrow(new IllegalStateException("bot_token=sensitive-token full_url=https://cdn.example/signed"));
        client = client(credential(BOT_TOKEN));

        client.start();

        await("进入 RECONNECTING", () -> client.status().reason() == WeChatBotStatus.Reason.RECONNECTING);
        assertThat(client.status().detail()).contains("微信长轮询处理异常")
                .doesNotContain("sensitive-token", "signed");
    }

    @Test
    void anImageWithoutTextEntersTheRouterWithItsMediaCredential() throws Exception {
        when(iLinkApi.normalizeBaseUrl(nullable(String.class))).thenReturn(BASE_URL);
        stubFirstBatchThenHang(imageMessage());
        client = client(credential(BOT_TOKEN));

        client.start();

        ArgumentCaptor<InboundMessage> captor = ArgumentCaptor.forClass(InboundMessage.class);
        verify(inboundRouter, timeout(3_000)).route(captor.capture());
        assertThat(captor.getValue().text()).isNull();
        assertThat(captor.getValue().hasMedia()).isTrue();
        assertThat(captor.getValue().media().get(0).isImage()).isTrue();
        verify(iLinkApi, never()).sendText(anyString(), anyString(), anyString(), any(), any());
        verify(messageLogService, never()).recordInbound(any(), any());
        verify(connectionStateService, timeout(2_000)).saveCursorQuietly(CONNECTION_ID, "cursor-1");
    }

    @Test
    void aTextMessageIsRoutedAndTheCursorIsPersisted() throws Exception {
        when(iLinkApi.normalizeBaseUrl(nullable(String.class))).thenReturn(BASE_URL);
        stubFirstBatchThenHang(textMessage());
        client = client(credential(BOT_TOKEN));

        client.start();

        ArgumentCaptor<InboundMessage> captor = ArgumentCaptor.forClass(InboundMessage.class);
        verify(inboundRouter, timeout(3_000)).route(captor.capture());
        InboundMessage message = captor.getValue();
        assertThat(message.text()).isEqualTo("今天有多少单");
        assertThat(message.conversation().key()).isEqualTo("WECHAT:dm:" + OWNER);
        assertThat(message.messageId()).isEqualTo("7420000000000000124");
        verify(connectionStateService, timeout(2_000)).saveCursorQuietly(CONNECTION_ID, "cursor-1");
        // 文本的去重由路由负责，客户端不再重复登记
        verify(messageLogService, never()).recordInbound(any(), any());
    }

    @Test
    void queuedMediaIsReadAndUploadedOnTheSenderThread() throws Exception {
        when(iLinkApi.normalizeBaseUrl(nullable(String.class))).thenReturn(BASE_URL);
        stubFirstBatchThenHang(textMessage());
        WeChatILinkApi.UploadedMedia uploaded = new WeChatILinkApi.UploadedMedia("download-param", "aes-key", 3, 16);
        CountDownLatch uploadEntered = new CountDownLatch(1);
        CountDownLatch allowRead = new CountDownLatch(1);
        when(mediaUploader.upload(eq(BASE_URL), eq(BOT_TOKEN), eq(OWNER), eq("image/png"), any(MediaSource.class)))
                .thenAnswer(invocation -> {
                    uploadEntered.countDown();
                    if (!allowRead.await(3, TimeUnit.SECONDS)) {
                        throw new IllegalStateException("测试未放行媒体读取");
                    }
                    ((MediaSource) invocation.getArgument(4)).read();
                    return uploaded;
                });
        client = client(credential(BOT_TOKEN));
        client.start();
        await("进入 ONLINE", () -> client.status().reason() == WeChatBotStatus.Reason.ONLINE);
        java.util.concurrent.atomic.AtomicBoolean read = new java.util.concurrent.atomic.AtomicBoolean();
        MediaSource source = () -> {
            read.set(true);
            return new byte[]{1, 2, 3};
        };

        assertThat(client.sendMedia(OWNER, "ctx_img", "photo.png", "image/png", 3, source)).isTrue();
        assertThat(uploadEntered.await(3, TimeUnit.SECONDS)).isTrue();
        assertThat(read).isFalse();
        allowRead.countDown();

        verify(mediaUploader, timeout(3_000)).upload(eq(BASE_URL), eq(BOT_TOKEN), eq(OWNER), eq("image/png"),
                same(source));
        assertThat(read).isTrue();
        verify(iLinkApi, timeout(3_000)).sendMedia(eq(BASE_URL), eq(BOT_TOKEN), eq(OWNER), eq("ctx_img"),
                eq(true), eq("photo.png"), eq(uploaded));
        verify(messageLogService, timeout(3_000)).recordOutbound(eq(CONNECTION_ID), eq("WECHAT"),
                eq("WECHAT:dm:" + OWNER), eq("[图片] photo.png"), eq(true), isNull(), isNull());
    }

    private void stubFirstBatchThenHang(Map<String, Object> message) throws Exception {
        AtomicInteger calls = new AtomicInteger();
        when(iLinkApi.getUpdates(anyString(), anyString(), anyString(), anyInt())).thenAnswer(invocation -> {
            if (calls.incrementAndGet() == 1) {
                return new WeChatILinkApi.Updates(List.of(message), "cursor-1", null, false, 0, null, null);
            }
            Thread.sleep(60_000);
            return null;
        });
    }

    private WeChatILinkClient client(WeChatBotCredential credential) {
        return new WeChatILinkClient(CONNECTION_ID, credential, new WeChatProperties(), iLinkApi, mediaUploader,
                inboundRouter, messageLogService, connectionStateService);
    }

    private static WeChatBotCredential credential(String botToken) {
        WeChatBotCredential credential = new WeChatBotCredential();
        credential.setBotToken(botToken);
        credential.setIlinkBotId("bot-1");
        credential.setIlinkUserId(OWNER);
        credential.setBaseUrl(BASE_URL);
        return credential;
    }

    private static Map<String, Object> textMessage() {
        Map<String, Object> frame = baseMessage();
        frame.put("item_list", List.of(Map.of("type", 1, "text_item", Map.of("text", "今天有多少单"))));
        return frame;
    }

    private static Map<String, Object> imageMessage() {
        Map<String, Object> frame = baseMessage();
        frame.put("context_token", "ctx_img");
        frame.put("item_list", List.of(Map.of("type", 2, "image_item", Map.of(
                "media", Map.of("full_url", "https://cdn.example/image")))));
        return frame;
    }

    private static Map<String, Object> baseMessage() {
        Map<String, Object> frame = new LinkedHashMap<>();
        frame.put("message_id", "7420000000000000124");
        frame.put("message_type", 1);
        frame.put("from_user_id", OWNER);
        frame.put("context_token", "ctx_text");
        return frame;
    }

    private static void await(String action, BooleanSupplier condition) {
        long deadline = System.currentTimeMillis() + 3_000;
        while (System.currentTimeMillis() < deadline) {
            if (condition.getAsBoolean()) {
                return;
            }
            try {
                Thread.sleep(20);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new AssertionError("等待被中断: " + action, e);
            }
        }
        throw new AssertionError("等待超时: " + action);
    }
}