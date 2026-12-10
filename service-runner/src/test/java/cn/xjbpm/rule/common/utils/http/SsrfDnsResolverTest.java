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

package cn.xjbpm.rule.common.utils.http;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.net.InetAddress;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 出站连接使用的 DNS 解析器必须与校验使用同一批地址
 */
class SsrfDnsResolverTest {

    @AfterEach
    void tearDown() {
        SsrfValidator.configure(false, List.of());
    }

    @Test
    void resolvesPublicAddress() throws Exception {
        InetAddress[] addresses = SsrfDnsResolver.INSTANCE.resolve("93.184.216.34");
        assertThat(addresses).extracting(InetAddress::getHostAddress).contains("93.184.216.34");
    }

    @Test
    void rejectsInternalAddressOnResolveAndCanonicalLookup() {
        assertThatThrownBy(() -> SsrfDnsResolver.INSTANCE.resolve("127.0.0.1"))
                .isInstanceOf(SecurityException.class);
        assertThatThrownBy(() -> SsrfDnsResolver.INSTANCE.resolveCanonicalHostname("127.0.0.1"))
                .isInstanceOf(SecurityException.class);
        assertThatThrownBy(() -> SsrfDnsResolver.INSTANCE.resolve("169.254.169.254"))
                .isInstanceOf(SecurityException.class);
    }

    @Test
    void allowsInternalAddressWhenPolicyPermits() throws Exception {
        SsrfValidator.configure(true, List.of());
        InetAddress[] addresses = SsrfDnsResolver.INSTANCE.resolve("127.0.0.1");
        assertThat(addresses).isNotEmpty();
        assertThat(addresses[0].isLoopbackAddress()).isTrue();
    }
}
