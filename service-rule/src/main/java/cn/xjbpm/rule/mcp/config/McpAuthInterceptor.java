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

import cn.xjbpm.rule.common.utils.JsonUtils;
import cn.xjbpm.rule.service.OpenApiAuthoriztionService;
import cn.xjbpm.rule.vo.common.ResultVO;
import cn.xjbpm.rule.constant.HttpHeaders;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.HandlerInterceptor;

import java.io.PrintWriter;

/**
 * MCP API Key 认证拦截器
 * <p>
 * 认证凭证统一来自「服务授权」：Key 必须处于启用状态且勾选了「允许 MCP」。
 * 仅当显式配置 {@code rule.mcp.allow-anonymous=true} 时才允许匿名访问（仅限本机调试）。
 * 客户端可通过以下两种方式传入 API Key：
 * <ul>
 *     <li>{@code X-API-Key: <key>} 请求头</li>
 *     <li>{@code Authorization: Bearer <key>} 请求头</li>
 * </ul>
 * 规则流级授权由 {@link McpAuthorizer} 在 Tool 层完成，这里只做认证。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class McpAuthInterceptor implements HandlerInterceptor {

    private final McpServerProperties mcpProperties;
    private final OpenApiAuthoriztionService authoriztionService;

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) throws Exception {
        // OPTIONS 预检请求直接放行
        if ("OPTIONS".equalsIgnoreCase(request.getMethod())) {
            return true;
        }

        String providedKey = McpApiKeyHeaders.extract(
                request.getHeader("X-API-Key"), request.getHeader(HttpHeaders.AUTHORIZATION));
        if (providedKey == null) {
            if (mcpProperties.isAllowAnonymous()) {
                log.warn("MCP 控制面以匿名模式运行，仅允许在本机调试使用: IP={}", request.getRemoteAddr());
                return true;
            }
            return reject(response, request, "MCP 认证失败：缺少 API Key");
        }

        if (authoriztionService.resolveMcpRules(providedKey) == null) {
            return reject(response, request, "MCP 认证失败：API Key 无效、已禁用或未授权 MCP");
        }

        return true;
    }

    private boolean reject(HttpServletResponse response, HttpServletRequest request, String message) throws Exception {
        log.warn("MCP 认证失败: IP={}, URI={}", request.getRemoteAddr(), request.getRequestURI());
        response.setCharacterEncoding("UTF-8");
        response.setContentType("application/json; charset=utf-8");
        response.setStatus(HttpServletResponse.SC_UNAUTHORIZED);
        try (PrintWriter writer = response.getWriter()) {
            writer.print(JsonUtils.obj2Json(ResultVO.fail(401, message)));
        }
        return false;
    }
}
