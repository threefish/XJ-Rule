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

import cn.xjbpm.rule.channel.ReplyHandle;
import cn.xjbpm.rule.common.utils.JsonUtils;
import cn.xjbpm.rule.common.utils.http.HttpCallResult;
import cn.xjbpm.rule.custom.CredentialsManager;
import cn.xjbpm.rule.engine.runtime.model.credentials.DingtalkCredential;
import cn.xjbpm.rule.repository.ConnectionRepository;
import cn.xjbpm.rule.repository.entity.ConnectionEntity;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 钉钉产物发送：mediaId 上传后按会话形态选择单聊/群聊接口
 *
 * @author 黄川 huchuc@vip.qq.com
 */
class DingTalkOutboundMediaSenderTest {

    private DingTalkMediaResolver tokenResolver;
    private ConnectionRepository connectionRepository;
    private CredentialsManager credentialsManager;
    private List<UploadCall> uploads;
    private List<SendCall> sends;
    private DingTalkOutboundMediaSender sender;

    @BeforeEach
    void setUp() {
        tokenResolver = mock(DingTalkMediaResolver.class);
        when(tokenResolver.accessToken("client-id", "client-secret")).thenReturn("ACCESS_TOKEN");

        ConnectionEntity connection = new ConnectionEntity();
        connection.setId(1L);
        connection.setCredentialId(2L);
        ConnectionRepository connectionRepository = mock(ConnectionRepository.class);
        this.connectionRepository = connectionRepository;
        when(connectionRepository.findById(1L)).thenReturn(Optional.of(connection));

        DingtalkCredential credential = new DingtalkCredential();
        credential.setClientId("client-id");
        credential.setClientSecret("client-secret");
        credentialsManager = mock(CredentialsManager.class);
        when(credentialsManager.getDingtalkCredential("2")).thenReturn(credential);

        uploads = new ArrayList<>();
        sends = new ArrayList<>();
        sender = new DingTalkOutboundMediaSender(tokenResolver, connectionRepository, credentialsManager,
                (token, image, fileName, data) -> {
                    uploads.add(new UploadCall(token, image, fileName));
                    return "MEDIA_ID";
                },
                (token, url, body) -> {
                    sends.add(new SendCall(token, url, body));
                    return DingTalkOutboundMediaSender.Result.ok();
                });
    }

    @Test
    void dmImageUsesBatchSendAndPhotoUrlMediaId() {
        DingTalkOutboundMediaSender.Result result = sender.send(
                handle("manager284", "dm"), "chart.png", "image/png", new byte[]{1});

        assertThat(result.success()).isTrue();
        assertThat(uploads).singleElement().satisfies(call -> {
            assertThat(call.image()).isTrue();
            assertThat(call.fileName()).isEqualTo("chart.png");
        });
        assertThat(sends).singleElement().satisfies(call -> {
            assertThat(call.url()).isEqualTo(DingTalkOutboundMediaSender.DM_SEND_URL);
            Map<?, ?> body = JsonUtils.json2Obj(call.body(), Map.class);
            assertThat(body.get("robotCode")).isEqualTo("client-id");
            assertThat(body.get("userIds")).isEqualTo(List.of("manager284"));
            assertThat(body.get("msgKey")).isEqualTo("sampleImageMsg");
            Map<?, ?> param = JsonUtils.json2Obj(String.valueOf(body.get("msgParam")), Map.class);
            assertThat(param.get("photoURL")).isEqualTo("MEDIA_ID");
        });
    }

