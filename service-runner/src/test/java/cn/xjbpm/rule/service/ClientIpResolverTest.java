/**
 * Copyright 2025 threefish.
 * <p>
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 * <p>
 * http://www.apache.org/licenses/LICENSE-2.0
 */
package cn.xjbpm.rule.service;

import cn.xjbpm.rule.properties.AuthProperties;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * ClientIpResolverTest服务
 *
 * @author 黄川 huchuc@vip.qq.com
 */
class ClientIpResolverTest {

    @Test
    void ignoresForwardedForFromUntrustedClient() {
        AuthProperties properties = new AuthProperties();
        properties.setTrustedProxies(List.of("10.0.0.1"));
        ClientIpResolver resolver = new ClientIpResolver(properties);

        MockHttpServletRequest request = new MockHttpServletRequest();
        request.setRemoteAddr("1.2.3.4");
        request.addHeader("X-Forwarded-For", "9.9.9.9");

        assertThat(resolver.resolve(request)).isEqualTo("1.2.3.4");
    }

    @Test
    void trustsForwardedForFromConfiguredProxy() {
        AuthProperties properties = new AuthProperties();
        properties.setTrustedProxies(List.of("10.0.0.1"));
        ClientIpResolver resolver = new ClientIpResolver(properties);

        MockHttpServletRequest request = new MockHttpServletRequest();
        request.setRemoteAddr("10.0.0.1");
        request.addHeader("X-Forwarded-For", "203.0.113.7, 10.0.0.1");

        assertThat(resolver.resolve(request)).isEqualTo("203.0.113.7");
    }

    @Test
    void fallsBackToRemoteWhenHeaderMissingOrInvalid() {
        AuthProperties properties = new AuthProperties();
        properties.setTrustedProxies(List.of("10.0.0.1"));
        ClientIpResolver resolver = new ClientIpResolver(properties);

        MockHttpServletRequest request = new MockHttpServletRequest();
        request.setRemoteAddr("10.0.0.1");
        assertThat(resolver.resolve(request)).isEqualTo("10.0.0.1");

        request.addHeader("X-Forwarded-For", "x".repeat(50));
        assertThat(resolver.resolve(request)).isEqualTo("10.0.0.1");
    }
}
