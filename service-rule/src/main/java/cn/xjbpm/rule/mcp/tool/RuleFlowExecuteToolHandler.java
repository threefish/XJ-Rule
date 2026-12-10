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

import cn.hutool.core.util.IdUtil;
import cn.xjbpm.rule.common.utils.JsonUtils;
import cn.xjbpm.rule.dto.ExcuteRuleFlow;
import cn.xjbpm.rule.dto.ExcuteRuleFlowResult;
import cn.xjbpm.rule.dto.ExcutingHistoryLogVO;
import cn.xjbpm.rule.engine.runtime.RuleFlowExcuteService;
import cn.xjbpm.rule.engine.runtime.model.ExecutStatus;
import cn.xjbpm.rule.mcp.config.McpAuthorizer;
import cn.xjbpm.rule.mcp.converter.McpResponseConverter;
import cn.xjbpm.rule.repository.entity.ChatAttachmentEntity;
import cn.xjbpm.rule.repository.entity.ExcuteLogEntity;
import cn.xjbpm.rule.service.ExcuteLogService;
import cn.xjbpm.rule.service.ExecutionPolicyService;
import cn.xjbpm.rule.service.FileAccessUrlHelper;
import cn.xjbpm.rule.service.RuleFlowFileRegistrar;
import cn.xjbpm.rule.service.SessionContext;
import io.modelcontextprotocol.server.McpSyncServerExchange;
import io.modelcontextprotocol.spec.McpSchema;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

import java.util.*;
import java.util.stream.Collectors;

