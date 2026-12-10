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

import cn.xjbpm.rule.constant.ConfigKeys;
import cn.xjbpm.rule.constant.ToolNames;
import cn.xjbpm.rule.custom.RuleFlowModelCacheManager;
import cn.xjbpm.rule.engine.runtime.RuleFlowExcuteService;
import cn.xjbpm.rule.mcp.tool.*;
import cn.xjbpm.rule.properties.RuleProperties;
import cn.xjbpm.rule.repository.ChatAttachmentRepository;
import cn.xjbpm.rule.service.*;
import io.modelcontextprotocol.server.McpServerFeatures;
import io.modelcontextprotocol.server.McpSyncServer;
import io.modelcontextprotocol.server.McpSyncServerExchange;
import io.modelcontextprotocol.spec.McpSchema;
import jakarta.annotation.PostConstruct;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.util.*;
import java.util.function.BiFunction;

/**
 * MCP Server 核心配置
 * <p>
 * 将规则引擎的业务能力封装为 MCP Tools，注册到 McpSyncServer。
 * 通过 {@code rule.mcp.enabled=true}（默认）启用。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
@Slf4j
@Configuration
@ConditionalOnProperty(prefix = ConfigKeys.MCP_PREFIX, name = "enabled", havingValue = "true", matchIfMissing = true)

public class McpServerConfig {

    @Bean
    public RuleFlowExecuteToolHandler ruleFlowExecuteToolHandler(
            RuleFlowExcuteService ruleFlowExcuteService,
            ExcuteLogService excuteLogService,
            RuleFlowFileRegistrar fileRegistrar,
            FileAccessUrlHelper fileAccessUrlHelper,
            ExecutionPolicyService executionPolicyService,
            McpAuthorizer mcpAuthorizer) {
        return new RuleFlowExecuteToolHandler(ruleFlowExcuteService, excuteLogService, fileRegistrar,
                fileAccessUrlHelper, executionPolicyService, mcpAuthorizer);
    }

    @Bean
    public RuleFlowManageToolHandler ruleFlowManageToolHandler(
            RuleFlowService ruleFlowService,
            RuleFlowModelCacheManager ruleFlowModelCacheManager,
            McpAuthorizer mcpAuthorizer) {
        return new RuleFlowManageToolHandler(ruleFlowService, ruleFlowModelCacheManager, mcpAuthorizer);
    }

    @Bean
    public CredentialsToolHandler credentialsToolHandler(CredentialsService credentialsService) {
        return new CredentialsToolHandler(credentialsService);
    }

    @Bean
    public ExcuteLogToolHandler excuteLogToolHandler(
            ExcuteLogService excuteLogService,
            McpServerProperties mcpProperties,
            McpAuthorizer mcpAuthorizer) {
        return new ExcuteLogToolHandler(excuteLogService, mcpProperties, mcpAuthorizer);
    }

    @Bean
    public MetadataToolHandler metadataToolHandler() {
        return new MetadataToolHandler();
    }

    @Bean
    public ChatFileToolHandler chatFileToolHandler(
            ChatAttachmentRepository chatAttachmentRepository,
            RuleProperties ruleProperties) {
        return new ChatFileToolHandler(chatAttachmentRepository, ruleProperties);
    }

    @Bean
    public ChatFileWriteToolHandler chatFileWriteToolHandler(
            FileWriteService fileWriteService,
            FileAccessUrlHelper fileAccessUrlHelper) {
        return new ChatFileWriteToolHandler(fileWriteService, fileAccessUrlHelper);
    }

    @Bean
    public FetchUrlToolHandler fetchUrlToolHandler(WebPageCacheService webPageCacheService) {
        return new FetchUrlToolHandler(webPageCacheService);
    }

    @Bean
    public CachedPageToolHandler cachedPageToolHandler(WebPageCacheService webPageCacheService) {
        return new CachedPageToolHandler(webPageCacheService);
    }

    @Bean
    public MessageToolHandler messageToolHandler(MessageChannelService messageChannelService) {
        return new MessageToolHandler(messageChannelService);
    }

    @Bean
    @ConditionalOnProperty(prefix = ConfigKeys.KNOWLEDGE_PREFIX, name = "enabled", havingValue = "true", matchIfMissing = true)
    public SearchKnowledgeToolHandler searchKnowledgeToolHandler(
            cn.xjbpm.rule.service.knowledge.KnowledgeBaseService knowledgeBaseService,
            cn.xjbpm.rule.properties.KnowledgeProperties knowledgeProperties,
            McpAuthorizer mcpAuthorizer) {
        return new SearchKnowledgeToolHandler(knowledgeBaseService, knowledgeProperties, mcpAuthorizer);
    }

    /**
     * 站点工具 - 对话中创建站点并写入静态网页文件
     */
    @Bean
    public SiteToolHandler siteToolHandler(
            cn.xjbpm.rule.service.SiteService siteService,
            cn.xjbpm.rule.service.SiteFileService siteFileService) {
        return new SiteToolHandler(siteService, siteFileService);
    }

    /**
     * 站点数据工具 - 定义收集表单、查记录与统计
     */
    @Bean
    public SiteDataToolHandler siteDataToolHandler(
            cn.xjbpm.rule.service.SiteService siteService,
            cn.xjbpm.rule.service.SiteFormService siteFormService,
            cn.xjbpm.rule.service.SiteDataService siteDataService,
            cn.xjbpm.rule.service.FileAccessUrlHelper fileAccessUrlHelper,
            com.fasterxml.jackson.databind.ObjectMapper objectMapper) {
        return new SiteDataToolHandler(siteService, siteFormService, siteDataService, fileAccessUrlHelper, objectMapper);
    }

    /**
     * 文件下载工具 - 从外部 URL 下载文件保存到站点或聊天附件
     */
    @Bean
    public FileDownloadToolHandler fileDownloadToolHandler(
            cn.xjbpm.rule.service.SiteService siteService,
            cn.xjbpm.rule.service.SiteFileService siteFileService,
            cn.xjbpm.rule.service.ChatFileAttachmentService chatFileAttachmentService,
            cn.xjbpm.rule.service.AttachmentAccessService attachmentAccessService,
            FileAccessUrlHelper fileAccessUrlHelper,
            cn.xjbpm.rule.properties.SiteProperties siteProperties) {
        return new FileDownloadToolHandler(siteService, siteFileService, chatFileAttachmentService,
                attachmentAccessService, fileAccessUrlHelper, siteProperties);
    }

    @Bean
    public McpToolRegistrar mcpToolRegistrar(
            McpSyncServer mcpSyncServer,
            RuleFlowExecuteToolHandler executeHandler,
            RuleFlowManageToolHandler manageHandler,
            ExcuteLogToolHandler logHandler,
            @org.springframework.beans.factory.annotation.Autowired(required = false) SearchKnowledgeToolHandler searchKnowledgeHandler,
            McpServerProperties properties,
            cn.xjbpm.rule.properties.KnowledgeProperties knowledgeProperties) {
        return new McpToolRegistrar(mcpSyncServer, executeHandler, manageHandler, logHandler,
                searchKnowledgeHandler, properties, knowledgeProperties);
    }

    /**
     * 对外仅暴露规则流执行、规则流管理、执行日志、知识库四类工具；
     * 其余工具（凭据、文件、消息、站点、OCR 等）只在 AgentX 内部使用。
     */
    static class McpToolRegistrar {

        private final McpSyncServer mcpSyncServer;
        private final McpServerProperties properties;
        private final Map<String, BiFunction<McpSyncServerExchange, Map<String, Object>, McpSchema.CallToolResult>> handlerMap;
        private final boolean knowledgeEnabled;

        McpToolRegistrar(McpSyncServer mcpSyncServer,
                         RuleFlowExecuteToolHandler executeHandler,
                         RuleFlowManageToolHandler manageHandler,
                         ExcuteLogToolHandler logHandler,
                         SearchKnowledgeToolHandler searchKnowledgeHandler,
                         McpServerProperties properties,
                         cn.xjbpm.rule.properties.KnowledgeProperties knowledgeProperties) {
            this.mcpSyncServer = mcpSyncServer;
            this.properties = properties;
            this.knowledgeEnabled = knowledgeProperties.isEnabled();

            handlerMap = new LinkedHashMap<>();
            handlerMap.put(ToolNames.EXECUTE_RULEFLOW, executeHandler::executeRuleFlow);
            handlerMap.put(ToolNames.QUERY_RULEFLOW_RESULT, executeHandler::queryResult);
            handlerMap.put(ToolNames.RETRY_RULEFLOW, executeHandler::retryFlow);
            handlerMap.put(ToolNames.LIST_RULEFLOWS, manageHandler::listRuleFlows);
            handlerMap.put(ToolNames.GET_RULEFLOW_DEFINITION, manageHandler::getRuleFlowDefinition);
            handlerMap.put(ToolNames.DEPLOY_RULEFLOW, manageHandler::deployRuleFlow);
            handlerMap.put(ToolNames.DISABLE_RULEFLOW, manageHandler::disableRuleFlow);
            handlerMap.put(ToolNames.VALIDATE_RULEFLOW_JSON, manageHandler::validateRuleFlowJson);
            handlerMap.put(ToolNames.QUERY_EXECUTE_LOGS, logHandler::queryLogs);
            handlerMap.put(ToolNames.GET_EXECUTE_LOG_DETAIL, logHandler::getLogDetail);
            if (knowledgeEnabled && searchKnowledgeHandler != null) {
                handlerMap.put(ToolNames.SEARCH_KNOWLEDGE, searchKnowledgeHandler::searchKnowledge);
                handlerMap.put(ToolNames.LIST_KNOWLEDGE_BASES, searchKnowledgeHandler::listKnowledgeBases);
            }
        }

        @PostConstruct
        public void registerTools() {
            List<McpServerFeatures.SyncToolSpecification> tools = new ArrayList<>();

            for (RuleFlowToolDefinitions.ToolDef def : RuleFlowToolDefinitions.allDefinitions(knowledgeEnabled)) {
                if (!RuleFlowToolDefinitions.MCP_EXPOSED_TOOLS.contains(def.name())) {
                    continue;
                }
                if (!properties.isExecuteEnabled() && RuleFlowToolDefinitions.EXECUTE_TOOLS.contains(def.name())) {
                    continue;
                }

                var handler = handlerMap.get(def.name());
                if (handler == null) {
                    log.warn("未找到工具处理器: {}", def.name());
                    continue;
                }

                McpSchema.JsonSchema inputSchema = new McpSchema.JsonSchema(
                        "object", def.properties(), def.required(), false, Map.of(), Map.of()
                );
                McpSchema.Tool toolDef = new McpSchema.Tool(
                        def.name(), null, def.description(), inputSchema, Map.of(), null, Map.of()
                );
                tools.add(new McpServerFeatures.SyncToolSpecification(toolDef, handler));
            }

            for (McpServerFeatures.SyncToolSpecification toolSpec : tools) {
                mcpSyncServer.addTool(toolSpec);
            }

            log.info("MCP Server 注册完成，共注册 {} 个内置 Tools (knowledgeEnabled={})", tools.size(), knowledgeEnabled);
        }
    }
}
