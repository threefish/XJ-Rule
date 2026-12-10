/**
 * Copyright 2025 threefish.
 * <p>
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 * <p>
 * http://www.apache.org/licenses/LICENSE-2.0
 * <p>
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package cn.xjbpm.rule.agentx.subagent;

import cn.xjbpm.rule.agentx.config.AgentXProperties;
import cn.xjbpm.rule.agentx.kernel.AgentXToolkitFactory;
import cn.xjbpm.rule.agentx.permission.AgentXPermissionMode;
import cn.xjbpm.rule.agentx.permission.AgentXPermissionPolicy;
import cn.xjbpm.rule.repository.SubagentDefinitionRepository;
import cn.xjbpm.rule.repository.entity.SubagentDefinitionEntity;
import io.agentscope.core.tool.AgentTool;
import io.agentscope.harness.agent.subagent.SubagentDeclaration;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * 把管理页的子智能体定义映射为框架声明。
 * <p>
 * 每轮构建 Agent 时重新读取数据库：保存后下一轮自动生效，不需要缓存。{@code toolScope}
 * 是唯一授权来源——显式选择集合与当前真实工具集取交集，未选中的工具不会出现在子代理的
 * 工具 schema 与提示词里，直接减少子代理上下文。
 * <p>
 * 写权限分两档：{@code allowWrite=true} 时产出工具（write_file / download_file）在任何权限模式下
 * 都保留，其余写工具仍需父会话「完全放行」。产出工具只写当前会话的产出目录，不触碰业务数据。
 * <p>
 * 框架内置的 {@code general-purpose} 无法从列表中移除（declaration 为 null 且总是注册），
 * 因此追加一个同名 {@code hidden + PRIMARY} 声明覆盖其工厂与声明表，让 spawn 明确报
 * “PRIMARY-only”；{@code hidden} 同时把它从父提示词的子代理清单里过滤掉。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class AgentXSubagentCatalog {

    private static final int MIN_TURNS = 1;
    private static final int MAX_TURNS = 20;

    private final AgentXProperties properties;
    private final SubagentDefinitionRepository repository;

    /** 声明集合 + 是否存在至少一个可调度子代理（决定系统提示词开关）。 */
    public record Result(List<SubagentDeclaration> declarations, boolean hasSpawnable) {
    }

    /**
     * @param bundle     本轮真实工具集
     * @param permission 本轮生效的权限策略；null 按 AUTO 处理
     */
    public Result declarations(AgentXToolkitFactory.Bundle bundle, AgentXPermissionPolicy permission) {
        List<SubagentDeclaration> declarations = new ArrayList<>();
        boolean spawnable = false;
        if (properties.getSubagent().isEnabled()) {
            Set<String> available = new LinkedHashSet<>(bundle.toolkit().getToolNames());
            AgentXPermissionMode mode = permission == null ? AgentXPermissionMode.AUTO : permission.mode();
            for (SubagentDefinitionEntity entity : repository.findByEnabledTrueOrderBySortOrderAscIdAsc()) {
                SubagentDeclaration declaration = toDeclaration(entity, bundle, available, mode);
                if (declaration != null) {
                    declarations.add(declaration);
                    spawnable = true;
                }
            }
        } else {
            log.debug("子智能体总开关关闭，本轮只注册 general-purpose 拦截声明");
        }
        declarations.add(generalPurposeBlocker());
        return new Result(List.copyOf(declarations), spawnable);
    }

    private SubagentDeclaration toDeclaration(SubagentDefinitionEntity entity,
                                              AgentXToolkitFactory.Bundle bundle,
                                              Set<String> available,
                                              AgentXPermissionMode mode) {
        if (entity.getAgentKey() == null || entity.getAgentKey().isBlank()
                || entity.getDescription() == null || entity.getDescription().isBlank()
                || entity.getBody() == null || entity.getBody().isBlank()) {
            log.warn("子智能体定义缺少标识/说明/正文，已跳过: id={}, key={}",
                    entity.getId(), entity.getAgentKey());
            return null;
        }
        List<String> selected = SubagentDefinitionService.parseTools(entity.getToolScope());
        if (selected.isEmpty()) {
            log.warn("子智能体定义工具范围为空，已跳过: key={}", entity.getAgentKey());
            return null;
        }
        LinkedHashSet<String> tools = new LinkedHashSet<>();
        for (String name : selected) {
            if (SubagentToolPolicy.excluded(name)) {
                log.warn("子智能体工具范围包含不可授予的工具，已忽略: key={}, tool={}",
                        entity.getAgentKey(), name);
                continue;
            }
            if (!available.contains(name)) {
                log.warn("子智能体选择的工具当前不可用，已忽略: key={}, tool={}",
                        entity.getAgentKey(), name);
                continue;
            }
            tools.add(name);
        }
        boolean allowWrite = Boolean.TRUE.equals(entity.getAllowWrite());
        boolean fullAccess = mode == AgentXPermissionMode.FULL;
        if (!allowWrite) {
            tools.removeIf(name -> !isReadOnly(bundle, name));
        } else if (!fullAccess) {
            // 产出工具不写业务数据，允许在默认审批下交付文件；其余写工具仍要求完全放行
            tools.removeIf(name -> !isReadOnly(bundle, name) && !SubagentToolPolicy.artifact(name));
        }
        if (tools.isEmpty()) {
            log.warn("子智能体过滤后没有可用工具，已跳过: key={}, allowWrite={}, mode={}",
                    entity.getAgentKey(), entity.getAllowWrite(), mode);
            return null;
        }
        int steps = clampTurns(entity.getMaxTurns());
        log.debug("生成子智能体声明: key={}, tools={}, steps={}, allowWrite={}, mode={}",
                entity.getAgentKey(), tools.size(), steps, allowWrite, mode);
        return SubagentDeclaration.builder()
                .name(entity.getAgentKey())
                .description(entity.getDescription())
                .inlineAgentsBody(entity.getBody())
                .tools(List.copyOf(tools))
                .steps(steps)
                .mode(SubagentDeclaration.Mode.SUBAGENT)
                .hidden(false)
                .inheritParentPermissions(true)
                .exposeToUser(false)
                .build();
    }

    /**
     * 非只读判定与权限引擎一致：外部 MCP 工具没有 AgentTool 包装，按写工具处理。
     */
    private boolean isReadOnly(AgentXToolkitFactory.Bundle bundle, String toolName) {
        AgentTool tool = bundle.toolkit().getTool(toolName);
        return tool != null && tool.isReadOnly();
    }

    private int clampTurns(Integer raw) {
        int turns = raw == null ? 8 : raw;
        return Math.max(MIN_TURNS, Math.min(MAX_TURNS, turns));
    }

    private SubagentDeclaration generalPurposeBlocker() {
        return SubagentDeclaration.builder()
                .name(SubagentDefinitionEntity.KEY_GENERAL_PURPOSE)
                .description("系统保留：已禁用，不能作为子智能体调度")
                .hidden(true)
                .mode(SubagentDeclaration.Mode.PRIMARY)
                .build();
    }
}