    @Test
    void groupFileUsesGroupSendWithOpenConversationId() {
        DingTalkOutboundMediaSender.Result result = sender.send(
                handle("cidABC==", "group"), "报表.xlsx", "application/vnd.ms-excel", new byte[]{1});

        assertThat(result.success()).isTrue();
        assertThat(uploads).singleElement().satisfies(call -> assertThat(call.image()).isFalse());
        assertThat(sends).singleElement().satisfies(call -> {
            assertThat(call.url()).isEqualTo(DingTalkOutboundMediaSender.GROUP_SEND_URL);
            Map<?, ?> body = JsonUtils.json2Obj(call.body(), Map.class);
            assertThat(body.get("openConversationId")).isEqualTo("cidABC==");
            assertThat(body.containsKey("userIds")).isFalse();
            assertThat(body.get("msgKey")).isEqualTo("sampleFile");
            Map<?, ?> param = JsonUtils.json2Obj(String.valueOf(body.get("msgParam")), Map.class);
            assertThat(param.get("mediaId")).isEqualTo("MEDIA_ID");
            assertThat(param.get("fileName")).isEqualTo("报表.xlsx");
            assertThat(param.get("fileType")).isEqualTo("xlsx");
        });
    }

    @Test
    void missingCredentialFailsWithoutTouchingNetwork() {
        when(credentialsManager.getDingtalkCredential("2")).thenReturn(null);

        DingTalkOutboundMediaSender.Result result = sender.send(
                handle("manager284", "dm"), "chart.png", "image/png", new byte[]{1});

        assertThat(result.success()).isFalse();
        assertThat(result.error()).contains("凭据");
        assertThat(uploads).isEmpty();
        assertThat(sends).isEmpty();
        verify(tokenResolver, never()).accessToken(anyString(), anyString());
    }

    @Test
    void uploadFailureIsReportedWithoutSending() {
        sender = new DingTalkOutboundMediaSender(tokenResolver, connectionRepository,
                credentialsManager,
                (token, image, fileName, data) -> {
                    throw new IllegalStateException("白名单拒绝");
                },
                (token, url, body) -> {
                    sends.add(new SendCall(token, url, body));
                    return DingTalkOutboundMediaSender.Result.ok();
                });

        DingTalkOutboundMediaSender.Result result = sender.send(
                handle("manager284", "dm"), "chart.png", "image/png", new byte[]{1});

        assertThat(result.success()).isFalse();
        assertThat(result.error()).contains("白名单");
        assertThat(sends).isEmpty();
    }

    @Test
    void groupTextUsesGroupSendWithSampleMarkdown() {
        DingTalkOutboundMediaSender.Result result = sender.sendText(
                handle("cidABC==", "group"), "构建完成", "canjiajiu-service #1676 SUCCESS");

        assertThat(result.success()).isTrue();
        assertThat(uploads).isEmpty();
        assertThat(sends).singleElement().satisfies(call -> {
            assertThat(call.url()).isEqualTo(DingTalkOutboundMediaSender.GROUP_SEND_URL);
            Map<?, ?> body = JsonUtils.json2Obj(call.body(), Map.class);
            assertThat(body.get("robotCode")).isEqualTo("client-id");
            assertThat(body.get("openConversationId")).isEqualTo("cidABC==");
            assertThat(body.containsKey("userIds")).isFalse();
            assertThat(body.get("msgKey")).isEqualTo("sampleMarkdown");
            Map<?, ?> param = JsonUtils.json2Obj(String.valueOf(body.get("msgParam")), Map.class);
            assertThat(param.keySet()).hasSize(2);
            assertThat(param.containsKey("title")).isTrue();
            assertThat(param.containsKey("text")).isTrue();
            assertThat(param.get("title")).isEqualTo("构建完成");
            assertThat(param.get("text")).isEqualTo("canjiajiu-service #1676 SUCCESS");
        });
    }

