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
package cn.xjbpm.rule.agentx.permission;

import cn.xjbpm.rule.constant.ToolNames;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.agentscope.core.permission.PermissionBehavior;
import io.agentscope.core.permission.PermissionContextState;
import io.agentscope.core.permission.PermissionMode;
import io.agentscope.core.permission.PermissionRule;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * 会话级权限策略：三档模式 + 选择性审批工具白名单。
 * <p>
 * 框架侧统一用 {@link PermissionMode#BYPASS} 放行，再按模式补 askRule：askRule 在权限引擎里
 * 先于 BYPASS 兜底判定，因此「自动审批」只需为 DDL 挂一条 askRule；「完全访问」不挂业务规则。
 * <p>
 * 例外：{@code plan_exit} 是计划模式的退出门禁，「是否开始执行」只能由用户点击确认，
 * 因此任何档位都强制挂 askRule——否则工具自身的 ASK 会落到 BYPASS 兜底被自动批准。
 * <p>
 * {@code extraTools} 与 {@code askAllTools} 仅用于外部路由（IM / 自动化）的旧审批口径映射，
 * 不落会话列，随轮次快照保存。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
public record AgentXPermissionPolicy(AgentXPermissionMode mode, List<String> approvalTools,
                                     List<String> extraTools, boolean askAllTools) {

    public static final String DDL_TOOL = ToolNames.EXECUTE_DB_DDL;
    /** 计划模式退出门禁：任何权限档位都必须由用户点击确认，见 {@link #toContextState}。 */
    public static final String PLAN_EXIT_TOOL = ToolNames.PLAN_EXIT;
    public static final String RULE_SOURCE = "agentx-session";

    private static final Pattern TOOL_NAME = Pattern.compile("^[A-Za-z0-9_.:-]{1,128}$");
    private static final int MAX_TOOLS = 200;
    private static final ObjectMapper MAPPER = new ObjectMapper();

    public AgentXPermissionPolicy {
        mode = mode == null ? AgentXPermissionMode.AUTO : mode;
        approvalTools = approvalTools == null ? null : normalize(approvalTools);
        extraTools = extraTools == null ? List.of() : normalize(extraTools);
    }

    public AgentXPermissionPolicy(AgentXPermissionMode mode, List<String> approvalTools) {
        this(mode, approvalTools, null, false);
    }

    public static AgentXPermissionPolicy defaultPolicy() {
        return new AgentXPermissionPolicy(AgentXPermissionMode.AUTO, null);
    }

    /**
     * 轮次快照优先，其次会话列；两者都缺失或非法时按 AUTO。
     * <p>
     * {@code sessionToolsJson} 为 null 表示“默认全部写工具”，{@code "[]"} 表示“仅 DDL”。
     */
    public static AgentXPermissionPolicy resolve(String turnPermissionJson,
                                                 String sessionMode, String sessionToolsJson) {
        AgentXPermissionPolicy snapshot = fromJson(turnPermissionJson);
        if (snapshot != null) {
            return snapshot;
        }
        return new AgentXPermissionPolicy(AgentXPermissionMode.parse(sessionMode),
                parseTools(sessionToolsJson));
    }

    /** 框架权限上下文：BYPASS + 按模式挂 askRule。 */
    public PermissionContextState toContextState(Collection<String> defaultWriteTools) {
        return toContextState(defaultWriteTools, defaultWriteTools);
    }

    /**
     * @param defaultWriteTools 默认写工具集：选择性审批未显式给列表时使用
     * @param allTools          全部工具名：{@code askAllTools} 时为每个工具挂 askRule
     */
    public PermissionContextState toContextState(Collection<String> defaultWriteTools,
                                                 Collection<String> allTools) {
        PermissionContextState.Builder builder = PermissionContextState.builder()
                .mode(PermissionMode.BYPASS);
        switch (mode) {
            case FULL -> {
                // 不挂业务规则，连 DDL 也放行
            }
            case AUTO -> addAskRule(builder, DDL_TOOL);
            case SELECTIVE -> {
                Set<String> tools = new LinkedHashSet<>();
                if (askAllTools) {
                    if (allTools != null) {
                        tools.addAll(allTools);
                    } else if (defaultWriteTools != null) {
                        tools.addAll(defaultWriteTools);
                    }
                } else if (approvalTools == null) {
                    if (defaultWriteTools != null) {
                        tools.addAll(defaultWriteTools);
                    }
                } else {
                    tools.addAll(approvalTools);
                }
                tools.addAll(extraTools);
                tools.add(DDL_TOOL);
                // 计划退出由下方无条件规则统一挂，避免重复
                tools.remove(PLAN_EXIT_TOOL);
                tools.forEach(tool -> addAskRule(builder, tool));
            }
        }
        // 计划退出必须由用户确认：PlanExitTool 自身的 ASK 在 BYPASS 模式下会被兜底放行
        addAskRule(builder, PLAN_EXIT_TOOL);
        return builder.build();
    }

    /** 会话列存储：null 保持 null（默认集），空集合存 "[]"（仅 DDL）。 */
    public String toolsJson() {
        if (approvalTools == null) {
            return null;
        }
        try {
            return MAPPER.writeValueAsString(approvalTools);
        } catch (Exception e) {
            throw new IllegalStateException("权限工具序列化失败: " + e.getMessage(), e);
        }
    }

    /** 轮次快照：写入 mode 与工具集，恢复时完全复刻。 */
    public String toJson() {
        try {
            com.fasterxml.jackson.databind.node.ObjectNode node = MAPPER.createObjectNode();
            node.put("mode", mode.name());
            if (approvalTools == null) {
                node.putNull("tools");
            } else {
                node.set("tools", MAPPER.valueToTree(approvalTools));
            }
            if (!extraTools.isEmpty()) {
                node.set("extra", MAPPER.valueToTree(extraTools));
            }
            if (askAllTools) {
                node.put("all", true);
            }
            return MAPPER.writeValueAsString(node);
        } catch (Exception e) {
            throw new IllegalStateException("权限策略序列化失败: " + e.getMessage(), e);
        }
    }

    /** 解析轮次快照；空/非法返回 null，由调用方退回会话列。 */
    public static AgentXPermissionPolicy fromJson(String json) {
        if (json == null || json.isBlank()) {
            return null;
        }
        try {
            JsonNode node = MAPPER.readTree(json);
            if (node == null || !node.isObject()) {
                return null;
            }
            AgentXPermissionMode parsed = AgentXPermissionMode.parse(node.path("mode").asText());
            List<String> tools = null;
            JsonNode toolsNode = node.get("tools");
            if (toolsNode != null && toolsNode.isArray()) {
                List<String> values = new ArrayList<>();
                toolsNode.forEach(item -> values.add(item.asText()));
                tools = values;
            }
            List<String> extra = null;
            JsonNode extraNode = node.get("extra");
            if (extraNode != null && extraNode.isArray()) {
                List<String> values = new ArrayList<>();
                extraNode.forEach(item -> values.add(item.asText()));
                extra = values;
            }
            return new AgentXPermissionPolicy(parsed, tools, extra, node.path("all").asBoolean(false));
        } catch (Exception e) {
            return null;
        }
    }

    /** 解析会话列工具集；null/非法返回 null（表示默认集）。 */
    public static List<String> parseTools(String json) {
        if (json == null || json.isBlank()) {
            return null;
        }
        try {
            JsonNode node = MAPPER.readTree(json);
            if (node == null || !node.isArray()) {
                return null;
            }
            List<String> values = new ArrayList<>();
            node.forEach(item -> values.add(item.asText()));
            return values;
        } catch (Exception e) {
            return null;
        }
    }

    /** 入参清洗：去空、去非法名、去重、限量；DDL 由上下文构建时强制加入，不在此处补。 */
    public static List<String> normalize(Collection<String> raw) {
        if (raw == null) {
            return null;
        }
        LinkedHashSet<String> normalized = new LinkedHashSet<>();
        for (String value : raw) {
            if (value == null) {
                continue;
            }
            String trimmed = value.trim();
            if (!TOOL_NAME.matcher(trimmed).matches()) {
                continue;
            }
            normalized.add(trimmed);
            if (normalized.size() >= MAX_TOOLS) {
                break;
            }
        }
        return List.copyOf(normalized);
    }

    private static void addAskRule(PermissionContextState.Builder builder, String toolName) {
        builder.addAskRule(toolName, new PermissionRule(toolName, null,
                PermissionBehavior.ASK, RULE_SOURCE));
    }

    public String describe() {
        return mode.name().toLowerCase(Locale.ROOT)
                + (askAllTools ? ":all" : approvalTools == null ? ":default" : ":" + approvalTools.size());
    }
}
