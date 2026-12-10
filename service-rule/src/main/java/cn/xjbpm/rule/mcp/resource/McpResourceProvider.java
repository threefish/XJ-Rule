/**
 * Copyright 2025 threefish.
 * <p>
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 * <p>
 * http://www.apache.org/licenses/LICENSE-2.0
 */
package cn.xjbpm.rule.mcp.resource;

import cn.xjbpm.rule.constant.ConfigKeys;
import cn.xjbpm.rule.engine.definition.model.enums.NodeType;
import cn.xjbpm.rule.mcp.config.McpServerProperties;
import cn.xjbpm.rule.service.RuleFlowService;
import cn.xjbpm.rule.vo.RuleFlowVO;
import cn.xjbpm.rule.utils.FileMimeTypes;
import io.modelcontextprotocol.server.McpServerFeatures;
import io.modelcontextprotocol.server.McpSyncServer;
import io.modelcontextprotocol.spec.McpSchema;
import jakarta.annotation.PostConstruct;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * MCP Resource 提供者
 * <p>
 * 注册可被 AI 客户端读取的资源（规则流定义、节点类型元数据等）。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
@Slf4j
@Component
@RequiredArgsConstructor
@ConditionalOnProperty(prefix = ConfigKeys.MCP_PREFIX, name = "enabled", havingValue = "true", matchIfMissing = true)
public class McpResourceProvider {

    private final McpSyncServer mcpSyncServer;
    private final RuleFlowService ruleFlowService;
    private final McpServerProperties mcpProperties;

    @PostConstruct
    public void registerResources() {
        // 资源: 节点类型元数据
        mcpSyncServer.addResource(new McpServerFeatures.SyncResourceSpecification(
                new McpSchema.Resource(
                        "ruleflow://node-types",
                        "节点类型元数据",
                        "规则引擎支持的所有节点类型列表",
                        null, null
                ),
                (exchange, request) -> {
                    var nodeTypes = Arrays.stream(NodeType.values())
                            .map(nt -> Map.of(
                                    "name", nt.name(),
                                    "nodeClass", nt.getNodeClass().getSimpleName(),
                                    "behaviorClass", nt.getBehaviorClass().getSimpleName()
                            ))
                            .collect(Collectors.toList());
                    String json = cn.xjbpm.rule.common.utils.JsonUtils.obj2Json(nodeTypes);
                    return new McpSchema.ReadResourceResult(
                            List.of(new McpSchema.TextResourceContents(
                                    "ruleflow://node-types",
                                    FileMimeTypes.JSON,
                                    json
                            ))
                    );
                }
        ));

        log.info("MCP Resources 注册完成");
    }
}
