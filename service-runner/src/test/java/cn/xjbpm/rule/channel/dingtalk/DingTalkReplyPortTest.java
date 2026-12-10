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

import cn.xjbpm.rule.channel.ChannelMessageLogService;
import cn.xjbpm.rule.channel.ChannelReplyPort;
import cn.xjbpm.rule.channel.ReplyHandle;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 钉钉回复出口：一次调用发一条消息，长文分段，失败不静默。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
class DingTalkReplyPortTest {

    private static final Long CONNECTION_ID = 1L;
    private static final String WEBHOOK = "https://oapi.dingtalk.com/robot/sendBySession?session=example";

    private ChannelMessageLogService messageLogService;
    private List<Sent> sent;
    private DingTalkReplyPort port;

    @BeforeEach
    void setUp() {
        messageLogService = mock(ChannelMessageLogService.class);
        sent = new ArrayList<>();
        port = new DingTalkReplyPort(messageLogService, (webhook, title, text) -> {
            sent.add(new Sent(webhook, title, text));
            return new DingTalkReplyPort.Result(true, null);
        });
    }

    @Test
    void sendsAnswerToTheOneShotSessionWebhook() {
        boolean ok = port.replyText(handle(WEBHOOK), null, "你好，我是智能助手");

        assertThat(ok).isTrue();
        assertThat(sent).hasSize(1);
        assertThat(sent.get(0).webhook()).isEqualTo(WEBHOOK);
        assertThat(sent.get(0).title()).isNull();
        assertThat(sent.get(0).text()).isEqualTo("你好，我是智能助手");
        verify(messageLogService).recordOutbound(eq(CONNECTION_ID), eq("DINGTALK"), eq("DINGTALK:dm:manager284"),
                eq("你好，我是智能助手"), eq(true), eq(null), eq(null));
    }

    @Test
    void longAnswerIsSplitWithContinuationMarkers() {
        StringBuilder longText = new StringBuilder();
        for (int i = 0; i < 600; i++) {
            longText.append("这是第").append(i).append("段很长的回答内容。");
        }

        port.replyText(handle(WEBHOOK), null, longText.toString());

        assertThat(sent.size()).isGreaterThan(1);
        for (int i = 0; i < sent.size(); i++) {
            String text = sent.get(i).text();
            assertThat(text.getBytes(StandardCharsets.UTF_8).length).isLessThanOrEqualTo(port.maxContentBytes());
            if (i > 0) {
                assertThat(text).startsWith("（续）");
            }
        }
    }

    @Test
    void missingSessionWebhookSendsNothing() {
        boolean ok = port.replyText(handle(null), null, "没有回复地址");

        assertThat(ok).isFalse();
        assertThat(sent).isEmpty();
        verify(messageLogService, never()).recordOutbound(any(), anyString(), any(), anyString(),
                anyBoolean(), any(), any());
    }

    @Test
    void senderFailureIsReportedAndRecorded() {
        port = new DingTalkReplyPort(messageLogService,
                (webhook, title, text) -> new DingTalkReplyPort.Result(false, "errcode=310000, 关键词不匹配"));

        boolean ok = port.replyText(handle(WEBHOOK), null, "回答");

        assertThat(ok).isFalse();
        verify(messageLogService).recordOutbound(eq(CONNECTION_ID), eq("DINGTALK"), eq("DINGTALK:dm:manager284"),
                eq("回答"), eq(false), eq("errcode=310000, 关键词不匹配"), eq(null));
    }

    @Test
    void imageProducedMediaIsSentAsInlineMarkdown() {
        boolean ok = port.pushMedia(handle(WEBHOOK), "chart.png", "image/png", 3,
                source("https://files/ACCESS1"));

        assertThat(ok).isTrue();
        assertThat(sent).hasSize(1);
        assertThat(sent.get(0).title()).isEqualTo("chart.png");
        // 图片走 markdown 内嵌，另附原图链接，客户端不渲染时仍可点击
        assertThat(sent.get(0).text())
                .isEqualTo("![chart.png](https://files/ACCESS1)\n\n[下载原图](https://files/ACCESS1)");
        verify(messageLogService).recordOutbound(eq(CONNECTION_ID), eq("DINGTALK"),
                eq("DINGTALK:dm:manager284"),
                eq("![chart.png](https://files/ACCESS1)\n\n[下载原图](https://files/ACCESS1)"),
                eq(true), eq(null), eq(null));
    }

