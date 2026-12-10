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

package cn.xjbpm.rule.service;

import cn.xjbpm.rule.channel.wechat.WeChatILinkApi;
import cn.xjbpm.rule.node.enums.TriggerStatus;
import cn.xjbpm.rule.properties.WeChatProperties;
import cn.xjbpm.rule.repository.ConnectionRepository;
import cn.xjbpm.rule.repository.CredentialsRepository;
import cn.xjbpm.rule.repository.entity.ConnectionEntity;
import cn.xjbpm.rule.repository.entity.CredentialsEntity;
import cn.xjbpm.rule.repository.enums.CredentialsType;
import cn.xjbpm.rule.vo.CredentialsVO;
import cn.xjbpm.rule.vo.WeChatLoginVO;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.nullable;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 扫码登录状态机：上游状态与本地状态一一对应，凭据只落库、不外发。
 * <p>
 * 上游全部用桩替代，用例只证明本地状态机与凭据处理自洽，不代表腾讯线上握手已通过。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
@ExtendWith(MockitoExtension.class)
class WeChatLoginServiceTest {

    private static final String BASE_URL = "https://ilinkai.weixin.qq.com";
    private static final Long CONNECTION_ID = 9L;
    private static final Long CREDENTIAL_ID = 7L;

    @Mock
    private WeChatILinkApi iLinkApi;
    @Mock
    private CredentialsRepository credentialsRepository;
    @Mock
    private CredentialsService credentialsService;
    @Mock
    private ConnectionRepository connectionRepository;
    @Mock
    private ConnectionRuntimeService connectionRuntimeService;

    private WeChatProperties properties;
    private WeChatLoginService service;

    @BeforeEach
    void setUp() {
        properties = new WeChatProperties();
        service = new WeChatLoginService(properties, iLinkApi, credentialsRepository, credentialsService,
                connectionRepository, connectionRuntimeService);
        when(iLinkApi.normalizeBaseUrl(nullable(String.class))).thenReturn(BASE_URL);
    }

    @Test
    void startReturnsOnlyTheQrEncodableContent() throws Exception {
        when(iLinkApi.fetchQrCode(eq(BASE_URL), anyList()))
                .thenReturn(new WeChatILinkApi.QrCode("q1", "https://qr.example/1"));

        WeChatLoginVO.Session session = service.start(null);

        assertThat(session.getLoginId()).isNotBlank();
        assertThat(session.getStatus()).isEqualTo(WeChatLoginVO.Status.WAITING);
        assertThat(session.getQrContent()).isEqualTo("https://qr.example/1");
        assertThat(session.getRefreshRemaining()).isEqualTo(properties.getMaxQrRefreshCount());
        assertThat(session.getCredentialId()).isNull();
    }

    @Test
    void scanedMovesToScanned() throws Exception {
        WeChatLoginVO.Session started = startSession(null);
        when(iLinkApi.pollQrStatus(anyString(), anyString(), nullable(String.class)))
                .thenReturn(new WeChatILinkApi.QrStatus("scaned", null, null, null, null, null));

        WeChatLoginVO.Session status = service.status(started.getLoginId(), null);

        assertThat(status.getStatus()).isEqualTo(WeChatLoginVO.Status.SCANNED);
        assertThat(status.getMessage()).isNull();
    }

    @Test
    void aRejectedVerifyCodeIsNotRetriedOnTheNextPoll() throws Exception {
        WeChatLoginVO.Session started = startSession(null);
        when(iLinkApi.pollQrStatus(anyString(), anyString(), nullable(String.class)))
                .thenReturn(new WeChatILinkApi.QrStatus("need_verifycode", null, null, null, null, null));

        WeChatLoginVO.Session first = service.status(started.getLoginId(), null);
        WeChatLoginVO.Session rejected = service.status(started.getLoginId(), "1234");
        service.status(started.getLoginId(), null);

        assertThat(first.getStatus()).isEqualTo(WeChatLoginVO.Status.NEED_VERIFY_CODE);
        assertThat(first.getMessage()).contains("请输入");
        assertThat(rejected.getMessage()).contains("验证码不正确");

        ArgumentCaptor<String> codes = ArgumentCaptor.forClass(String.class);
        verify(iLinkApi, times(3)).pollQrStatus(eq(BASE_URL), eq("q1"), codes.capture());
        // 输错一次就清掉，否则每 2 秒重试一次会把「输错」放大成「错误次数过多」
        assertThat(codes.getAllValues()).containsExactly(null, "1234", null);
    }

