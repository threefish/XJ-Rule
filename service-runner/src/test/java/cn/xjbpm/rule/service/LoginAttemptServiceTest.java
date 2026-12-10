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

import cn.xjbpm.rule.properties.AuthProperties;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * LoginAttemptServiceTest服务
 *
 * @author 黄川 huchuc@vip.qq.com
 */
class LoginAttemptServiceTest {

    private LoginAttemptService service;

    @BeforeEach
    void setUp() {
        AuthProperties properties = new AuthProperties();
        properties.setCaptchaAfterFailures(3);
        properties.setLoginFailureLimit(5);
        properties.setLoginFailureWindowMinutes(15);
        service = new LoginAttemptService(properties);
    }

    @Test
    void captchaRequiredAfterThreshold() {
        assertThat(service.captchaRequired("1.1.1.1", "alice")).isFalse();
        service.recordFailure("1.1.1.1", "alice");
        service.recordFailure("1.1.1.1", "alice");
        assertThat(service.captchaRequired("1.1.1.1", "alice")).isFalse();
        service.recordFailure("1.1.1.1", "alice");
        assertThat(service.captchaRequired("1.1.1.1", "alice")).isTrue();
        assertThat(service.captchaRequired("1.1.1.1", "bob")).isTrue();
    }

    @Test
    void ipLimitLocksOnlyTheSourceIp() {
        for (int i = 0; i < 5; i++) {
            service.recordFailure("1.1.1.1", "alice");
        }
        assertThat(service.ipLocked("1.1.1.1")).isTrue();
        assertThat(service.ipLocked("2.2.2.2")).isFalse();
        assertThat(service.accountAtLimit("alice")).isTrue();
        assertThat(service.accountAtLimit("bob")).isFalse();
    }

    @Test
    void accountDelayGrowsAndCaps() {
        assertThat(service.accountDelayMillis("alice")).isZero();
        service.recordFailure("1.1.1.1", "alice");
        service.recordFailure("1.1.1.1", "alice");
        assertThat(service.accountDelayMillis("alice")).isZero();
        service.recordFailure("1.1.1.1", "alice");
        assertThat(service.accountDelayMillis("alice")).isEqualTo(1_000);
        service.recordFailure("1.1.1.1", "alice");
        assertThat(service.accountDelayMillis("alice")).isEqualTo(2_000);
        service.recordFailure("1.1.1.1", "alice");
        assertThat(service.accountDelayMillis("alice")).isEqualTo(4_000);
        service.recordFailure("1.1.1.1", "alice");
        assertThat(service.accountDelayMillis("alice")).isEqualTo(4_000);
    }

    @Test
    void successResetsCounter() {
        service.recordFailure("1.1.1.1", "alice");
        service.recordFailure("1.1.1.1", "alice");
        service.reset("1.1.1.1", "alice");
        assertThat(service.failures("1.1.1.1", "alice")).isZero();
    }

    @Test
    void adminUnlockClearsAccountDimension() {
        for (int i = 0; i < 5; i++) {
            service.recordFailure("1.1.1.1", "alice");
        }
        service.unlock("alice");
        assertThat(service.accountAtLimit("alice")).isFalse();
    }

    @Test
    void alwaysModeAlwaysRequiresCaptcha() {
        AuthProperties properties = new AuthProperties();
        properties.setCaptchaMode(AuthProperties.CAPTCHA_ALWAYS);
        LoginAttemptService always = new LoginAttemptService(properties);
        assertThat(always.captchaRequired("1.1.1.1", "alice")).isTrue();
    }

    @Test
    void offModeNeverRequiresCaptcha() {
        AuthProperties properties = new AuthProperties();
        properties.setCaptchaMode(AuthProperties.CAPTCHA_OFF);
        LoginAttemptService off = new LoginAttemptService(properties);
        off.recordFailure("1.1.1.1", "alice");
        assertThat(off.captchaRequired("1.1.1.1", "alice")).isFalse();
    }
}