    @Test
    void nativeMediaIsSentBeforeAnyWebhookMarkdown() {
        DingTalkOutboundMediaSender mediaSender = mock(DingTalkOutboundMediaSender.class);
        when(mediaSender.send(any(), eq("chart.png"), eq("image/png"), any()))
                .thenReturn(DingTalkOutboundMediaSender.Result.ok());
        port = new DingTalkReplyPort(messageLogService, (webhook, title, text) -> {
            sent.add(new Sent(webhook, title, text));
            return new DingTalkReplyPort.Result(true, null);
        }, mediaSender);

        boolean ok = port.pushMedia(handle(WEBHOOK), "chart.png", "image/png", 3,
                source("https://files/ACCESS1"));

        assertThat(ok).isTrue();
        assertThat(sent).isEmpty();
        verify(messageLogService).recordOutbound(eq(CONNECTION_ID), eq("DINGTALK"),
                eq("DINGTALK:dm:manager284"), eq("[媒体] chart.png"), eq(true), eq(null), eq(null));
    }

    @Test
    void failedNativeMediaFallsBackToAccessLink() {
        DingTalkOutboundMediaSender mediaSender = mock(DingTalkOutboundMediaSender.class);
        when(mediaSender.send(any(), eq("chart.png"), eq("image/png"), any()))
                .thenReturn(DingTalkOutboundMediaSender.Result.fail("白名单拒绝"));
        port = new DingTalkReplyPort(messageLogService, (webhook, title, text) -> {
            sent.add(new Sent(webhook, title, text));
            return new DingTalkReplyPort.Result(true, null);
        }, mediaSender);

        boolean ok = port.pushMedia(handle(WEBHOOK), "chart.png", "image/png", 3,
                source("https://files/ACCESS1"));

        assertThat(ok).isTrue();
        assertThat(sent).singleElement().satisfies(
                s -> assertThat(s.text())
                        .isEqualTo("![chart.png](https://files/ACCESS1)\n\n[下载原图](https://files/ACCESS1)"));
    }

    @Test
    void fileProducedMediaIsSentAsDownloadLink() {
        boolean ok = port.pushMedia(handle(WEBHOOK), "report[1].pdf", "application/pdf", 10,
                source("https://files/ACCESS2"));

        assertThat(ok).isTrue();
        assertThat(sent).hasSize(1);
        assertThat(sent.get(0).text()).isEqualTo("[report\\[1\\].pdf](https://files/ACCESS2)");
    }

    @Test
    void mediaWithoutAccessUrlSendsNothing() {
        boolean ok = port.pushMedia(handle(WEBHOOK), "chart.png", "image/png", 3, source(null));

        assertThat(ok).isFalse();
        assertThat(sent).isEmpty();
        verify(messageLogService, never()).recordOutbound(any(), anyString(), any(), anyString(),
                anyBoolean(), any(), any());
    }

    @Test
    void mediaWithoutWebhookSendsNothing() {
        boolean ok = port.pushMedia(handle(null), "chart.png", "image/png", 3,
                source("https://files/ACCESS1"));

        assertThat(ok).isFalse();
        assertThat(sent).isEmpty();
    }

    @Test
    void proactiveTurnUsesOpenApiInsteadOfWebhook() {
        DingTalkOutboundMediaSender mediaSender = mock(DingTalkOutboundMediaSender.class);
        when(mediaSender.sendText(any(), any(), anyString()))
                .thenReturn(DingTalkOutboundMediaSender.Result.ok());
        port = new DingTalkReplyPort(messageLogService, (webhook, title, text) -> {
            sent.add(new Sent(webhook, title, text));
            return new DingTalkReplyPort.Result(true, null);
        }, mediaSender);

        boolean ok = port.push(groupHandle(null), null, "构建成功");

        assertThat(ok).isTrue();
        assertThat(sent).isEmpty();
        verify(messageLogService).recordOutbound(eq(CONNECTION_ID), eq("DINGTALK"),
                eq("DINGTALK:group:cidABC=="), eq("构建成功"), eq(true), eq(null), eq(null));
    }

