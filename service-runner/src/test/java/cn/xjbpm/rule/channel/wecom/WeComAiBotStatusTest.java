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

import cn.xjbpm.rule.properties.WeComAiBotProperties;
import cn.xjbpm.rule.security.EgressPolicy;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.doThrow;

/**
 * 连接状态迁移：列表上的「未连接」必须能说清是哪一种未连接。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
@ExtendWith(MockitoExtension.class)
class WeComAiBotStatusTest {

    private static final Long CONNECTION_ID = 9L;
    private static final String AIBOT_HOST = "openws.work.weixin.qq.com";

    @Mock
    private EgressPolicy egressPolicy;

    @Test
    void aFreshClientIsNotStartedUntilTheSubscriptionSucceeds() {
        WeComAiBotClient client = client();

        assertThat(client.status().reason()).isEqualTo(WeComAiBotStatus.Reason.NOT_STARTED);
        assertThat(client.status().connected()).isFalse();

        client.handleFrame(subscribeAck(0, null));

        assertThat(client.status().reason()).isEqualTo(WeComAiBotStatus.Reason.ONLINE);
        assertThat(client.status().connected()).isTrue();
    }

    @Test
    void aRejectedSubscriptionKeepsTheServerErrcode() {
        WeComAiBotClient client = client();

        client.handleFrame(subscribeAck(40125, "invalid secret"));

        assertThat(client.status().reason()).isEqualTo(WeComAiBotStatus.Reason.SUBSCRIBE_FAILED);
        assertThat(client.status().connected()).isFalse();
        assertThat(client.status().detail()).contains("40125", "invalid secret");
    }

    @Test
    void aKickedClientStaysKickedEvenThoughTheCleanupStopsIt() {
        WeComAiBotClient client = client();

        client.handleFrame("{\"cmd\":\"aibot_event_callback\",\"body\":{\"event\":{\"eventtype\":\"disconnected_event\"}}}");

        assertThat(client.isStopped()).isTrue();
        assertThat(client.status().reason()).isEqualTo(WeComAiBotStatus.Reason.KICKED);
        assertThat(client.status().detail()).contains("已停止重连");
    }

    @Test
    void anEgressRejectionOnReconnectIsNotDowngradedToAPlainStop() {
        doThrow(new SecurityException("目标主机不在出站白名单内: " + AIBOT_HOST))
                .when(egressPolicy).checkHost(AIBOT_HOST);
        WeComAiBotClient client = client();

        client.reconnect();

        assertThat(client.isStopped()).isTrue();
        assertThat(client.status().reason()).isEqualTo(WeComAiBotStatus.Reason.EGRESS_DENIED);
        assertThat(client.status().detail()).contains("出站白名单");
    }

    @Test
    void aScheduledReconnectCarriesTheCauseAndCountdown() {
        WeComAiBotClient client = client();

        client.scheduleReconnect("连接异常: boom");

        assertThat(client.status().reason()).isEqualTo(WeComAiBotStatus.Reason.RECONNECTING);
        assertThat(client.status().connected()).isFalse();
        assertThat(client.status().detail()).contains("连接异常: boom", "秒后重连");
    }

    @Test
    void aManualStopAfterOnlineBecomesStopped() {
        WeComAiBotClient client = client();
        client.handleFrame(subscribeAck(0, null));

        client.stop();

        assertThat(client.status().reason()).isEqualTo(WeComAiBotStatus.Reason.STOPPED);
        assertThat(client.status().connected()).isFalse();
    }

    @Test
    void theDetailIsCappedSoOneBadServerMessageCannotFloodTheList() {
        WeComAiBotStatus status = WeComAiBotStatus.of(WeComAiBotStatus.Reason.SUBSCRIBE_FAILED,
                "x".repeat(500));

        assertThat(status.detail()).hasSize(200);
    }

    private WeComAiBotClient client() {
        return new WeComAiBotClient(CONNECTION_ID, "bot-id", "bot-secret",
                new WeComAiBotProperties(), egressPolicy, frame -> {
        });
    }

    private String subscribeAck(int errcode, String errmsg) {
        String error = errmsg == null ? "" : ",\"errmsg\":\"" + errmsg + "\"";
        return "{\"cmd\":\"aibot_subscribe\",\"headers\":{\"req_id\":\"req_1\"},"
                + "\"body\":{\"errcode\":" + errcode + error + "}}";
    }
}
