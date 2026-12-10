/**
 * Copyright 2025 threefish.
 * <p>
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 * <p>
 * http://www.apache.org/licenses/LICENSE-2.0
 */
package cn.xjbpm.rule.mcp.config;

import cn.xjbpm.rule.constant.HttpHeaders;

/**
 * MCP 认证头的统一解析：拦截器与传输层上下文提取共用同一套规则。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
public final class McpApiKeyHeaders {

    /**
     * 传输层上下文中保存 API Key 的键
     */
    public static final String CONTEXT_KEY = "mcp.apiKey";

    private McpApiKeyHeaders() {
    }

    /**
     * 优先取 X-API-Key，其次取 Authorization: Bearer
     */
    public static String extract(String xApiKey, String authorization) {
        if (xApiKey != null && !xApiKey.isBlank()) {
            return xApiKey.trim();
        }
        if (authorization != null && authorization.startsWith(HttpHeaders.BEARER_PREFIX)) {
            String token = authorization.substring(7).trim();
            return token.isEmpty() ? null : token;
        }
        return null;
    }
}
