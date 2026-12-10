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

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 个人微信连接状态：列表上的「未连接」必须能说清是哪一种未连接。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
class WeChatBotStatusTest {

    @Test
    void onlyOnlineCountsAsConnected() {
        assertThat(WeChatBotStatus.online().connected()).isTrue();
        assertThat(WeChatBotStatus.connecting().connected()).isFalse();
        assertThat(WeChatBotStatus.loginExpired("过期").connected()).isFalse();
        assertThat(WeChatBotStatus.stopped().connected()).isFalse();
    }

    @Test
    void aMissingReasonFallsBackToNotStarted() {
        WeChatBotStatus status = new WeChatBotStatus(null, null, 0L);

        assertThat(status.reason()).isEqualTo(WeChatBotStatus.Reason.NOT_STARTED);
        assertThat(status.changedAt()).isPositive();
    }

    @Test
    void aReconnectingStatusCarriesTheCauseAndCountdown() {
        WeChatBotStatus status = WeChatBotStatus.reconnecting("网络抖动", 30);

        assertThat(status.reason()).isEqualTo(WeChatBotStatus.Reason.RECONNECTING);
        assertThat(status.detail()).contains("网络抖动", "30 秒后重试");
    }

    @Test
    void theDetailIsCappedSoOneBadServerMessageCannotFloodTheList() {
        WeChatBotStatus status = WeChatBotStatus.loginExpired("x".repeat(500));

        assertThat(status.detail()).hasSize(200);
    }
}