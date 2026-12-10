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

import cn.xjbpm.rule.common.utils.JsonUtils;
import cn.xjbpm.rule.common.utils.TimeFormatUtil;
import cn.xjbpm.rule.dto.ExcutingHistoryLogVO;
import cn.xjbpm.rule.mcp.config.McpAccessDeniedException;
import cn.xjbpm.rule.mcp.config.McpAuthorizer;
import cn.xjbpm.rule.mcp.config.McpServerProperties;
import cn.xjbpm.rule.mcp.converter.McpResponseConverter;
import cn.xjbpm.rule.repository.entity.ExcuteLogEntity;
import cn.xjbpm.rule.service.ExcuteLogService;
import io.modelcontextprotocol.server.McpSyncServerExchange;
import io.modelcontextprotocol.spec.McpSchema;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * 执行日志 Tool 处理器
 *
 * @author 黄川 huchuc@vip.qq.com
 */
@Slf4j
@RequiredArgsConstructor
public class ExcuteLogToolHandler {

    private final ExcuteLogService excuteLogService;
    private final McpServerProperties mcpProperties;
    private final McpAuthorizer mcpAuthorizer;

    /**
     * 查询执行日志列表
     */
    public McpSchema.CallToolResult queryLogs(McpSyncServerExchange exchange, Map<String, Object> args) {
        try {
            String ruleFlowKey = normalize(McpResponseConverter.getStringParam(args, "ruleFlowKey"));
            String requestId = normalize(McpResponseConverter.getStringParam(args, "requestId"));
            int page = Math.max(0, McpResponseConverter.getIntParam(args, "page", 0));
            int size = Math.min(Math.max(1, McpResponseConverter.getIntParam(args, "size", 20)), 100);

            McpAuthorizer.Principal principal = mcpAuthorizer.resolve(exchange);

            if (ruleFlowKey != null && !mcpAuthorizer.allows(principal, ruleFlowKey)) {
                throw new McpAccessDeniedException("无权操作规则流: " + ruleFlowKey + "（当前 API Key 未授权）");
            }
            if (requestId != null) {
                // 同一 requestId 可能对应多条记录/多个规则流，必须全部授权；且不能与显式传入的 key 冲突
                List<String> requestFlowKeys = excuteLogService.findRuleFlowKeysByRequestId(requestId);
                if (requestFlowKeys.isEmpty()) {
                    return McpResponseConverter.success(Map.of("total", 0, "items", List.of()));
                }
                for (String requestFlowKey : requestFlowKeys) {
                    if (ruleFlowKey != null && !ruleFlowKey.equals(requestFlowKey)) {
                        throw new McpAccessDeniedException("requestId 与 ruleFlowKey 不匹配");
                    }
                    if (!mcpAuthorizer.allows(principal, requestFlowKey)) {
                        throw new McpAccessDeniedException("无权查询该执行记录");
                    }
                }
            }

            Page<ExcuteLogEntity> pageResult = excuteLogService.findPage(
                    PageRequest.of(page, size), ruleFlowKey, requestId);

            var list = pageResult.getContent().stream()
                    .map(e -> {
                        Map<String, Object> item = new LinkedHashMap<>();
                        item.put("id", String.valueOf(e.getId()));
                        item.put("ruleFlowKey", e.getRuleFlowKey());
                        item.put("requestId", e.getRequestId());
                        item.put("status", e.getStatus());
                        item.put("timeConsuming", e.getTimeConsuming());
                        item.put("timeConsumingStr", TimeFormatUtil.formatMs(e.getTimeConsuming()));
                        item.put("errorMessage", e.getErrorMessage() != null ? e.getErrorMessage() : "");
                        item.put("createTime", e.getCreateTime() != null ? e.getCreateTime().toString() : "");
                        return item;
                    })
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
     * 获取执行日志详情
     */
    public McpSchema.CallToolResult getLogDetail(McpSyncServerExchange exchange, Map<String, Object> args) {
        try {
            Long id = McpResponseConverter.getLongParam(args, "id");
            if (id == null) {
                return McpResponseConverter.error("参数 id 不能为空");
            }

            ExcuteLogEntity entity = excuteLogService.findById(id);
            if (entity == null) {
                return McpResponseConverter.error("执行日志不存在，ID: " + id);
            }
            if (!mcpAuthorizer.isAllowed(exchange, entity.getRuleFlowKey())) {
                throw new McpAccessDeniedException("无权查看该执行记录");
            }

            Map<String, Object> result = new LinkedHashMap<>();
            result.put("id", String.valueOf(entity.getId()));
            result.put("ruleFlowKey", entity.getRuleFlowKey());
            result.put("requestId", entity.getRequestId());
            result.put("status", entity.getStatus());
            result.put("timeConsuming", entity.getTimeConsuming());
            result.put("errorMessage", entity.getErrorMessage() != null ? entity.getErrorMessage() : "");

            // 解析快照内容（可能包含请求/响应变量）
            if (entity.getContent() != null) {
                try {
                    ExcutingHistoryLogVO vo = JsonUtils.json2Obj(entity.getContent(), ExcutingHistoryLogVO.class);
                    if (vo.getResponse() != null) {
                        result.put("response", vo.getResponse());
                    }
                    if (mcpProperties.isExposeVariables() && vo.getRequest() != null) {
                        result.put("request", vo.getRequest());
                    }
                    if (vo.getNodeExcutions() != null) {
                        // 仅返回节点执行摘要
                        var nodeSummary = vo.getNodeExcutions().entrySet().stream()
                                .map(entry -> Map.of(
                                        "nodeId", entry.getKey(),
                                        "status", entry.getValue().getStatus().name(),
                                        "timeConsuming", entry.getValue().getTimeConsuming(),
                                        "errorMessage", entry.getValue().getErrorMessage() != null
                                                ? entry.getValue().getErrorMessage() : ""
                                ))
                                .collect(Collectors.toList());
                        result.put("nodeExecutions", nodeSummary);
                    }
                } catch (Exception ex) {
                    log.warn("解析执行日志快照失败, id={}", id, ex);
                }
            }

            return McpResponseConverter.success(result);
        } catch (Exception e) {
            return McpResponseConverter.error(e);
        }
    }

    private static String normalize(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }
}
