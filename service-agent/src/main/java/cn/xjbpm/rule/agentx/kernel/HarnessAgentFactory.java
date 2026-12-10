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
package cn.xjbpm.rule.agentx.kernel;

import cn.xjbpm.rule.agentx.artifact.AgentXArtifactService;
import cn.xjbpm.rule.agentx.compaction.AgentXCompactionMiddleware;
import cn.xjbpm.rule.agentx.compaction.AgentXCompactionService;
import cn.xjbpm.rule.agentx.config.AgentXBeans;
import cn.xjbpm.rule.agentx.config.AgentXProperties;
import cn.xjbpm.rule.agentx.mainagent.MainAgentDefinitionService;
import cn.xjbpm.rule.agentx.memory.AgentXMemoryInjector;
import cn.xjbpm.rule.agentx.permission.AgentXPermissionPolicy;
import cn.xjbpm.rule.agentx.plan.AgentXPlanExitGuard;
import cn.xjbpm.rule.agentx.skill.AgentXSkillBridge;
import cn.xjbpm.rule.agentx.skill.AgentXSkillItem;
import cn.xjbpm.rule.agentx.skill.AgentXSkillService;
import cn.xjbpm.rule.agentx.stream.AgentXEventPublisher;
import cn.xjbpm.rule.agentx.stream.AgentXEventType;
import cn.xjbpm.rule.agentx.stream.AgentXRunContext;
import cn.xjbpm.rule.agentx.subagent.AgentXSubagentCatalog;
import cn.xjbpm.rule.repository.entity.AgentXSessionEntity;
import cn.xjbpm.rule.service.llm.LlmBillingSubject;
import cn.xjbpm.rule.service.llm.LlmQuotaService;
import cn.xjbpm.rule.service.llm.LlmUsageRecorder;
import io.agentscope.core.model.Model;
import io.agentscope.core.skill.SkillFilter;
import io.agentscope.core.state.InMemoryAgentStateStore;
import io.agentscope.extensions.jdbc.JdbcDistributedStore;
import io.agentscope.harness.agent.HarnessAgent;
import io.agentscope.harness.agent.filesystem.spec.RemoteFilesystemSpec;
import io.agentscope.harness.agent.memory.compaction.CompactionConfig;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Consumer;

