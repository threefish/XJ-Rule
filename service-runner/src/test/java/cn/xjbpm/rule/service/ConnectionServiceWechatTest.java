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

import cn.xjbpm.rule.channel.wechat.WeChatBotStatus;
import cn.xjbpm.rule.node.enums.TriggerMode;
import cn.xjbpm.rule.node.enums.TriggerStatus;
import cn.xjbpm.rule.repository.ConnectionRepository;
import cn.xjbpm.rule.repository.CredentialsRepository;
import cn.xjbpm.rule.repository.MessageRouteRepository;
import cn.xjbpm.rule.repository.entity.ConnectionEntity;
import cn.xjbpm.rule.repository.entity.CredentialsEntity;
import cn.xjbpm.rule.repository.enums.CredentialsType;
import cn.xjbpm.rule.vo.ConnectionVO;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 个人微信连接的保存校验与状态透出。
 * <p>
 * 守两条线：令牌只能待在加密凭据里；列表上的「未连接」必须能告诉用户是过期、退避还是从未启动。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
@ExtendWith(MockitoExtension.class)
class ConnectionServiceWechatTest {

    private static final Long CONNECTION_ID = 9L;
    private static final Long CREDENTIAL_ID = 7L;
    private static final String WECHAT_SUBSCRIPTION_KEY = "wechat:7";

    @Mock
    private ConnectionRepository connectionRepository;
    @Mock
    private MessageRouteRepository messageRouteRepository;
    @Mock
    private CredentialsRepository credentialsRepository;
    @Mock
    private ConnectionRuntimeService connectionRuntimeService;
    @Mock
    private ConnectionStateService connectionStateService;

    private ConnectionService service;

    @BeforeEach
    void setUp() {
        service = new ConnectionService(connectionRepository, messageRouteRepository,
                credentialsRepository, connectionRuntimeService, connectionStateService);
        TransactionSynchronizationManager.setActualTransactionActive(true);
    }

