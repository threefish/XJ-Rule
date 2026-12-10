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

import cn.xjbpm.rule.channel.wecom.WeComAiBotStatus;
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
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 企微智能机器人连接的保存校验。
 * <p>
 * 这里守的是两条会真出事的线：密钥一旦落进 {@code content}（明文 LONGTEXT，还会随列表返回前端），
 * {@code auth_data} 的加密与掩码就全部作废；更新已存在的连接时不先断开，旧客户端会一直用旧密钥跑。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
@ExtendWith(MockitoExtension.class)
class ConnectionServiceWecomTest {

    private static final Long CONNECTION_ID = 9L;
    private static final Long CREDENTIAL_ID = 7L;
    private static final String AIBOT_SUBSCRIPTION_KEY = "wecom-aibot:7";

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
        // 保存成功后要提交事务才会触发运行时动作，这里手工撑起一个「活跃事务」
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
    void aSecretWrittenIntoSubscriptionParametersIsRejected() {
        // 内容检查与凭据无关：先挡下密钥，再谈凭据对不对
        assertThatThrownBy(() -> service.save(wecomVo("{\"topic\":\"t\",\"secret\":\"泄漏的密钥\"}")))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("密钥只能配置在凭据里");
        assertThatThrownBy(() -> service.save(wecomVo("{\"BotID\":\"bot-1\"}")))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("密钥只能配置在凭据里");

        verify(credentialsRepository, never()).findById(any());
        verify(connectionRepository, never()).save(any());
    }

    @Test
    void aCredentialOfAnotherTypeCannotDriveAnAiBotConnection() {
        useCredential(CredentialsType.dingtalk, "{\"clientId\":\"a\",\"clientSecret\":\"b\"}");

        assertThatThrownBy(() -> service.save(wecomVo("{}")))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("企业微信智能机器人");
        verify(connectionRepository, never()).save(any());
    }

    @Test
    void aCredentialMissingBotIdOrSecretIsRejected() {
        useCredential(CredentialsType.wecom_aibot, "{\"botId\":\"bot-1\"}");
        assertThatThrownBy(() -> service.save(wecomVo("{}")))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("长连接专用密钥");

        useCredential(CredentialsType.wecom_aibot, "{\"secret\":\"s-1\"}");
        assertThatThrownBy(() -> service.save(wecomVo("{}")))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("BotID");

        verify(connectionRepository, never()).save(any());
    }

    @Test
    void aNewAiBotConnectionIsSavedUnderTheScopedSubscriptionKey() {
        useCredential(CredentialsType.wecom_aibot, "{\"botId\":\"bot-1\",\"secret\":\"s-1\"}");
        when(connectionRepository.findBySubscriptionKey(AIBOT_SUBSCRIPTION_KEY)).thenReturn(Optional.empty());
        when(connectionRepository.save(any(ConnectionEntity.class))).thenAnswer(this::assignId);

        service.save(wecomVo("{}"));

        ConnectionEntity saved = captureSaved();
        assertThat(saved.getSubscriptionKey()).isEqualTo(AIBOT_SUBSCRIPTION_KEY);
        assertThat(saved.getType()).isEqualTo(TriggerMode.WECOM_AIBOT);
        assertThat(saved.getStatus()).isEqualTo(TriggerStatus.ENABLED);

        // 新建没有旧客户端要收拾，只做 reconcile
        commit();
        verify(connectionRuntimeService).reconcile(CONNECTION_ID);
        verify(connectionRuntimeService, never()).disconnect(any());
    }

    @Test
    void anUpdatedConnectionIsDisconnectedBeforeItIsReconciled() {
        // §6 的缺陷回归：reconcile 见到 map 里已有连接就早退，不先断开则改过的凭据永远不生效
        useCredential(CredentialsType.wecom_aibot, "{\"botId\":\"bot-1\",\"secret\":\"s-1\"}");
        when(connectionRepository.findById(CONNECTION_ID))
                .thenReturn(Optional.of(existingConnection(TriggerStatus.ENABLED)));
        when(connectionRepository.existsBySubscriptionKeyAndIdNot(AIBOT_SUBSCRIPTION_KEY, CONNECTION_ID))
                .thenReturn(false);
        when(connectionRepository.save(any(ConnectionEntity.class))).thenAnswer(this::assignId);

        ConnectionVO vo = wecomVo("{}");
        vo.setId(CONNECTION_ID);
        service.save(vo);

        // 事务还没提交就不能碰运行时
        verify(connectionRuntimeService, never()).reconcile(any());
        commit();

        InOrder order = inOrder(connectionRuntimeService);
        order.verify(connectionRuntimeService).disconnect(CONNECTION_ID);
        order.verify(connectionRuntimeService).reconcile(CONNECTION_ID);
    }