/**
 * 规则流执行 Tool 处理器
 * <p>
 * 提供 execute_ruleflow 和 query_ruleflow_result 两个 MCP Tool 的处理逻辑。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
@Slf4j
@RequiredArgsConstructor
public class RuleFlowExecuteToolHandler {

    private final RuleFlowExcuteService ruleFlowExcuteService;
    private final ExcuteLogService excuteLogService;
    private final RuleFlowFileRegistrar fileRegistrar;
    private final FileAccessUrlHelper fileAccessUrlHelper;
    private final ExecutionPolicyService executionPolicyService;
    private final McpAuthorizer mcpAuthorizer;

    /**
     * 执行规则流
     * <p>
     * 参数: key(必填), variables(JSON对象), asyncExecute(可选,默认false), debugMode(可选,默认false)
     */
    public McpSchema.CallToolResult executeRuleFlow(McpSyncServerExchange exchange, Map<String, Object> args) {
        try {
            String key = McpResponseConverter.getStringParam(args, "key");
            if (key == null || key.isBlank()) {
                return McpResponseConverter.error("参数 key 不能为空");
            }
            mcpAuthorizer.requireFlow(exchange, key);
            executionPolicyService.assertAllowed(key, ExecutionPolicyService.TriggerSource.MCP);

            ExcuteRuleFlow flowRequest = new ExcuteRuleFlow();
            flowRequest.setKey(key);
            flowRequest.setRequestId(IdUtil.getSnowflakeNextIdStr());

            // 解析变量
            Object variablesObj = args.get("variables");
            if (variablesObj instanceof Map<?, ?> vars) {
                flowRequest.setVariables((Map<String, Object>) vars);
            } else if (variablesObj instanceof String varsJson) {
                flowRequest.setVariables(JsonUtils.json2Obj(varsJson, Map.class));
            } else {
                flowRequest.setVariables(Map.of());
            }

            flowRequest.setAsyncExcute(McpResponseConverter.getBoolParam(args, "asyncExecute", false));
            // 外部 MCP 调用不产生调试 trace：trace 含请求/响应细节，只允许内部 Agent 与管理端测试开启
            flowRequest.setDebugModel(exchange == null
                    && McpResponseConverter.getBoolParam(args, "debugMode", false));

            ExcuteRuleFlowResult result = ruleFlowExcuteService.startFlow(flowRequest);

            // 构建摘要响应
            Map<String, Object> summary = new LinkedHashMap<>();
            summary.put("id", String.valueOf(result.getId()));
            summary.put("requestId", result.getRequestId());
            summary.put("ruleFlowKey", result.getRuleFlowKey());
            summary.put("status", result.getStatus());
            summary.put("timeConsuming", result.getTimeConsuming());
            summary.put("timeConsumingStr", result.getTimeConsumingStr());
            summary.put("errorMessage", result.getErrorMessage() != null ? result.getErrorMessage() : "");
            summary.put("response", result.getResponse() != null ? result.getResponse() : Map.of());

            // 聊天会话场景：注册产出文件到附件系统
            String sessionId = SessionContext.getSessionId();
            if (sessionId != null && !sessionId.isBlank() && !result.getFileOutputs().isEmpty()) {
                List<ChatAttachmentEntity> attachments = fileRegistrar.register(result, sessionId);
                List<Map<String, Object>> generatedFiles = attachments.stream().map(att -> {
                    Map<String, Object> fileInfo = new LinkedHashMap<>();
                    fileInfo.put("fileId", att.getId());
                    fileInfo.put("fileName", att.getOriginalName());
                    fileInfo.put("mimeType", att.getMimeType());
                    fileInfo.put("fileSize", att.getFileSize());
                    fileInfo.put("accessCode", att.getAccessCode());
                    fileInfo.put("downloadUrl", fileAccessUrlHelper.buildAccessUrl(att.getAccessCode()));
                    return fileInfo;
                }).toList();
                summary.put("generatedFiles", generatedFiles);
            }

            return McpResponseConverter.success(summary);
        } catch (Exception e) {
            return McpResponseConverter.error(e);
        }
    }

    /**
     * 查询规则流执行结果
     * <p>
     * 参数: requestId(可选) 或 id(可选)，至少提供一个
     */
    public McpSchema.CallToolResult queryResult(McpSyncServerExchange exchange, Map<String, Object> args) {
        try {
            String requestId = McpResponseConverter.getStringParam(args, "requestId");
            Long id = McpResponseConverter.getLongParam(args, "id");

            ExcuteLogEntity entity;
            if (requestId != null) {
                entity = excuteLogService.findByRequestId(requestId);
            } else if (id != null) {
                entity = excuteLogService.findById(id);
            } else {
                return McpResponseConverter.error("requestId 和 id 不能同时为空");
            }

            if (entity == null) {
                return McpResponseConverter.error("记录不存在或尚未执行完成");
            }
            mcpAuthorizer.requireFlow(exchange, entity.getRuleFlowKey());

            ExcutingHistoryLogVO vo = JsonUtils.json2Obj(entity.getContent(), ExcutingHistoryLogVO.class);
            Map<String, Object> summary = Map.of(
                    "id", String.valueOf(entity.getId()),
                    "requestId", entity.getRequestId(),
                    "ruleFlowKey", entity.getRuleFlowKey(),
                    "status", entity.getStatus(),
                    "timeConsuming", entity.getTimeConsuming(),
                    "errorMessage", entity.getErrorMessage() != null ? entity.getErrorMessage() : "",
                    "response", vo.getResponse() != null ? vo.getResponse() : Map.of()
            );
            return McpResponseConverter.success(summary);
        } catch (Exception e) {
            return McpResponseConverter.error(e);
        }
    }

    /**
     * 重试失败的规则流
     * <p>
     * 参数: id(日志ID,必填), useLatest(是否使用最新规则定义,可选,默认false)
     */
    public McpSchema.CallToolResult retryFlow(McpSyncServerExchange exchange, Map<String, Object> args) {
        try {
            Long id = McpResponseConverter.getLongParam(args, "id");
            if (id == null) {
                return McpResponseConverter.error("参数 id（执行日志ID）不能为空");
            }
            boolean useLatest = McpResponseConverter.getBoolParam(args, "useLatest", false);

            ExcuteLogEntity entity = excuteLogService.findById(id);
            if (entity == null) {
                return McpResponseConverter.error("执行日志不存在，ID: " + id);
            }

            ExcutingHistoryLogVO vo = JsonUtils.json2Obj(entity.getContent(), ExcutingHistoryLogVO.class);
            mcpAuthorizer.requireFlow(exchange, vo.getRuleFlowKey());
            Set<String> successNodes = vo.getNodeExcutions().entrySet().stream()
                    .filter(entry -> entry.getValue().getStatus() == ExecutStatus.SUCCESS)
                    .map(Map.Entry::getKey)
                    .collect(Collectors.toSet());

            ExcuteRuleFlow flowRequest = new ExcuteRuleFlow();
            flowRequest.setRequestId(IdUtil.getSnowflakeNextIdStr());
            flowRequest.setVariables(vo.getRequest());
            flowRequest.setKey(vo.getRuleFlowKey());
            flowRequest.setSkipNodeIds(successNodes);
            flowRequest.setRetryOriginId(entity.getId());
            flowRequest.setAsyncExcute(true);
            flowRequest.setContent(useLatest ? null : vo.getRuleFlowOriginalJson());
            executionPolicyService.assertAllowed(flowRequest.getKey(), flowRequest.getContent(),
                    ExecutionPolicyService.TriggerSource.MCP);

            ExcuteRuleFlowResult result = ruleFlowExcuteService.startFlow(flowRequest);

            Map<String, Object> summary = new LinkedHashMap<>();
            summary.put("id", String.valueOf(result.getId()));
            summary.put("requestId", result.getRequestId());
            summary.put("ruleFlowKey", result.getRuleFlowKey());
            summary.put("status", result.getStatus());

            String sessionId = SessionContext.getSessionId();
            if (sessionId != null && !sessionId.isBlank() && !result.getFileOutputs().isEmpty()) {
                List<ChatAttachmentEntity> attachments = fileRegistrar.register(result, sessionId);
                List<Map<String, Object>> generatedFiles = attachments.stream().map(att -> {
                    Map<String, Object> fileInfo = new LinkedHashMap<>();
                    fileInfo.put("fileId", att.getId());
                    fileInfo.put("fileName", att.getOriginalName());
                    fileInfo.put("mimeType", att.getMimeType());
                    fileInfo.put("fileSize", att.getFileSize());
                    fileInfo.put("accessCode", att.getAccessCode());
                    fileInfo.put("downloadUrl", fileAccessUrlHelper.buildAccessUrl(att.getAccessCode()));
                    return fileInfo;
                }).toList();
                summary.put("generatedFiles", generatedFiles);
            }

            return McpResponseConverter.success(summary);
        } catch (Exception e) {
            return McpResponseConverter.error(e);
        }
    }
}