/**
 * 按请求构建 HarnessAgent。
 * <p>
 * 每次请求新建、用完 {@code close()}：框架实例持有会话级中间件与模型客户端，跨请求复用会
 * 把不同用户的状态混在一个实例上；会话上下文的连续性由同一 {@code (userId, sessionId)}
 * 对应的状态存储保证，而不是实例本身。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class HarnessAgentFactory {

    private final AgentXModelFactory modelFactory;
    private final AgentXToolkitFactory toolkitFactory;
    private final AgentXMemoryInjector memoryInjector;
    private final AgentXSubagentCatalog subagentCatalog;
    private final AgentXSkillBridge skillBridge;
    private final AgentXSkillService skillService;
    private final AgentXBeans beans;
    private final AgentXProperties properties;
    private final AgentXEventPublisher eventPublisher;
    private final AgentXArtifactService artifactService;
    private final AgentXCompactionService compactionService;
    private final MainAgentDefinitionService mainAgentDefinitionService;
    private final LlmQuotaService quotaService;
    private final LlmUsageRecorder usageRecorder;

    public HarnessAgent create(AgentXSessionEntity session, AgentXToolContext toolContext, String userMessage) {
        return create(session, toolContext, userMessage, null, null);
    }

    /**
     * @param breakdownSink 模型发请求前接收上下文分项估算；传 null 表示不需要计量
     * @param runContext    本轮运行时上下文；非空时注册插话中间件
     */
    public HarnessAgent create(AgentXSessionEntity session, AgentXToolContext toolContext, String userMessage,
                               Consumer<AgentXContextBreakdown.Estimate> breakdownSink,
                               AgentXRunContext runContext) {
        return create(session, toolContext, userMessage, breakdownSink, runContext, null);
    }

    /**
     * @param permission 本轮权限策略；null 表示从会话当前策略解析（新回合）；恢复挂起轮次时传轮次快照
     */
    public HarnessAgent create(AgentXSessionEntity session, AgentXToolContext toolContext, String userMessage,
                               Consumer<AgentXContextBreakdown.Estimate> breakdownSink,
                               AgentXRunContext runContext, AgentXPermissionPolicy permission) {
        Model model = modelFactory.create(session);
        if (breakdownSink != null) {
            model = new AgentXMeasuredModel(model, breakdownSink);
        }
        if (runContext != null) {
            model = new AgentXRetryingModel(model,
                    properties.getModelMaxAttempts(),
                    properties.getModelRetryInitialBackoffMs(),
                    properties.getModelRetryMaxBackoffMs(),
                    notice -> emitRetry(session, runContext, notice));
        }
        LlmBillingSubject billing = runContext == null ? null : runContext.getBillingSubject();
        if (billing != null) {
            AgentXModelFactory.ModelIdentity identity = modelFactory.identity(session);
            model = new AgentXBillingModel(model, billing,
                    identity == null ? session.getProviderId() : identity.providerId(),
                    identity == null ? null : identity.providerName(),
                    identity == null ? session.getModel() : identity.modelId(),
                    quotaService, usageRecorder, true);
        }

        String username = toolContext.snapshot().user() == null
                ? null : toolContext.snapshot().user().username();
        // 技能管理 → AgentX 技能目录：让提示词技能索引与 list_skills/read_skill 同源
        skillBridge.syncUser(username);
        Path workspace = beans.userWorkspace(username);
        String memorySection = memoryInjector.buildSection(username, userMessage);
        AgentXToolkitFactory.Bundle bundle = toolkitFactory.buildBundle(toolContext);
        // 权限策略先解析，子代理声明需要据此决定是否放开写工具
        AgentXPermissionPolicy effectivePermission = permission != null ? permission
                : AgentXPermissionPolicy.resolve(null, session.getPermissionMode(),
                session.getPermissionToolsJson());
        AgentXSubagentCatalog.Result subagents = subagentCatalog.declarations(bundle, effectivePermission);

        MainAgentDefinitionService.Resolved mainAgent =
                mainAgentDefinitionService.resolve(session.getMainAgentId());
        if (runContext != null) {
            runContext.setMainAgent(mainAgent.id(), mainAgent.name());
        }

        HarnessAgent.Builder builder = HarnessAgent.builder()
                .name("agentx")
                .sysPrompt(AgentXSystemPrompt.build(username, memorySection, subagents.hasSpawnable(),
                        mainAgent.profile()))
                .model(model)
                .toolkit(bundle.toolkit())
                .workspace(workspace)
                .projectGlobalSkillsDir(beans.globalSkillsDir())
                .enablePlanMode(true)
                .enableTaskList()
                .subagents(subagents.declarations())
                // 内层静默重试关闭：重试统一由 AgentXRetryingModel 负责，才能上报进度并守住「已输出不重试」
                .maxRetries(1)
                .maxIters(properties.getMaxIters())
                .disableMemoryTools()
                .disableMemoryHooks()
                .disableFilesystemTools()
                .disableShellTool()
                .disableWebTools()
                // 框架压缩只作溢出兜底：触发阈值拉到不可能达到，正常压缩由 AgentXCompactionMiddleware 决定
                .compaction(CompactionConfig.builder()
                        .triggerMessages(Integer.MAX_VALUE)
                        .triggerTokens(Integer.MAX_VALUE)
                        .keepMessages(properties.getCompaction().getKeepMessages())
                        .keepTokens(0)
                        .flushBeforeCompact(false)
                        .offloadBeforeCompact(false)
                        .prune(null)
                        .build())
                // 没有计划文件就不放 plan_exit 进入人工确认，保证用户先看到计划再决定是否执行
                .middleware(new AgentXPlanExitGuard(sessionId ->
                        artifactService.latestPlan(sessionId).isPresent()));

        if (runContext != null) {
            builder.middleware(new AgentXInterjectionMiddleware(runContext, eventPublisher));
            if (compactionService.enabled()) {
                builder.middleware(new AgentXCompactionMiddleware(session, runContext, compactionService));
            }
        }

        Optional<JdbcDistributedStore> store = beans.distributedStore();
        if (store.isPresent()) {
            builder.distributedStore(store.get())
                    .filesystem(new RemoteFilesystemSpec());
        } else {
            builder.stateStore(new InMemoryAgentStateStore());
        }

        if (toolContext.selection().hasSkills()) {
            builder.skillFilter(SkillFilter.only(skillFilterNames(username, toolContext.selection().skills())));
        }

        HarnessAgent agent = builder.build();
        applyPermission(agent, session, effectivePermission, bundle);
        syncPlanMode(agent, session, toolContext.sessionId());
        log.debug("AgentX Agent 构建完成: sessionId={}, owner={}, model={}, distributed={}",
                session.getSessionId(), username, session.getModel(), store.isPresent());
        return agent;
    }

    /**
     * 应用会话权限策略。
     * <p>
     * 必须构建后替换：框架会把 permission context 持久化进 AgentState，后续加载时以持久化
     * 值为准，只在 Builder 上配置会被覆盖。计划模式在权限引擎之前拦截写工具，语义不受影响。
     */
    private void applyPermission(HarnessAgent agent, AgentXSessionEntity session,
                                 AgentXPermissionPolicy permission, AgentXToolkitFactory.Bundle bundle) {
        AgentXPermissionPolicy effective = permission != null ? permission
                : AgentXPermissionPolicy.resolve(null, session.getPermissionMode(),
                session.getPermissionToolsJson());
        try {
            agent.getDelegate().replacePermissionContext(session.getOwnerId(), session.getSessionId(),
                    effective.toContextState(writeToolNames(bundle), allToolNames(bundle)));
            log.debug("AgentX 权限策略应用: sessionId={}, policy={}",
                    session.getSessionId(), effective.describe());
        } catch (Exception e) {
            log.warn("AgentX 权限策略应用失败，本轮退回工具自检: sessionId={}, policy={}, reason={}",
                    session.getSessionId(), effective.describe(), e.getMessage());
        }
    }

    /** 默认写工具集：外部 MCP schema 工具没有 AgentTool 包装，按写工具处理。 */
    private List<String> writeToolNames(AgentXToolkitFactory.Bundle bundle) {
        return bundle.toolkit().getToolNames().stream()
                .filter(name -> {
                    io.agentscope.core.tool.AgentTool tool = bundle.toolkit().getTool(name);
                    return tool == null || !tool.isReadOnly();
                })
                .sorted()
                .toList();
    }

    /** 全部工具名，用于「每条工具都需审批」的旧路由口径映射。 */
    private List<String> allToolNames(AgentXToolkitFactory.Bundle bundle) {
        return bundle.toolkit().getToolNames().stream().sorted().toList();
    }

    /** 重试提示走瞬时事件：刷新后不重放，避免历史消息里残留「正在重试」。 */
    private void emitRetry(AgentXSessionEntity session, AgentXRunContext runContext,
                           AgentXRetryingModel.RetryNotice notice) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("turnId", runContext.getTurnId());
        payload.put("attempt", notice.attempt());
        payload.put("max", notice.max());
        payload.put("message", notice.message());
        eventPublisher.emit(session.getSessionId(), runContext.getTurnId(), AgentXEventType.RETRY, payload);
    }

    /** 内置技能在 UI 上标「自动生效」，收窄选择时也必须保留。 */
    private String[] skillFilterNames(String username, List<String> selected) {
        LinkedHashSet<String> names = new LinkedHashSet<>(selected);
        try {
            for (AgentXSkillItem item : skillService.list(username, AgentXSkillService.SCOPE_GLOBAL)) {
                if (Boolean.TRUE.equals(item.builtin())) {
                    names.add(item.name());
                }
            }
        } catch (Exception e) {
            log.warn("内置技能名单读取失败，仅使用本轮选择: owner={}, reason={}",
                    username, e.getMessage());
        }
        return names.toArray(String[]::new);
    }

    /** 会话表里的计划模式开关是唯一事实来源，构建后对齐框架状态。 */
    private void syncPlanMode(HarnessAgent agent, AgentXSessionEntity session, String sessionId) {
        String userId = session.getOwnerId();
        boolean wantPlan = Boolean.TRUE.equals(session.getPlanMode());
        try {
            boolean active = agent.isPlanModeActive(userId, sessionId);
            if (wantPlan && !active) {
                agent.enterPlanMode(userId, sessionId);
            } else if (!wantPlan && active) {
                agent.exitPlanMode(userId, sessionId);
            }
        } catch (Exception e) {
            log.warn("AgentX 计划模式同步失败: sessionId={}, wantPlan={}, reason={}",
                    sessionId, wantPlan, e.getMessage());
        }
    }
}