    @AfterEach
    void tearDown() {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.clearSynchronization();
        }
        TransactionSynchronizationManager.setActualTransactionActive(false);
    }

    @Test
    void aTokenWrittenIntoContentIsRejected() {
        assertThatThrownBy(() -> service.save(wechatVo("{\"botToken\":\"泄漏的令牌\"}")))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("密钥只能配置在凭据里");
        assertThatThrownBy(() -> service.save(wechatVo("{\"ilink_bot_id\":\"bot-1\"}")))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("密钥只能配置在凭据里");
        assertThatThrownBy(() -> service.save(wechatVo("{\"token\":\"t\"}")))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("密钥只能配置在凭据里");

        verify(credentialsRepository, never()).findById(any());
        verify(connectionRepository, never()).save(any());
    }

    @Test
    void aCredentialOfAnotherTypeCannotDriveAWeChatConnection() {
        useCredential(CredentialsType.wecom_aibot, "{\"botId\":\"a\",\"secret\":\"b\"}");

        assertThatThrownBy(() -> service.save(wechatVo("{}")))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("微信机器人");
        verify(connectionRepository, never()).save(any());
    }

    @Test
    void aCredentialWithoutTokenOrBaseUrlIsRejected() {
        useCredential(CredentialsType.wechat_bot, "{\"botToken\":\"t-1\"}");
        assertThatThrownBy(() -> service.save(wechatVo("{}")))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("接入地址");

        useCredential(CredentialsType.wechat_bot, "{\"baseUrl\":\"https://ilinkai.weixin.qq.com\"}");
        assertThatThrownBy(() -> service.save(wechatVo("{}")))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("机器人令牌");

        verify(connectionRepository, never()).save(any());
    }

    @Test
    void aNewWeChatConnectionIsSavedUnderTheScopedSubscriptionKey() {
        useCredential(CredentialsType.wechat_bot,
                "{\"botToken\":\"t-1\",\"baseUrl\":\"https://ilinkai.weixin.qq.com\"}");
        when(connectionRepository.findBySubscriptionKey(WECHAT_SUBSCRIPTION_KEY)).thenReturn(Optional.empty());
        when(connectionRepository.save(any(ConnectionEntity.class))).thenAnswer(this::assignId);

        service.save(wechatVo("{}"));

        ConnectionEntity saved = captureSaved();
        // 一个凭据一连接：订阅键只按凭据ID拼，与其他参数无关
        assertThat(saved.getSubscriptionKey()).isEqualTo(WECHAT_SUBSCRIPTION_KEY);
        assertThat(saved.getType()).isEqualTo(TriggerMode.WECHAT);
        assertThat(saved.getStatus()).isEqualTo(TriggerStatus.ENABLED);

        commit();
        verify(connectionRuntimeService).reconcile(CONNECTION_ID);
        verify(connectionRuntimeService, never()).disconnect(any());
    }

    @Test
    void deletingAConnectionClearsItsPersistedCursor() {
        when(connectionRepository.findById(CONNECTION_ID))
                .thenReturn(Optional.of(existingConnection(TriggerStatus.ENABLED)));
        when(messageRouteRepository.countByConnectionId(CONNECTION_ID)).thenReturn(0L);

        service.deleteById(CONNECTION_ID);

        // 游标属于连接本身，连接删了却留着会污染同ID复用的新连接
        verify(connectionStateService).deleteByConnectionId(CONNECTION_ID);
        verify(connectionRepository).deleteById(CONNECTION_ID);
    }

    @Test
    void aDisabledWeChatConnectionIsReportedAsDisabledWithoutAskingTheRuntime() {
        when(connectionRepository.findById(CONNECTION_ID))
                .thenReturn(Optional.of(existingConnection(TriggerStatus.DISABLED)));

        ConnectionVO vo = service.findById(CONNECTION_ID);

        assertThat(vo.isConnected()).isFalse();
        assertThat(vo.getReason()).isEqualTo(WeChatBotStatus.Reason.DISABLED.name());
        verify(connectionRuntimeService, never()).weChatBotStatus(any());
    }

    @Test
    void anExpiredLoginIsExposedInsteadOfABareBoolean() {
        when(connectionRepository.findById(CONNECTION_ID))
                .thenReturn(Optional.of(existingConnection(TriggerStatus.ENABLED)));
        when(connectionRuntimeService.weChatBotStatus(CONNECTION_ID))
                .thenReturn(WeChatBotStatus.loginExpired("登录态已失效，请重新扫码"));

        ConnectionVO vo = service.findById(CONNECTION_ID);

        assertThat(vo.isConnected()).isFalse();
        assertThat(vo.getReason()).isEqualTo("LOGIN_EXPIRED");
        assertThat(vo.getDetail()).contains("重新扫码");
        verify(connectionRuntimeService, never()).isConnected(any());
    }

    @Test
    void anOnlineWeChatRuntimeCountsAsConnected() {
        when(connectionRepository.findById(CONNECTION_ID))
                .thenReturn(Optional.of(existingConnection(TriggerStatus.ENABLED)));
        when(connectionRuntimeService.weChatBotStatus(CONNECTION_ID)).thenReturn(WeChatBotStatus.online());

        ConnectionVO vo = service.findById(CONNECTION_ID);

        assertThat(vo.isConnected()).isTrue();
        assertThat(vo.getReason()).isEqualTo("ONLINE");
    }

    @Test
    void aMissingRuntimeSlotIsReportedAsNotStarted() {
        when(connectionRepository.findById(CONNECTION_ID))
                .thenReturn(Optional.of(existingConnection(TriggerStatus.ENABLED)));

        ConnectionVO vo = service.findById(CONNECTION_ID);

        assertThat(vo.isConnected()).isFalse();
        assertThat(vo.getReason()).isEqualTo("NOT_STARTED");
    }

    private ConnectionVO wechatVo(String content) {
        ConnectionVO vo = new ConnectionVO();
        vo.setName("个人微信");
        vo.setType(TriggerMode.WECHAT);
        vo.setCredentialId(CREDENTIAL_ID);
        vo.setContent(content);
        return vo;
    }

    private ConnectionEntity existingConnection(TriggerStatus status) {
        ConnectionEntity entity = new ConnectionEntity();
        entity.setId(CONNECTION_ID);
        entity.setName("个人微信");
        entity.setType(TriggerMode.WECHAT);
        entity.setCredentialId(CREDENTIAL_ID);
        entity.setSubscriptionKey(WECHAT_SUBSCRIPTION_KEY);
        entity.setContent("{}");
        entity.setStatus(status);
        return entity;
    }

    private void useCredential(CredentialsType type, String authData) {
        CredentialsEntity credential = new CredentialsEntity();
        credential.setId(CREDENTIAL_ID);
        credential.setName("微信机器人凭据");
        credential.setType(type);
        credential.setAuthData(authData);
        when(credentialsRepository.findById(CREDENTIAL_ID)).thenReturn(Optional.of(credential));
    }

    private ConnectionEntity assignId(org.mockito.invocation.InvocationOnMock invocation) {
        ConnectionEntity entity = invocation.getArgument(0);
        entity.setId(CONNECTION_ID);
        return entity;
    }

    private ConnectionEntity captureSaved() {
        ArgumentCaptor<ConnectionEntity> captor = ArgumentCaptor.forClass(ConnectionEntity.class);
        verify(connectionRepository).save(captor.capture());
        return captor.getValue();
    }

    private void commit() {
        for (TransactionSynchronization synchronization : TransactionSynchronizationManager.getSynchronizations()) {
            synchronization.afterCommit();
        }
    }
}