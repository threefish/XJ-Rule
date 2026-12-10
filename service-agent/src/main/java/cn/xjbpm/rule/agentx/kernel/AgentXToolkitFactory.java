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
import cn.xjbpm.rule.agentx.config.AgentXProperties;
import cn.xjbpm.rule.agentx.memory.AgentXMemoryService;
import cn.xjbpm.rule.agentx.schedule.AgentXRepeatTool;
import cn.xjbpm.rule.agentx.schedule.AgentXScheduleService;
import cn.xjbpm.rule.agentx.schedule.AgentXScheduleTools;
import cn.xjbpm.rule.agentx.schedule.AgentXWaitForTool;
import cn.xjbpm.rule.agentx.skill.AgentXSkillService;
import cn.xjbpm.rule.agentx.tools.artifact.AgentXDownloadFileTool;
import cn.xjbpm.rule.agentx.tools.artifact.AgentXWriteFileTool;
import cn.xjbpm.rule.agentx.tools.hitl.AgentXAskUserQuestionTool;
import cn.xjbpm.rule.agentx.tools.mcp.AgentXMcpToolCatalog;
import cn.xjbpm.rule.agentx.tools.message.AgentXMessageToolCatalog;
import cn.xjbpm.rule.agentx.tools.memory.AgentXMemoryDeleteTool;
import cn.xjbpm.rule.agentx.tools.memory.AgentXMemoryListTool;
import cn.xjbpm.rule.agentx.tools.memory.AgentXMemorySaveTool;
import cn.xjbpm.rule.agentx.tools.memory.AgentXMemorySearchTool;
import cn.xjbpm.rule.agentx.tools.platform.AgentXPlatformToolCatalog;
import cn.xjbpm.rule.agentx.tools.plugin.AgentXPluginToolCatalog;
import cn.xjbpm.rule.agentx.tools.ruleflow.AgentXRuleFlowToolCatalog;
import cn.xjbpm.rule.agentx.tools.site.AgentXSiteToolCatalog;
import cn.xjbpm.rule.agentx.tools.skill.AgentXListSkillsTool;
import cn.xjbpm.rule.agentx.tools.skill.AgentXReadSkillTool;
import cn.xjbpm.rule.constant.TimeFormats;
import cn.xjbpm.rule.constant.ToolNames;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.agentscope.core.tool.Toolkit;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 按请求组装工具集。
 * <p>
 * 已注册：时间、记忆、技能、文件产出、重复调用与等待/定时、平台工具（文件/网页/视觉/知识库/DB 查询）、
 * 规则流（执行/查询/日志）、站点、消息推送、管理员插件与外部 MCP。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class AgentXToolkitFactory {

    private static final DateTimeFormatter HUMAN = TimeFormats.DATE_TIME_FORMATTER;
    private static final String DEFAULT_ZONE = TimeFormats.ZONE_ASIA_SHANGHAI;

    private final ObjectMapper objectMapper;
    private final AgentXMemoryService memoryService;
    private final AgentXSkillService skillService;
    private final AgentXPlatformToolCatalog platformToolCatalog;
    private final AgentXRuleFlowToolCatalog ruleFlowToolCatalog;
    private final AgentXSiteToolCatalog siteToolCatalog;
    private final AgentXMessageToolCatalog messageToolCatalog;
    private final AgentXPluginToolCatalog pluginToolCatalog;
    private final AgentXMcpToolCatalog mcpToolCatalog;
    private final AgentXArtifactService artifactService;
    private final AgentXScheduleService scheduleService;
    private final AgentXProperties properties;

    public Toolkit build(AgentXToolContext context) {
        return buildBundle(context).toolkit();
    }

    /**
     * 组装工具集并记录每个目录的工具归属，供选择性审批面板分组展示。
     * <p>
     * 用注册前后差集归类，避免各工具目录再维护一份平行清单。
     */
    public Bundle buildBundle(AgentXToolContext context) {
        Toolkit toolkit = new Toolkit();
        Map<String, List<String>> groups = new LinkedHashMap<>();
        track(toolkit, groups, "基础工具", () -> {
            toolkit.registerAgentTool(new CurrentTimeTool(context, objectMapper));
            toolkit.registerAgentTool(new AgentXMemorySearchTool(context, memoryService, objectMapper));
            toolkit.registerAgentTool(new AgentXMemoryListTool(context, memoryService, objectMapper));
            toolkit.registerAgentTool(new AgentXMemorySaveTool(context, memoryService, objectMapper));
            toolkit.registerAgentTool(new AgentXMemoryDeleteTool(context, memoryService, objectMapper));
            toolkit.registerAgentTool(new AgentXListSkillsTool(context, skillService, objectMapper));
            toolkit.registerAgentTool(new AgentXReadSkillTool(context, skillService, objectMapper));
            toolkit.registerAgentTool(new AgentXWriteFileTool(context, artifactService, objectMapper));
            toolkit.registerAgentTool(new AgentXDownloadFileTool(context, artifactService, properties, objectMapper));
            toolkit.registerAgentTool(new AgentXAskUserQuestionTool());
            toolkit.registerAgentTool(new AgentXRepeatTool(context, properties, this, objectMapper));
            toolkit.registerAgentTool(new AgentXWaitForTool(context, properties, scheduleService, this));
            toolkit.registerAgentTool(new AgentXScheduleTools.ScheduleTaskTool(context, scheduleService, properties));
            toolkit.registerAgentTool(new AgentXScheduleTools.CancelScheduleTool(context, scheduleService));
            toolkit.registerAgentTool(new AgentXScheduleTools.ListSchedulesTool(context, scheduleService, objectMapper));
        });
        track(toolkit, groups, "平台工具", () -> platformToolCatalog.register(toolkit, context));
        track(toolkit, groups, "规则流", () -> ruleFlowToolCatalog.register(toolkit, context));
        track(toolkit, groups, "站点", () -> siteToolCatalog.register(toolkit, context));
        track(toolkit, groups, "消息推送", () -> messageToolCatalog.register(toolkit, context));
        track(toolkit, groups, "插件", () -> pluginToolCatalog.register(toolkit, context));
        track(toolkit, groups, "外部 MCP", () -> mcpToolCatalog.register(toolkit, context));
        return new Bundle(toolkit, groups);
    }

    private void track(Toolkit toolkit, Map<String, List<String>> groups, String label, Runnable registration) {
        Set<String> before = new LinkedHashSet<>(toolkit.getToolNames());
        registration.run();
        List<String> added = toolkit.getToolNames().stream()
                .filter(name -> !before.contains(name))
                .sorted()
                .toList();
        groups.put(label, added);
    }

    /** 工具集与按目录分组后的工具名；分组仅用于展示与默认审批集。 */
    public record Bundle(Toolkit toolkit, Map<String, List<String>> groups) {
    }

    /** 当前时间：模型不擅长自行推算日期，统一由工具给出。 */
    static final class CurrentTimeTool extends AgentXTool {

        private final ObjectMapper objectMapper;

        CurrentTimeTool(AgentXToolContext context, ObjectMapper objectMapper) {
            super(Spec.readOnly(ToolNames.GET_CURRENT_TIME,
                    "获取当前日期与时间。需要知道今天是几号、星期几或精确时刻时调用。",
                    Map.of("type", "object",
                            "properties", Map.of(
                                    "timezone", Map.of(
                                            "type", "string",
                                            "description", "IANA 时区，如 Asia/Shanghai，缺省 Asia/Shanghai")))), context);
            this.objectMapper = objectMapper;
        }

        @Override
        protected String execute(Map<String, Object> input) {
            Object raw = input == null ? null : input.get("timezone");
            String zoneId = raw == null || raw.toString().isBlank() ? DEFAULT_ZONE : raw.toString().trim();
            ZoneId zone;
            try {
                zone = ZoneId.of(zoneId);
            } catch (Exception e) {
                throw new IllegalArgumentException("未知时区: " + zoneId);
            }
            ZonedDateTime now = ZonedDateTime.now(zone);
            Map<String, Object> result = new LinkedHashMap<>();
            result.put("iso", now.format(DateTimeFormatter.ISO_OFFSET_DATE_TIME));
            result.put("human", now.format(HUMAN));
            result.put("weekday", now.getDayOfWeek().getValue());
            result.put("timezone", zone.getId());
            result.put("epochMillis", now.toInstant().toEpochMilli());
            try {
                return objectMapper.writeValueAsString(result);
            } catch (Exception e) {
                return now.format(DateTimeFormatter.ISO_OFFSET_DATE_TIME);
            }
        }
    }
}
