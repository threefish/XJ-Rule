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

package cn.xjbpm.rule.utils;

import cn.xjbpm.rule.common.utils.http.SsrfValidator;
import cn.xjbpm.rule.security.EgressPolicy;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.net.InetAddress;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 出站 SSRF 语料
 */
class SsrfValidatorTest {

    @AfterEach
    void tearDown() {
        SsrfValidator.configure(false, List.of());
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "http://127.0.0.1/",
            "http://localhost/",
            "http://10.0.0.1/",
            "http://172.16.0.1/",
            "http://192.168.1.1/",
            "http://169.254.169.254/latest/meta-data",
            "http://100.100.100.200/latest/meta-data",
            "http://198.18.0.1/",
            "http://0.0.0.0/",
            "http://192.0.0.10/",
            "http://224.0.0.1/",
            "http://240.0.0.1/",
            "http://[::1]/",
            "http://[fc00::1]/",
            "http://[fe80::1]/",
            "http://[::ffff:127.0.0.1]/",
            "http://metadata.google.internal/computeMetadata/v1/",
            "http://instance-data/latest/",
            "http://kubernetes.default.svc/"
    })
    void rejectsInternalTargets(String url) {
        assertThatThrownBy(() -> SsrfValidator.validate(url)).isInstanceOf(SecurityException.class);
    }

    @ParameterizedTest
    @ValueSource(strings = {"ftp://93.184.216.34/file", "file:///etc/passwd", "gopher://93.184.216.34/"})
    void rejectsUnsupportedSchemes(String url) {
        assertThatThrownBy(() -> SsrfValidator.validate(url)).isInstanceOf(SecurityException.class);
    }

    @Test
    void allowsPublicAddress() {
        assertThatCode(() -> SsrfValidator.validate("https://93.184.216.34/repo.git"))
                .doesNotThrowAnyException();
    }

    @Test
    void hostAllowlistOnlyAllowsExactHostOrSubdomain() {
        List<String> allowed = List.of("93.184.216.34");
        assertThatCode(() -> SsrfValidator.validate("https://93.184.216.34/x", false, allowed))
                .doesNotThrowAnyException();
        assertThatThrownBy(() -> SsrfValidator.validate("https://1.1.1.1/x", false, allowed))
                .isInstanceOf(SecurityException.class);
    }

    @Test
    void gitRemotesAreValidated() {
        assertThatThrownBy(() -> SsrfValidator.validateRemote("git@127.0.0.1:org/repo.git"))
                .isInstanceOf(SecurityException.class);
        assertThatThrownBy(() -> SsrfValidator.validateRemote("ssh://git@10.0.0.1/repo.git"))
                .isInstanceOf(SecurityException.class);
        assertThatThrownBy(() -> SsrfValidator.validateRemote("https://169.254.169.254/repo.git"))
                .isInstanceOf(SecurityException.class);
        assertThatCode(() -> SsrfValidator.validateRemote("git@140.82.112.3:org/repo.git"))
                .doesNotThrowAnyException();
    }

    @Test
    void resolveAndValidateReturnsPinnedAddresses() throws Exception {
        InetAddress[] addresses = SsrfValidator.resolveAndValidate("93.184.216.34");
        assertThat(addresses).extracting(InetAddress::getHostAddress).contains("93.184.216.34");
    }

    @Test
    void resolveAndValidateRejectsInternalUnlessAllowed() throws Exception {
        assertThatThrownBy(() -> SsrfValidator.resolveAndValidate("127.0.0.1"))
                .isInstanceOf(SecurityException.class);

        InetAddress[] loopback = SsrfValidator.resolveAndValidate("127.0.0.1", true, List.of());
        assertThat(loopback).isNotEmpty();
        assertThat(loopback[0].isLoopbackAddress()).isTrue();
    }

    @Test
    void resolveAndValidateHonorsAllowlist() {
        assertThatThrownBy(() -> SsrfValidator.resolveAndValidate("93.184.216.34", false, List.of("example.com")))
                .isInstanceOf(SecurityException.class);
    }

    @Test
    void explicitAllowPrivateNetworksIsConfigurable() {
        EgressPolicy policy = new EgressPolicy();
        policy.setAllowPrivateNetworks(false);
        policy.setAllowedHosts(List.of());
        policy.apply();
        assertThatThrownBy(() -> policy.check("http://10.0.0.1/x")).isInstanceOf(SecurityException.class);

        policy.setAllowPrivateNetworks(true);
        policy.apply();
        assertThatCode(() -> policy.check("http://10.0.0.1/x")).doesNotThrowAnyException();
    }

    @Test
    void mcpCanAllowPrivateNetworksWithoutOpeningOtherEgress() {
        EgressPolicy policy = new EgressPolicy();
        policy.setAllowPrivateNetworks(false);
        policy.setAllowedHosts(List.of());
        policy.apply();
        assertThatThrownBy(() -> policy.checkMcp("http://127.0.0.1:3000/mcp"))
                .isInstanceOf(SecurityException.class);

        policy.setAllowMcpPrivateNetworks(true);
        assertThatCode(() -> policy.checkMcp("http://127.0.0.1:3000/mcp"))
                .doesNotThrowAnyException();
        // 其他出站目标仍然禁止内网
        assertThatThrownBy(() -> policy.check("http://127.0.0.1:3000/x"))
                .isInstanceOf(SecurityException.class);

        // 全局白名单优先级更高，MCP 放行不能绕过
        policy.setAllowedHosts(List.of("example.com"));
        assertThatThrownBy(() -> policy.checkMcp("http://127.0.0.1:3000/mcp"))
                .isInstanceOf(SecurityException.class);
    }
}
