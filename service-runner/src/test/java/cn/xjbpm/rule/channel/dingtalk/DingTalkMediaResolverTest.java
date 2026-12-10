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

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 钉钉媒体换链：token 缓存、过期刷新与失败传播。
 * <p>
 * 换链走注入的缝隙，不触碰真实网络；接口字段口径来自 2026-11 官方文档，
 * 真实账号联调仍需一次真机验证。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
class DingTalkMediaResolverTest {

    private static final String CLIENT_ID = "ding_client";
    private static final String CLIENT_SECRET = "ding_secret";
    private static final String ROBOT_CODE = "ding_robot";

    @Test
    void oneTokenServesMultipleDownloads() {
        AtomicInteger tokenCalls = new AtomicInteger();
        List<String> usedTokens = new ArrayList<>();
        DingTalkMediaResolver resolver = new DingTalkMediaResolver(
                (clientId, secret) -> {
                    tokenCalls.incrementAndGet();
                    return new DingTalkMediaResolver.CachedToken("token-1",
                            System.currentTimeMillis() + 3_600_000L);
                },
                (accessToken, robotCode, downloadCode) -> {
                    usedTokens.add(accessToken);
                    return "https://down.example/" + robotCode + "/" + downloadCode;
                });

        assertThat(resolver.downloadUrl(CLIENT_ID, CLIENT_SECRET, ROBOT_CODE, "code_1"))
                .isEqualTo("https://down.example/ding_robot/code_1");
        assertThat(resolver.downloadUrl(CLIENT_ID, CLIENT_SECRET, ROBOT_CODE, "code_2"))
                .isEqualTo("https://down.example/ding_robot/code_2");

        // 同应用同一凭据下重复换链不应反复获取 token
        assertThat(tokenCalls).hasValue(1);
        assertThat(usedTokens).containsExactly("token-1", "token-1");
    }

    @Test
    void anExpiredTokenIsFetchedAgain() {
        AtomicInteger tokenCalls = new AtomicInteger();
        DingTalkMediaResolver resolver = new DingTalkMediaResolver(
                (clientId, secret) -> new DingTalkMediaResolver.CachedToken(
                        "token-" + tokenCalls.incrementAndGet(), System.currentTimeMillis() - 1000L),
                (accessToken, robotCode, downloadCode) -> "https://down.example/" + accessToken);

        resolver.downloadUrl(CLIENT_ID, CLIENT_SECRET, ROBOT_CODE, "code_1");
        resolver.downloadUrl(CLIENT_ID, CLIENT_SECRET, ROBOT_CODE, "code_2");

        assertThat(tokenCalls).hasValue(2);
    }

    @Test
    void missingCredentialsFailBeforeAnyRequest() {
        AtomicInteger tokenCalls = new AtomicInteger();
        DingTalkMediaResolver resolver = new DingTalkMediaResolver(
                (clientId, secret) -> {
                    tokenCalls.incrementAndGet();
                    return new DingTalkMediaResolver.CachedToken("token", Long.MAX_VALUE);
                },
                (accessToken, robotCode, downloadCode) -> "https://down.example/x");

        assertThatThrownBy(() -> resolver.downloadUrl("", CLIENT_SECRET, ROBOT_CODE, "code"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("凭据");
        assertThatThrownBy(() -> resolver.downloadUrl(CLIENT_ID, CLIENT_SECRET, ROBOT_CODE, ""))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("下载码");
        assertThat(tokenCalls).hasValue(0);
    }

    @Test
    void anIpWhitelistDenialCarriesTheFixPathIntoTheConversation() {
        String message = DingTalkMediaResolver.downloadErrorMessage(403,
                "Forbidden.AccessDenied.IpNotInWhiteList",
                "访问ip不在白名单之中，请参考FAQ：https://open.dingtalk.com/document/org-faq/app-faq,"
                        + "request ip=101.207.125.172 appKey(ding_example)");

        // 这段原因会进提示词并转述给聊天用户，必须能直接指向后台配置入口
        assertThat(message)
                .contains("request ip=101.207.125.172")
                .contains("应用开发 → 企业内部应用 → 你的应用 → 开发管理/安全设置")
                .contains("服务器出口 IP（IP 白名单）")
                .contains("不需要白名单时也可以直接关闭");
    }

    @Test
    void aGenericDownloadFailureDoesNotMentionTheWhitelist() {
        String message = DingTalkMediaResolver.downloadErrorMessage(400, "invalidParameter",
                "robotCode 无效");

        assertThat(message).doesNotContain("白名单");
    }

    @Test
    void aDownloadFailurePropagatesToTheMediaFailureList() {
        DingTalkMediaResolver resolver = new DingTalkMediaResolver(
                (clientId, secret) -> new DingTalkMediaResolver.CachedToken("token",
                        System.currentTimeMillis() + 3_600_000L),
                (accessToken, robotCode, downloadCode) -> {
                    throw new IllegalStateException("invalidParameter.robotCode.auth");
                });

        assertThatThrownBy(() -> resolver.downloadUrl(CLIENT_ID, CLIENT_SECRET, ROBOT_CODE, "code"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("invalidParameter.robotCode.auth");
    }
}
