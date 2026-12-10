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

import java.util.List;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

/**
 * 企微机器人建连前的出站闸门。
 * <p>
 * {@code wss://} 不走 HTTP 客户端，天然绕开按 URL 校验的 SSRF 防线，所以必须在建连前单独过一次
 * {@link EgressPolicy#checkHost(String)}；这里验的就是这道门真的在拨号之前、且用的是配置里的主机。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
@ExtendWith(MockitoExtension.class)
class WeComAiBotEgressTest {

    private static final Long CONNECTION_ID = 9L;
    private static final String AIBOT_HOST = "openws.work.weixin.qq.com";

    @Mock
    private EgressPolicy egressPolicy;

    @Test
    void aRejectedHostStopsTheClientBeforeItDials() {
        doThrow(new SecurityException("目标主机不在出站白名单内: " + AIBOT_HOST))
                .when(egressPolicy).checkHost(AIBOT_HOST);
        WeComAiBotClient client = client(defaultProperties());

        assertThatThrownBy(client::start)
                .isInstanceOf(SecurityException.class)
                .hasMessageContaining("出站白名单");
    }

    @Test
    void theCheckedHostComesFromTheConfiguredWebSocketUrl() {
        doThrow(new SecurityException("blocked")).when(egressPolicy).checkHost("relay.corp.example.com");
        WeComAiBotProperties properties = new WeComAiBotProperties();
        properties.setWsUrl("wss://relay.corp.example.com:443/aibot");
        WeComAiBotClient client = client(properties);

        // 换成中继域名时，过门的仍然是真实出站主机——否则白名单形同虚设
        assertThatThrownBy(client::start).isInstanceOf(SecurityException.class);
        verify(egressPolicy).checkHost("relay.corp.example.com");
    }

    @Test
    void missingCredentialsAreRejectedBeforeTheNetworkIsTouched() {
        WeComAiBotClient client = new WeComAiBotClient(CONNECTION_ID, " ", "secret",
                defaultProperties(), egressPolicy, frame -> {
        });

        assertThatThrownBy(client::start)
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("botId");
        verify(egressPolicy, never()).checkHost(anyString());
    }

    @Test
    void anExclusiveWhitelistBlocksTheWeComDomainUntilItIsListed() {
        // 白名单判断在解析地址之前，这几条都不依赖网络
        assertThatThrownBy(() -> policy(List.of("llm.corp.example.com"), false).checkHost(AIBOT_HOST))
                .isInstanceOf(SecurityException.class)
                .hasMessageContaining("不在出站白名单内");

        // 白名单一旦非空就是排他的；为空才等于不额外限制主机
        assertThatThrownBy(() -> policy(List.of("localhost"), true).checkHost("127.0.0.1"))
                .isInstanceOf(SecurityException.class)
                .hasMessageContaining("不在出站白名单内");
        assertThatCode(() -> policy(List.of(), true).checkHost("127.0.0.1"))
                .doesNotThrowAnyException();
    }

    @Test
    void aListedHostPassesButStillCannotPointAtThePrivateNetworkUnlessAllowed() {
        assertThatCode(() -> policy(List.of("localhost"), true).checkHost("localhost"))
                .doesNotThrowAnyException();

        assertThatThrownBy(() -> policy(List.of("127.0.0.1"), false).checkHost("127.0.0.1"))
                .isInstanceOf(SecurityException.class)
                .hasMessageContaining("内网地址");
    }

    private EgressPolicy policy(List<String> allowedHosts, boolean allowPrivateNetworks) {
        EgressPolicy policy = new EgressPolicy();
        policy.setAllowedHosts(allowedHosts);
        policy.setAllowPrivateNetworks(allowPrivateNetworks);
        return policy;
    }

    private WeComAiBotProperties defaultProperties() {
        WeComAiBotProperties properties = new WeComAiBotProperties();
        properties.setConnectTimeoutSeconds(1);
        return properties;
    }

    private WeComAiBotClient client(WeComAiBotProperties properties) {
        return new WeComAiBotClient(CONNECTION_ID, "bot-id", "bot-secret", properties,
                egressPolicy, frame -> {
        });
    }
}
