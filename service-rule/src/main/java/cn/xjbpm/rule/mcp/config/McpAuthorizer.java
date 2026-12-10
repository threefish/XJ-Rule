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

import cn.xjbpm.rule.service.OpenApiAuthoriztionService;
import io.modelcontextprotocol.common.McpTransportContext;
import io.modelcontextprotocol.server.McpSyncServerExchange;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.util.AntPathMatcher;

import java.util.List;
import java.util.Objects;

/**
 * MCP 工具级授权。
 * <p>
 * 认证在 {@link McpAuthInterceptor} 完成；这里根据传输层上下文中的 API Key
 * 解析该 Key 的 authoriztion 通配规则，并在每个 Tool 上做规则流级校验。
 * <p>
 * 全量权限只来自两种受信场景：内部 Agent（exchange 为 null）和显式开启的匿名调试模式。
 * HTTP 请求缺少 Key 却未被拦截器拒绝时一律按无权限处理，防止传输方式变化导致 fail-open。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class McpAuthorizer {

    private final OpenApiAuthoriztionService authoriztionService;
    private final McpServerProperties mcpProperties;
    private final AntPathMatcher antPathMatcher = new AntPathMatcher();

    /**
     * @param fullAccess 是否拥有全量权限（内部 Agent / 匿名调试）
     * @param rules      该 Key 的规则流通配规则，全量权限时为空
     */
    public record Principal(boolean fullAccess, List<String> rules) {

        static Principal full() {
            return new Principal(true, List.of());
        }

        static Principal scoped(List<String> rules) {
            List<String> safeRules = rules == null ? List.of() : rules.stream()
                    .filter(Objects::nonNull)
                    .filter(rule -> !rule.isBlank())
                    .toList();
            return new Principal(false, safeRules);
        }
    }

    public Principal resolve(McpSyncServerExchange exchange) {
        if (exchange == null) {
            return Principal.full();
        }
        McpTransportContext context = exchange.transportContext();
        Object rawKey = context == null ? null : context.get(McpApiKeyHeaders.CONTEXT_KEY);
        String apiKey = rawKey instanceof String value ? value : null;
        if (apiKey == null || apiKey.isBlank()) {
            return mcpProperties.isAllowAnonymous() ? Principal.full() : Principal.scoped(List.of());
        }
        List<String> rules = authoriztionService.resolveMcpRules(apiKey);
        if (rules == null) {
            log.warn("MCP 请求携带的 API Key 无法解析授权规则，可能已被禁用或取消 MCP 授权");
            return Principal.scoped(List.of());
        }
        return Principal.scoped(rules);
    }

    /**
     * 判断主体是否有权操作指定规则流
     */
    public boolean allows(Principal principal, String ruleFlowKey) {
        if (principal.fullAccess()) {
            return true;
        }
        if (ruleFlowKey == null || ruleFlowKey.isBlank()) {
            return false;
        }
        for (String rule : principal.rules()) {
            if (antPathMatcher.match(rule, ruleFlowKey)) {
                return true;
            }
        }
        return false;
    }

    public boolean isAllowed(McpSyncServerExchange exchange, String ruleFlowKey) {
        return allows(resolve(exchange), ruleFlowKey);
    }

    /**
     * 目标规则流不在授权范围内时抛异常，消息直接返回给调用方
     */
    public void requireFlow(McpSyncServerExchange exchange, String ruleFlowKey) {
        Principal principal = resolve(exchange);
        if (!allows(principal, ruleFlowKey)) {
            throw new McpAccessDeniedException("无权操作规则流: " + ruleFlowKey + "（当前 API Key 未授权）");
        }
    }

    /**
     * 非规则流资源（如知识库）只对全量权限开放
     */
    public void requireFullAccess(McpSyncServerExchange exchange, String toolName) {
        if (!resolve(exchange).fullAccess()) {
            throw new McpAccessDeniedException("当前 API Key 无权使用工具: " + toolName);
        }
    }
}