    @Test
    void proactiveLongAnswerIsChunkedWithContinuationPrefix() {
        List<String> texts = new ArrayList<>();
        DingTalkOutboundMediaSender mediaSender = mock(DingTalkOutboundMediaSender.class);
        when(mediaSender.sendText(any(), any(), anyString())).thenAnswer(invocation -> {
            texts.add(invocation.getArgument(2));
            return DingTalkOutboundMediaSender.Result.ok();
        });
        port = new DingTalkReplyPort(messageLogService, (webhook, title, text) -> {
            sent.add(new Sent(webhook, title, text));
            return new DingTalkReplyPort.Result(true, null);
        }, mediaSender);
        StringBuilder longText = new StringBuilder();
        for (int i = 0; i < 600; i++) {
            longText.append("这是第").append(i).append("段很长的回答内容。");
        }

        boolean ok = port.push(groupHandle(null), null, longText.toString());

        assertThat(ok).isTrue();
        assertThat(texts.size()).isGreaterThan(1);
        for (int i = 0; i < texts.size(); i++) {
            String text = texts.get(i);
            assertThat(text.getBytes(StandardCharsets.UTF_8).length).isLessThanOrEqualTo(port.maxContentBytes());
            if (i > 0) {
                assertThat(text).startsWith("（续）");
            }
        }
    }

    @Test
    void proactiveOpenApiFailureIsRecordedNotSilent() {
        DingTalkOutboundMediaSender mediaSender = mock(DingTalkOutboundMediaSender.class);
        when(mediaSender.sendText(any(), any(), anyString()))
                .thenReturn(DingTalkOutboundMediaSender.Result.fail("机器人不在群内"));
        port = new DingTalkReplyPort(messageLogService, (webhook, title, text) -> {
            sent.add(new Sent(webhook, title, text));
            return new DingTalkReplyPort.Result(true, null);
        }, mediaSender);

        boolean ok = port.push(groupHandle(null), null, "结论");

        assertThat(ok).isFalse();
        verify(messageLogService).recordOutbound(eq(CONNECTION_ID), eq("DINGTALK"),
                eq("DINGTALK:group:cidABC=="), eq("结论"), eq(false), eq("机器人不在群内"), eq(null));
    }

    @Test
    void liveTurnStillUsesSessionWebhook() {
        DingTalkOutboundMediaSender mediaSender = mock(DingTalkOutboundMediaSender.class);
        port = new DingTalkReplyPort(messageLogService, (webhook, title, text) -> {
            sent.add(new Sent(webhook, title, text));
            return new DingTalkReplyPort.Result(true, null);
        }, mediaSender);

        boolean ok = port.push(handle(WEBHOOK), null, "回答");

        assertThat(ok).isTrue();
        assertThat(sent).singleElement().satisfies(s -> assertThat(s.text()).isEqualTo("回答"));
        verify(mediaSender, never()).sendText(any(), any(), anyString());
    }

    private static ReplyHandle groupHandle(String reqId) {
        return new ReplyHandle(CONNECTION_ID, "DINGTALK", "cidABC==", "group", reqId);
    }

    private static ChannelReplyPort.MediaSource source(String accessUrl) {
        return new ChannelReplyPort.MediaSource() {
            @Override
            public byte[] read() {
                return new byte[]{1, 2, 3};
            }

            @Override
            public String accessUrl() {
                return accessUrl;
            }
        };
    }

    private static ReplyHandle handle(String webhook) {
        return new ReplyHandle(CONNECTION_ID, "DINGTALK", "manager284", "dm", webhook);
    }

    private record Sent(String webhook, String title, String text) {
    }
}
