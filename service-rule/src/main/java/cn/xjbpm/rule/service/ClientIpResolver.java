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
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.List;

/**
 * 客户端 IP 解析。
 * <p>
 * 只有请求来自显式配置的可信代理时才采信 X-Forwarded-For，否则直接用 socket 地址，
 * 防止调用方伪造头绕过登录限流。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
@Component
@RequiredArgsConstructor
public class ClientIpResolver {

    private static final int MAX_IP_LENGTH = 45;

    private final AuthProperties authProperties;

    public String resolve(HttpServletRequest request) {
        String remote = request.getRemoteAddr();
        if (!isTrustedProxy(remote)) {
            return remote;
        }
        String forwarded = request.getHeader("X-Forwarded-For");
        if (forwarded == null || forwarded.isBlank()) {
            return remote;
        }
        String first = forwarded.split(",")[0].trim();
        if (first.isEmpty() || first.length() > MAX_IP_LENGTH) {
            return remote;
        }
        return first;
    }

    private boolean isTrustedProxy(String remote) {
        List<String> proxies = authProperties.getTrustedProxies();
        if (remote == null || proxies == null || proxies.isEmpty()) {
            return false;
        }
        return proxies.stream().anyMatch(proxy -> proxy != null && remote.equals(proxy.trim()));
    }
}