    @Test
    void dmTextUsesBatchSendWithUserIds() {
        DingTalkOutboundMediaSender.Result result = sender.sendText(
                handle("manager284", "dm"), null, "构建成功");

        assertThat(result.success()).isTrue();
        assertThat(sends).singleElement().satisfies(call -> {
            assertThat(call.url()).isEqualTo(DingTalkOutboundMediaSender.DM_SEND_URL);
            Map<?, ?> body = JsonUtils.json2Obj(call.body(), Map.class);
            assertThat(body.get("userIds")).isEqualTo(List.of("manager284"));
            assertThat(body.containsKey("openConversationId")).isFalse();
            Map<?, ?> param = JsonUtils.json2Obj(String.valueOf(body.get("msgParam")), Map.class);
            assertThat(param.get("title")).isEqualTo(DingTalkOutboundMediaSender.DEFAULT_MARKDOWN_TITLE);
            assertThat(param.get("text")).isEqualTo("构建成功");
        });
    }

    @Test
    void blankTextTitleFallsBackToDefault() {
        sender.sendText(handle("manager284", "dm"), "  ", "结论");

        assertThat(sends).singleElement().satisfies(call -> {
            Map<?, ?> body = JsonUtils.json2Obj(call.body(), Map.class);
            Map<?, ?> param = JsonUtils.json2Obj(String.valueOf(body.get("msgParam")), Map.class);
            assertThat(param.get("title")).isEqualTo(DingTalkOutboundMediaSender.DEFAULT_MARKDOWN_TITLE);
        });
    }

    @Test
    void textWithoutDurableAddressFailsBeforeNetwork() {
        DingTalkOutboundMediaSender.Result result = sender.sendText(
                new ReplyHandle(1L, "DINGTALK", null, "dm", null), null, "结论");

        assertThat(result.success()).isFalse();
        assertThat(result.error()).contains("寻址");
        assertThat(sends).isEmpty();
        verify(tokenResolver, never()).accessToken(anyString(), anyString());
    }

    @Test
    void textWithMissingCredentialFailsWithoutNetwork() {
        when(credentialsManager.getDingtalkCredential("2")).thenReturn(null);

        DingTalkOutboundMediaSender.Result result = sender.sendText(
                handle("manager284", "dm"), null, "结论");

        assertThat(result.success()).isFalse();
        assertThat(result.error()).contains("凭据");
        assertThat(sends).isEmpty();
        verify(tokenResolver, never()).accessToken(anyString(), anyString());
    }

    @Test
    void invalidStaffIdListIsTreatedAsFailure() {
        HttpCallResult response = new HttpCallResult(200,
                "{\"processQueryKey\":\"k\",\"invalidStaffIdList\":[\"manager284\"]}", Map.of());

        DingTalkOutboundMediaSender.Result result = DingTalkOutboundMediaSender.interpretSend(response);

        assertThat(result.success()).isFalse();
        assertThat(result.error()).contains("manager284");
    }

    @Test
    void httpErrorCarriesCodeAndMessage() {
        HttpCallResult response = new HttpCallResult(400,
                "{\"code\":\"invalidParameter.robotCode.invalid\",\"message\":\"机器人不存在\"}", Map.of());

        DingTalkOutboundMediaSender.Result result = DingTalkOutboundMediaSender.interpretSend(response);

        assertThat(result.success()).isFalse();
        assertThat(result.error())
                .contains("HTTP 400")
                .contains("invalidParameter.robotCode.invalid")
                .contains("机器人不存在");
    }

    @Test
    void fileTypeFallsBackWhenNameHasNoExtension() {
        assertThat(DingTalkOutboundMediaSender.fileType("report.pdf")).isEqualTo("pdf");
        assertThat(DingTalkOutboundMediaSender.fileType("REPORT.XLSX")).isEqualTo("xlsx");
        assertThat(DingTalkOutboundMediaSender.fileType("README")).isEqualTo("file");
        assertThat(DingTalkOutboundMediaSender.fileType(null)).isEqualTo("file");
    }

    private static ReplyHandle handle(String chatId, String chatType) {
        return new ReplyHandle(1L, "DINGTALK", chatId, chatType, "webhook");
    }

    private record UploadCall(String token, boolean image, String fileName) {
    }

    private record SendCall(String token, String url, String body) {
    }
}