    @Test
    void aMalformedVerifyCodeIsRejectedBeforeCallingUpstream() throws Exception {
        WeChatLoginVO.Session started = startSession(null);

        assertThatThrownBy(() -> service.status(started.getLoginId(), "12"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("4-8 位数字");
        verify(iLinkApi, never()).pollQrStatus(anyString(), anyString(), anyString());
    }

    @Test
    void anExpiredQrIsRefreshedThreeTimesThenTheSessionExpires() throws Exception {
        when(iLinkApi.fetchQrCode(eq(BASE_URL), anyList())).thenReturn(
                new WeChatILinkApi.QrCode("q1", "qr-1"),
                new WeChatILinkApi.QrCode("q2", "qr-2"),
                new WeChatILinkApi.QrCode("q3", "qr-3"),
                new WeChatILinkApi.QrCode("q4", "qr-4"));
        when(iLinkApi.pollQrStatus(anyString(), anyString(), nullable(String.class)))
                .thenReturn(new WeChatILinkApi.QrStatus("expired", null, null, null, null, null));
        WeChatLoginVO.Session started = service.start(null);

        WeChatLoginVO.Session first = service.status(started.getLoginId(), null);
        WeChatLoginVO.Session second = service.status(started.getLoginId(), null);
        WeChatLoginVO.Session third = service.status(started.getLoginId(), null);
        WeChatLoginVO.Session fourth = service.status(started.getLoginId(), null);

        assertThat(first.getStatus()).isEqualTo(WeChatLoginVO.Status.WAITING);
        assertThat(first.getQrContent()).isEqualTo("qr-2");
        assertThat(first.getRefreshRemaining()).isEqualTo(2);
        assertThat(second.getQrContent()).isEqualTo("qr-3");
        assertThat(second.getRefreshRemaining()).isEqualTo(1);
        assertThat(third.getQrContent()).isEqualTo("qr-4");
        assertThat(third.getRefreshRemaining()).isZero();
        assertThat(fourth.getStatus()).isEqualTo(WeChatLoginVO.Status.EXPIRED);
        assertThat(fourth.getQrContent()).isNull();
        assertThat(fourth.getMessage()).contains("过期");
        verify(iLinkApi, times(properties.getMaxQrRefreshCount() + 1)).fetchQrCode(eq(BASE_URL), anyList());
    }

    @Test
    void confirmedPersistsTheCredentialAndReturnsOnlyItsIdentity() throws Exception {
        WeChatLoginVO.Session started = startSession(null);
        when(iLinkApi.pollQrStatus(anyString(), anyString(), nullable(String.class)))
                .thenReturn(confirmed("bot-token-1", "bot-1", "wx_owner"));
        when(credentialsRepository.findByType(CredentialsType.wechat_bot)).thenReturn(List.of());
        when(credentialsService.save(any(CredentialsVO.Save.class))).thenReturn(99L);

        WeChatLoginVO.Session status = service.status(started.getLoginId(), null);

        assertThat(status.getStatus()).isEqualTo(WeChatLoginVO.Status.CONFIRMED);
        assertThat(status.getCredentialId()).isEqualTo(99L);
        assertThat(status.getCredentialName()).startsWith("微信机器人-");
        assertThat(status.getQrContent()).isNull();

        ArgumentCaptor<CredentialsVO.Save> captor = ArgumentCaptor.forClass(CredentialsVO.Save.class);
        verify(credentialsService).save(captor.capture());
        CredentialsVO.Save save = captor.getValue();
        assertThat(save.getType()).isEqualTo(CredentialsType.wechat_bot);
        assertThat(save.getName()).startsWith("微信机器人-");
        assertThat(save.getAuthData()).contains("bot-token-1", "bot-1", "wx_owner", BASE_URL);
        // 没有已保存的连接就没有可重启的消费者
        verify(connectionRuntimeService, never()).restart(any());
    }

    @Test
    void confirmedReusesTheCredentialOfTheSameBot() throws Exception {
        WeChatLoginVO.Session started = startSession(null);
        when(iLinkApi.pollQrStatus(anyString(), anyString(), nullable(String.class)))
                .thenReturn(confirmed("bot-token-2", "bot-1", "wx_owner"));
        CredentialsEntity existing = new CredentialsEntity();
        existing.setId(CREDENTIAL_ID);
        existing.setName("微信机器人-旧");
        existing.setType(CredentialsType.wechat_bot);
        existing.setAuthData("{\"ilinkBotId\":\"bot-1\"}");
        when(credentialsRepository.findByType(CredentialsType.wechat_bot)).thenReturn(List.of(existing));
        when(credentialsService.save(any(CredentialsVO.Save.class))).thenReturn(CREDENTIAL_ID);

        WeChatLoginVO.Session status = service.status(started.getLoginId(), null);

        assertThat(status.getCredentialName()).isEqualTo("微信机器人-旧");
        ArgumentCaptor<CredentialsVO.Save> captor = ArgumentCaptor.forClass(CredentialsVO.Save.class);
        verify(credentialsService).save(captor.capture());
        assertThat(captor.getValue().getId()).isEqualTo(CREDENTIAL_ID);
    }

    @Test
    void aConfirmedLoginRestartsTheSavedConnection() throws Exception {
        when(connectionRepository.findById(CONNECTION_ID))
                .thenReturn(Optional.of(enabledConnection()));
        WeChatLoginVO.Session started = startSession(CONNECTION_ID);
        when(iLinkApi.pollQrStatus(anyString(), anyString(), nullable(String.class)))
                .thenReturn(confirmed("bot-token-1", "bot-1", "wx_owner"));
        when(credentialsRepository.findByType(CredentialsType.wechat_bot)).thenReturn(List.of());
        when(credentialsService.save(any(CredentialsVO.Save.class))).thenReturn(99L);

        service.status(started.getLoginId(), null);

        // 重新扫码换的是 token，旧客户端必须重建，否则会继续用失效令牌轮询
        verify(connectionRuntimeService).restart(CONNECTION_ID);
    }

    @Test
    void confirmedWithoutRobotCredentialsExpiresTheSession() throws Exception {
        WeChatLoginVO.Session started = startSession(null);
        when(iLinkApi.pollQrStatus(anyString(), anyString(), nullable(String.class)))
                .thenReturn(confirmed("bot-token-1", null, "wx_owner"));

        WeChatLoginVO.Session status = service.status(started.getLoginId(), null);

        assertThat(status.getStatus()).isEqualTo(WeChatLoginVO.Status.EXPIRED);
        assertThat(status.getMessage()).contains("缺少机器人凭据");
        verify(credentialsService, never()).save(any());
    }

    @Test
    void bindedRedirectWithoutALocalCredentialExplainsTheOtherInstance() throws Exception {
        WeChatLoginVO.Session started = startSession(null);
        when(iLinkApi.pollQrStatus(anyString(), anyString(), nullable(String.class)))
                .thenReturn(new WeChatILinkApi.QrStatus("binded_redirect", null, null, null, null, null));

        WeChatLoginVO.Session status = service.status(started.getLoginId(), null);

        assertThat(status.getStatus()).isEqualTo(WeChatLoginVO.Status.ALREADY_BOUND);
        assertThat(status.getMessage()).contains("其他实例");
        assertThat(status.getCredentialId()).isNull();
    }

    @Test
    void bindedRedirectReusesTheLocalCredentialWhenRescanning() throws Exception {
        when(connectionRepository.findById(CONNECTION_ID))
                .thenReturn(Optional.of(enabledConnection()));
        when(credentialsRepository.findById(CREDENTIAL_ID)).thenReturn(Optional.of(credentialEntity()));
        WeChatLoginVO.Session started = startSession(CONNECTION_ID);
        when(iLinkApi.pollQrStatus(anyString(), anyString(), nullable(String.class)))
                .thenReturn(new WeChatILinkApi.QrStatus("binded_redirect", null, null, null, null, null));

        WeChatLoginVO.Session status = service.status(started.getLoginId(), null);

        assertThat(status.getStatus()).isEqualTo(WeChatLoginVO.Status.ALREADY_BOUND);
        assertThat(status.getCredentialId()).isEqualTo(CREDENTIAL_ID);
        assertThat(status.getCredentialName()).isEqualTo("微信机器人-已有");
        assertThat(status.getMessage()).contains("无需重复扫码");
        // 重新扫码时带上本地令牌，服务端才可能为同一机器人续签
        ArgumentCaptor<List<String>> tokens = ArgumentCaptor.forClass(List.class);
        verify(iLinkApi).fetchQrCode(eq(BASE_URL), tokens.capture());
        assertThat(tokens.getValue()).containsExactly("old-token");
    }

    @Test
    void aRedirectNodeMustPassTheEgressPolicy() throws Exception {
        WeChatLoginVO.Session started = startSession(null);
        when(iLinkApi.pollQrStatus(anyString(), anyString(), nullable(String.class)))
                .thenReturn(new WeChatILinkApi.QrStatus("scaned_but_redirect", null, null, null, null,
                        "evil.example.com"));
        when(iLinkApi.normalizeBaseUrl("https://evil.example.com"))
                .thenThrow(new SecurityException("目标主机不在出站白名单内: evil.example.com"));

        WeChatLoginVO.Session status = service.status(started.getLoginId(), null);

        assertThat(status.getStatus()).isEqualTo(WeChatLoginVO.Status.SCANNED);
        assertThat(status.getMessage()).contains("出站校验");
    }

    @Test
    void anUnknownUpstreamStatusIsVisibleInsteadOfSilentlyWaiting() throws Exception {
        WeChatLoginVO.Session started = startSession(null);
        when(iLinkApi.pollQrStatus(anyString(), anyString(), nullable(String.class)))
                .thenReturn(new WeChatILinkApi.QrStatus("mystery", null, null, null, null, null));

        WeChatLoginVO.Session status = service.status(started.getLoginId(), null);

        assertThat(status.getStatus()).isEqualTo(WeChatLoginVO.Status.WAITING);
        assertThat(status.getMessage()).contains("未知扫码状态");
    }

    @Test
    void cancelMakesTheSessionUnusable() throws Exception {
        WeChatLoginVO.Session started = startSession(null);

        service.cancel(started.getLoginId());

        assertThatThrownBy(() -> service.status(started.getLoginId(), null))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("已失效");
    }

    private WeChatLoginVO.Session startSession(Long connectionId) throws Exception {
        when(iLinkApi.fetchQrCode(eq(BASE_URL), anyList()))
                .thenReturn(new WeChatILinkApi.QrCode("q1", "qr-1"));
        return service.start(connectionId);
    }

    private static WeChatILinkApi.QrStatus confirmed(String token, String botId, String userId) {
        return new WeChatILinkApi.QrStatus("confirmed", token, botId, userId, BASE_URL, null);
    }

    private ConnectionEntity enabledConnection() {
        ConnectionEntity entity = new ConnectionEntity();
        entity.setId(CONNECTION_ID);
        entity.setName("个人微信");
        entity.setStatus(TriggerStatus.ENABLED);
        entity.setCredentialId(CREDENTIAL_ID);
        return entity;
    }

    private CredentialsEntity credentialEntity() {
        CredentialsEntity entity = new CredentialsEntity();
        entity.setId(CREDENTIAL_ID);
        entity.setName("微信机器人-已有");
        entity.setType(CredentialsType.wechat_bot);
        entity.setAuthData("{\"botToken\":\"old-token\",\"ilinkBotId\":\"bot-1\"}");
        return entity;
    }
}