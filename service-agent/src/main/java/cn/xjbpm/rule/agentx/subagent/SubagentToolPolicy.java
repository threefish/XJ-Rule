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

import cn.xjbpm.rule.constant.ToolNames;
import java.util.List;
import java.util.Set;

/**
 * 子智能体工具范围规则。
 * <p>
 * 管理面保存校验与运行期声明映射共用同一份排除清单，避免两处口径漂移。被排除的是
 * 「委派 / 交互挂起 / 计划 / 待办 / 定时」五类工具：子代理是一次性叶子执行者，
 * 拿到这些工具只会造成嵌套委派或让父回合被错误挂起。
 * <p>
 * 产出工具（write_file / download_file）单独标记：它们只写当前会话的产出目录，
 * 不改动业务数据，因此子代理开启写权限后即使父会话只是默认的自动审批也放行。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
public final class SubagentToolPolicy {

    /** 精确匹配的排除工具 */
    private static final Set<String> EXCLUDED = Set.of(
            // 委派与任务管理：子代理禁止再派生
            "agent_spawn", "agent_send", "agent_list",
            "task_output", "wait_async_results", "task_cancel", "task_list",
            // 交互与挂起：子代理没有人类对话通道
            "ask_user_question", ToolNames.WAIT_FOR, ToolNames.SEND_MESSAGE,
            // 长时间阻塞：重复调用由父回合执行，避免耗尽子代理的同步超时
            ToolNames.REPEAT_TOOL,
            // 定时任务
            "schedule_task", "cancel_schedule", "list_schedules");

    /** 文件产出工具：只影响当前会话的产出区，属于子代理的交付物入口 */
    public static final Set<String> ARTIFACT_TOOLS = Set.of(ToolNames.WRITE_FILE, ToolNames.DOWNLOAD_FILE);

    /** 前缀匹配的排除工具：计划模式与待办清单 */
    private static final List<String> EXCLUDED_PREFIXES = List.of("plan_", "todo_");

    private SubagentToolPolicy() {
    }

    public static boolean excluded(String toolName) {
        if (toolName == null || toolName.isBlank()) {
            return true;
        }
        String name = toolName.trim();
        if (EXCLUDED.contains(name)) {
            return true;
        }
        return EXCLUDED_PREFIXES.stream().anyMatch(name::startsWith);
    }

    public static boolean artifact(String toolName) {
        return toolName != null && ARTIFACT_TOOLS.contains(toolName.trim());
    }
}
