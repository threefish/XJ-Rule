/**
 * Copyright 2025 threefish.
 * <p>
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 * <p>
 * http://www.apache.org/licenses/LICENSE-2.0
 */
package cn.xjbpm.rule.mcp.tool;

import cn.xjbpm.rule.mcp.converter.McpResponseConverter;
import cn.xjbpm.rule.repository.entity.CredentialsEntity;
import cn.xjbpm.rule.repository.enums.CredentialsType;
import cn.xjbpm.rule.service.CredentialsService;
import cn.xjbpm.rule.vo.CredentialsVO;
import io.modelcontextprotocol.server.McpSyncServerExchange;
import io.modelcontextprotocol.spec.McpSchema;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;

import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * 凭据查询 Tool 处理器（严格脱敏，不返回 authData）
 *
 * @author 黄川 huchuc@vip.qq.com
 */
@Slf4j
@RequiredArgsConstructor
public class CredentialsToolHandler {

    private final CredentialsService credentialsService;

    /**
     * 列出凭据（脱敏，仅返回 ID、名称、类型）
     */
    public McpSchema.CallToolResult listCredentials(McpSyncServerExchange exchange, Map<String, Object> args) {
        try {
            String name = McpResponseConverter.getStringParam(args, "name");
            int page = McpResponseConverter.getIntParam(args, "page", 0);
            int size = McpResponseConverter.getIntParam(args, "size", 20);

            CredentialsVO.PageQuery query = new CredentialsVO.PageQuery();
            query.setName(name);

            String typeStr = McpResponseConverter.getStringParam(args, "type");
            if (typeStr != null) {
                try {
                    query.setType(CredentialsType.valueOf(typeStr));
                } catch (IllegalArgumentException ignored) {
                }
            }

            Page<CredentialsEntity> pageResult = credentialsService.findPage(query, PageRequest.of(page, size));

            // 严格脱敏：仅返回 ID、名称、类型
            var list = pageResult.getContent().stream()
                    .map(e -> Map.of(
                            "id", String.valueOf(e.getId()),
                            "name", e.getName(),
                            "type", e.getType().name(),
                            "typeName", e.getType().getName()
                    ))
                    .collect(Collectors.toList());

            return McpResponseConverter.success(Map.of(
                    "total", pageResult.getTotalElements(),
                    "items", list
            ));
        } catch (Exception e) {
            return McpResponseConverter.error(e);
        }
    }

    /**
     * 获取所有支持的凭据类型
     */
    public McpSchema.CallToolResult getCredentialTypes(McpSyncServerExchange exchange, Map<String, Object> args) {
        try {
            var types = Arrays.stream(CredentialsType.values())
                    .map(t -> Map.of("name", t.name(), "displayName", t.getName()))
                    .collect(Collectors.toList());
            return McpResponseConverter.success(types);
        } catch (Exception e) {
            return McpResponseConverter.error(e);
        }
    }
}
