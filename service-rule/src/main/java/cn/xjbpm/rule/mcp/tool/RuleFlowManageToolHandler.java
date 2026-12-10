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

import cn.xjbpm.rule.constant.ToolNames;
import cn.xjbpm.rule.custom.RuleFlowModelCacheManager;
import cn.xjbpm.rule.engine.definition.model.RuleFlowModel;
import cn.xjbpm.rule.mcp.config.McpAuthorizer;
import cn.xjbpm.rule.mcp.converter.McpResponseConverter;
import cn.xjbpm.rule.repository.entity.RuleFlowEntity;
import cn.xjbpm.rule.repository.enums.RuleFlowStatus;
import cn.xjbpm.rule.service.RuleFlowService;
import cn.xjbpm.rule.vo.RuleFlowVO;
import cn.xjbpm.rule.constant.Messages;
import io.modelcontextprotocol.server.McpSyncServerExchange;
import io.modelcontextprotocol.spec.McpSchema;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.stream.Collectors;

/**
 * 规则流管理 Tool 处理器
 *
 * @author 黄川 huchuc@vip.qq.com
 */
@Slf4j
@RequiredArgsConstructor
public class RuleFlowManageToolHandler {

    private final RuleFlowService ruleFlowService;
    private final RuleFlowModelCacheManager ruleFlowModelCacheManager;
    private final McpAuthorizer mcpAuthorizer;

    /**
     * 列出规则流（分页）
     */
    public McpSchema.CallToolResult listRuleFlows(McpSyncServerExchange exchange, Map<String, Object> args) {
        try {
            String key = McpResponseConverter.getStringParam(args, "key");
            String name = McpResponseConverter.getStringParam(args, "name");
            int page = McpResponseConverter.getIntParam(args, "page", 0);
            int size = McpResponseConverter.getIntParam(args, "size", 20);

            RuleFlowStatus status = null;
            String statusStr = McpResponseConverter.getStringParam(args, "status");
            if (statusStr != null) {
                try {
                    status = RuleFlowStatus.valueOf(statusStr);
                } catch (IllegalArgumentException ignored) {
                }
            }

            McpAuthorizer.Principal principal = mcpAuthorizer.resolve(exchange);
            PageRequest pageRequest = PageRequest.of(page, size);
            Page<RuleFlowEntity> pageResult;
            if (principal.fullAccess()) {
                pageResult = ruleFlowService.findPage(key, name, status, pageRequest);
            } else {
                // 授权 Key 只能看到规则命中的流，total 也按过滤后结果计算，避免泄露其他流的数量
                List<RuleFlowEntity> allowed = ruleFlowService.findAll(key, name, status).stream()
                        .filter(entity -> mcpAuthorizer.allows(principal, entity.getKey()))
                        .toList();
                int from = Math.min(page * size, allowed.size());
                int to = Math.min(from + size, allowed.size());
                pageResult = new PageImpl<>(allowed.subList(from, to), pageRequest, allowed.size());
            }

            var list = pageResult.getContent().stream()
                    .map(e -> Map.of(
                            "id", String.valueOf(e.getId()),
                            "key", e.getKey(),
                            "name", e.getName(),
                            "description", e.getDescription() != null ? e.getDescription() : "",
                            "status", e.getStatus().name(),
                            "triggerMode", e.getTriggerMode() != null ? e.getTriggerMode().name() : "MANUAL"
                    ))
                    .collect(Collectors.toList());

            return McpResponseConverter.success(Map.of(
                    "total", pageResult.getTotalElements(),
                    "totalPages", pageResult.getTotalPages(),
                    "currentPage", page,
                    "items", list
            ));
        } catch (Exception e) {
            return McpResponseConverter.error(e);
        }
    }

    /**
     * 获取规则流定义详情
     */
    public McpSchema.CallToolResult getRuleFlowDefinition(McpSyncServerExchange exchange, Map<String, Object> args) {
        try {
            String key = McpResponseConverter.getStringParam(args, "key");
            if (key == null || key.isBlank()) {
                return McpResponseConverter.error("参数 key 不能为空");
            }
            mcpAuthorizer.requireFlow(exchange, key);

            RuleFlowVO vo = ruleFlowService.findByKey(key);
            if (vo == null) {
                return McpResponseConverter.error("规则流不存在: " + key);
            }

            Map<String, Object> result = new LinkedHashMap<>();
            result.put("id", String.valueOf(vo.getId()));
            result.put("key", vo.getKey());
            result.put("name", vo.getName());
            result.put("description", vo.getDescription());
            result.put("status", vo.getStatus().name());
            result.put("triggerMode", vo.getTriggerMode() != null ? vo.getTriggerMode().name() : "MANUAL");
            result.put("draftContent", vo.getDraftContent());
            return McpResponseConverter.success(result);
        } catch (Exception e) {
            return McpResponseConverter.error(e);
        }
    }

    /**
     * 部署规则流
     */
    public McpSchema.CallToolResult deployRuleFlow(McpSyncServerExchange exchange, Map<String, Object> args) {
        try {
            // 部署/禁用属于全局状态变更，外部 Key 即使有规则流授权也不能执行
            mcpAuthorizer.requireFullAccess(exchange, ToolNames.DEPLOY_RULEFLOW);
            Long id = McpResponseConverter.getLongParam(args, "id");
            if (id == null) {
                return McpResponseConverter.error("参数 id 不能为空");
            }
            boolean success = ruleFlowService.deployById(id, true);
            return McpResponseConverter.success(Map.of("success", success, "id", String.valueOf(id)));
        } catch (Exception e) {
            return McpResponseConverter.error(e);
        }
    }

    /**
     * 禁用规则流
     */
    public McpSchema.CallToolResult disableRuleFlow(McpSyncServerExchange exchange, Map<String, Object> args) {
        try {
            mcpAuthorizer.requireFullAccess(exchange, ToolNames.DISABLE_RULEFLOW);
            Long id = McpResponseConverter.getLongParam(args, "id");
            if (id == null) {
                return McpResponseConverter.error("参数 id 不能为空");
            }
            boolean success = ruleFlowService.disableById(id);
            return McpResponseConverter.success(Map.of("success", success, "id", String.valueOf(id)));
        } catch (Exception e) {
            return McpResponseConverter.error(e);
        }
    }

    /**
     * 校验规则流 JSON 合法性
     */
    public McpSchema.CallToolResult validateRuleFlowJson(McpSyncServerExchange exchange, Map<String, Object> args) {
        try {
            String content = McpResponseConverter.getStringParam(args, "content");
            if (content == null || content.isBlank()) {
                return McpResponseConverter.error("参数 content（规则流JSON）不能为空");
            }
            RuleFlowModel model = ruleFlowModelCacheManager.convertToModel(content);
            return McpResponseConverter.success(Map.of(
                    "valid", true,
                    "key", model.getKey() != null ? model.getKey() : "",
                    "name", model.getName() != null ? model.getName() : "",
                    "nodeCount", model.getChildNodes() != null ? model.getChildNodes().size() : 0,
                    "description", model.getDescription() != null ? model.getDescription() : ""
            ));
        } catch (Exception e) {
            return McpResponseConverter.success(Map.of(
                    "valid", false,
                    "error", e.getMessage() != null ? e.getMessage() : Messages.UNKNOWN_ERROR
            ));
        }
    }
}