    @Test
    void aShortLivedTriggerTypeCannotBecomeAConnection() {
        ConnectionVO vo = wecomVo("{}");
        vo.setType(TriggerMode.SCHEDULED);

        assertThatThrownBy(() -> service.save(vo))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("仅支持长连接类型");

        // 类型门在取凭据之前就拦下了
        verify(credentialsRepository, never()).findById(any());
    }

    @Test
    void aDisabledAiBotConnectionIsReportedAsDisabledWithoutAskingTheRuntime() {
        when(connectionRepository.findById(CONNECTION_ID))
                .thenReturn(Optional.of(existingConnection(TriggerStatus.DISABLED)));

        ConnectionVO vo = service.findById(CONNECTION_ID);

        assertThat(vo.isConnected()).isFalse();
        assertThat(vo.getReason()).isEqualTo(WeComAiBotStatus.Reason.DISABLED.name());
        verify(connectionRuntimeService, never()).wecomAiBotStatus(any());
    }

    @Test
    void theRuntimeReasonIsExposedInsteadOfABareBoolean() {
        when(connectionRepository.findById(CONNECTION_ID))
                .thenReturn(Optional.of(existingConnection(TriggerStatus.ENABLED)));
        when(connectionRuntimeService.wecomAiBotStatus(CONNECTION_ID))
                .thenReturn(new WeComAiBotStatus(WeComAiBotStatus.Reason.RECONNECTING, "5 秒后重连", 0L));

        ConnectionVO vo = service.findById(CONNECTION_ID);

        // 退避期槽位还在，但用户看到的不再是一个无法解释的「未连接」
        assertThat(vo.isConnected()).isFalse();
        assertThat(vo.getReason()).isEqualTo("RECONNECTING");
        assertThat(vo.getDetail()).isEqualTo("5 秒后重连");
        verify(connectionRuntimeService, never()).isConnected(any());
    }

    @Test
    void onlyAnOnlineRuntimeStatusCountsAsConnected() {
        when(connectionRepository.findById(CONNECTION_ID))
                .thenReturn(Optional.of(existingConnection(TriggerStatus.ENABLED)));
        when(connectionRuntimeService.wecomAiBotStatus(CONNECTION_ID))
                .thenReturn(WeComAiBotStatus.online());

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

    @Test
    void otherChannelsKeepTheOriginalBooleanSemantics() {
        ConnectionEntity entity = existingConnection(TriggerStatus.ENABLED);
        entity.setType(TriggerMode.KAFKA);
        when(connectionRepository.findById(CONNECTION_ID)).thenReturn(Optional.of(entity));
        when(connectionRuntimeService.isConnected(CONNECTION_ID)).thenReturn(true);

        ConnectionVO vo = service.findById(CONNECTION_ID);

        assertThat(vo.isConnected()).isTrue();
        assertThat(vo.getReason()).isNull();
        verify(connectionRuntimeService, never()).wecomAiBotStatus(any());
    }

    private ConnectionVO wecomVo(String content) {
        ConnectionVO vo = new ConnectionVO();
        vo.setName("企微机器人");
        vo.setType(TriggerMode.WECOM_AIBOT);
        vo.setCredentialId(CREDENTIAL_ID);
        vo.setContent(content);
        return vo;
    }

    private ConnectionEntity existingConnection(TriggerStatus status) {
        ConnectionEntity entity = new ConnectionEntity();
        entity.setId(CONNECTION_ID);
        entity.setName("企微机器人");
        entity.setType(TriggerMode.WECOM_AIBOT);
        entity.setCredentialId(CREDENTIAL_ID);
        entity.setSubscriptionKey(AIBOT_SUBSCRIPTION_KEY);
        entity.setContent("{}");
        entity.setStatus(status);
        return entity;
    }

    private void useCredential(CredentialsType type, String authData) {
        CredentialsEntity credential = new CredentialsEntity();
        credential.setId(CREDENTIAL_ID);
        credential.setName("企微机器人凭据");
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

    /**
     * 触发已注册的事务后置操作，等价于事务提交成功。
     */
    private void commit() {
        for (TransactionSynchronization synchronization : TransactionSynchronizationManager.getSynchronizations()) {
            synchronization.afterCommit();
        }
    }
}
