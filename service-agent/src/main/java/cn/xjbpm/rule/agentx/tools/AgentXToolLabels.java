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
package cn.xjbpm.rule.agentx.tools;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * 工具中文短名：从工具描述派生，插件/外部 MCP 等动态工具随注册实时生效。
 * <p>
 * 平台内置工具的描述本身就是中文，取首个语义分句作为短名；
 * AgentScope 框架注入的工具描述为英文，无法派生，这里给出固定中文名。
 * 前端不再维护静态映射表，避免动态工具显示原始英文名。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
public final class AgentXToolLabels {

    /** 描述开头的来源标记，如 "[MCP:xxx] "，不属于短名内容 */
    private static final Pattern SOURCE_PREFIX = Pattern.compile("^\\s*(\\[[^\\]]*]\\s*)+");

    private static final Pattern CLAUSE_BREAK = Pattern.compile("[。；;，,：:（(\\n]");

    private static final int MAX_LABEL_LENGTH = 20;

    /** 框架注入工具（不经过 buildBundle，描述为英文） */
    private static final Map<String, String> FRAMEWORK_LABELS;

    static {
        Map<String, String> labels = new LinkedHashMap<>();
        labels.put("load_skill_through_path", "加载技能文件");
        labels.put("plan_enter", "进入计划模式");
        labels.put("plan_write", "更新计划");
        labels.put("plan_exit", "提交计划");
        labels.put("todo_write", "更新待办");
        labels.put("agent_spawn", "派生子智能体");
        labels.put("agent_send", "子智能体追加任务");
        labels.put("agent_list", "列出子智能体");
        labels.put("task_output", "读取任务结果");
        labels.put("task_list", "列出后台任务");
        labels.put("task_cancel", "取消后台任务");
        labels.put("wait_async_results", "等待异步结果");
        FRAMEWORK_LABELS = Map.copyOf(labels);
    }

    private AgentXToolLabels() {
    }

    /** 工具短名；描述为空时退回工具原始名。 */
    public static String label(String toolName, String description) {
        if (toolName == null || toolName.isBlank()) {
            return "";
        }
        String override = FRAMEWORK_LABELS.get(toolName);
        if (override != null) {
            return override;
        }
        String text = description == null ? "" : SOURCE_PREFIX.matcher(description.trim()).replaceFirst("");
        if (text.isBlank()) {
            return toolName;
        }
        String[] parts = CLAUSE_BREAK.split(text, 2);
        String clause = parts.length == 0 ? text : parts[0].trim();
        if (clause.length() < 2) {
            clause = text;
        }
        return clause.length() > MAX_LABEL_LENGTH ? clause.substring(0, MAX_LABEL_LENGTH) + "…" : clause;
    }

    public static Map<String, String> frameworkLabels() {
        return FRAMEWORK_LABELS;
    }
}
