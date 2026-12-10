/**
 * Copyright 2025 threefish.
 * <p>
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 * <p>
 * http://www.apache.org/licenses/LICENSE-2.0
 */
package cn.xjbpm.rule.mcp.prompt;

import cn.xjbpm.rule.constant.ConfigKeys;
import io.modelcontextprotocol.server.McpServerFeatures;
import io.modelcontextprotocol.server.McpSyncServer;
import io.modelcontextprotocol.spec.McpSchema;
import jakarta.annotation.PostConstruct;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Map;

/**
 * MCP Prompt 模板提供者
 * <p>
 * 注册预定义的提示词模板，帮助 AI 客户端更高效地使用规则引擎能力。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
@Slf4j
@Component
@RequiredArgsConstructor
@ConditionalOnProperty(prefix = ConfigKeys.MCP_PREFIX, name = "enabled", havingValue = "true", matchIfMissing = true)
public class McpPromptProvider {

    private final McpSyncServer mcpSyncServer;

    @PostConstruct
    public void registerPrompts() {

        // Prompt: 分析规则流执行结果
        mcpSyncServer.addPrompt(new McpServerFeatures.SyncPromptSpecification(
                new McpSchema.Prompt(
                        "analyze_ruleflow_execution",
                        "分析规则流执行结果，给出优化建议",
                        List.of(
                                new McpSchema.PromptArgument("logId", "执行日志ID", true)
                        )
                ),
                (exchange, request) -> {
                    String logId = request.arguments() != null
                            ? String.valueOf(request.arguments().getOrDefault("logId", "")) : "";
                    String userText = "请帮我分析规则流执行日志（ID: " + logId + "）的执行结果。"
                            + "请先使用 get_execute_log_detail 工具获取日志详情，然后："
                            + "1. 总结执行状态（成功/失败、耗时）\n"
                            + "2. 分析各节点的执行情况\n"
                            + "3. 如果有失败节点，分析可能的原因\n"
                            + "4. 给出优化建议";

                    return new McpSchema.GetPromptResult(
                            "分析规则流执行结果",
                            List.of(new McpSchema.PromptMessage(
                                    McpSchema.Role.USER,
                                    new McpSchema.TextContent(userText)
                            ))
                    );
                }
        ));

        // Prompt: 调试规则流
        mcpSyncServer.addPrompt(new McpServerFeatures.SyncPromptSpecification(
                new McpSchema.Prompt(
                        "debug_ruleflow",
                        "以调试模式执行规则流并分析每个节点的执行过程",
                        List.of(
                                new McpSchema.PromptArgument("key", "规则流编码", true),
                                new McpSchema.PromptArgument("variables", "输入变量（JSON格式）", false)
                        )
                ),
                (exchange, request) -> {
                    Map<String, Object> args = request.arguments();
                    String key = args != null ? args.getOrDefault("key", "").toString() : "";
                    String vars = args != null ? args.getOrDefault("variables", "{}").toString() : "{}";

                    String userText = "请以调试模式执行规则流（编码: " + key + "），输入变量为: " + vars + "。\n"
                            + "请使用 execute_ruleflow 工具（设置 debugMode=true），然后："
                            + "1. 列出每个节点的执行状态和耗时\n"
                            + "2. 分析条件分支的走向\n"
                            + "3. 检查是否有异常或性能瓶颈\n"
                            + "4. 给出调试结论";

                    return new McpSchema.GetPromptResult(
                            "调试规则流",
                            List.of(new McpSchema.PromptMessage(
                                    McpSchema.Role.USER,
                                    new McpSchema.TextContent(userText)
                            ))
                    );
                }
        ));

        // Prompt: 解释节点类型
        mcpSyncServer.addPrompt(new McpServerFeatures.SyncPromptSpecification(
                new McpSchema.Prompt(
                        "explain_node_type",
                        "解释指定节点类型的用途和使用场景",
                        List.of(
                                new McpSchema.PromptArgument("nodeType", "节点类型名称", true)
                        )
                ),
                (exchange, request) -> {
                    String nodeType = request.arguments() != null
                            ? request.arguments().getOrDefault("nodeType", "").toString() : "";

                    String userText = "请解释规则引擎中的 " + nodeType + " 节点类型："
                            + "1. 它的主要用途是什么\n"
                            + "2. 在什么场景下应该使用它\n"
                            + "3. 它需要哪些配置参数\n"
                            + "4. 给出一个使用示例";

                    return new McpSchema.GetPromptResult(
                            "解释节点类型",
                            List.of(new McpSchema.PromptMessage(
                                    McpSchema.Role.USER,
                                    new McpSchema.TextContent(userText)
                            ))
                    );
                }
        ));

        log.info("MCP Prompts 注册完成");
    }
}
