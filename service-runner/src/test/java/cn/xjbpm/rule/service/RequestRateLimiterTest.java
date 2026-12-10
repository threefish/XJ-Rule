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

import org.junit.jupiter.api.Test;

import java.time.Duration;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * RequestRateLimiterTest服务
 *
 * @author 黄川 huchuc@vip.qq.com
 */
class RequestRateLimiterTest {

    private final RequestRateLimiter limiter = new RequestRateLimiter();

    @Test
    void rejectsRequestsOverLimit() {
        assertThat(limiter.tryAcquire("ip-1", 2, Duration.ofMinutes(1))).isTrue();
        assertThat(limiter.tryAcquire("ip-1", 2, Duration.ofMinutes(1))).isTrue();
        assertThat(limiter.tryAcquire("ip-1", 2, Duration.ofMinutes(1))).isFalse();
    }

    @Test
    void keysAreIsolated() {
        assertThat(limiter.tryAcquire("ip-1", 1, Duration.ofMinutes(1))).isTrue();
        assertThat(limiter.tryAcquire("ip-2", 1, Duration.ofMinutes(1))).isTrue();
    }

    @Test
    void windowExpiryRestoresQuota() throws Exception {
        assertThat(limiter.tryAcquire("ip-1", 1, Duration.ofMillis(50))).isTrue();
        assertThat(limiter.tryAcquire("ip-1", 1, Duration.ofMillis(50))).isFalse();
        Thread.sleep(120);
        assertThat(limiter.tryAcquire("ip-1", 1, Duration.ofMillis(50))).isTrue();
    }

    @Test
    void zeroLimitDisablesLimiting() {
        assertThat(limiter.tryAcquire("ip-1", 0, Duration.ofMinutes(1))).isTrue();
        assertThat(limiter.tryAcquire("ip-1", 0, Duration.ofMinutes(1))).isTrue();
    }
}
