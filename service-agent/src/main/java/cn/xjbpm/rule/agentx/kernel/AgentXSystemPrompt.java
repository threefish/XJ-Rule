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

import cn.xjbpm.rule.agentx.mainagent.MainAgentProfile;
import cn.xjbpm.rule.constant.TimeFormats;

import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;

/**
 * 智能助手 系统提示词。
 * <p>
 * 提示词必须与 AgentScope 工具目录一一对应：工具集与协议不同，不能复用其他 AI 服务的
 * 提示词构建逻辑；计划模式与待办的使用说明由框架中间件自行注入，这里不重复。
 * <p>
 * 身份、业务规则与委派策略可由管理端维护；当前用户/时间、记忆段、安全底线与
 * 子智能体停用说明在此固定拼接，不随管理端配置变化。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
public final class AgentXSystemPrompt {

    private static final DateTimeFormatter DATE = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm EEEE");

    private static final String SAFETY_SECTION = """
            ## 安全底线
            1. 结论必须来自真实的工具调用结果；没有调用过的数据不要猜测，取不到就明确说明。
            """;

    private static final String SUBAGENT_DISABLED_SECTION = """

            ## 子智能体
            - 子智能体当前已禁用，不要调用 agent_spawn / agent_send / agent_list 或 task_* 工具。
            """;

    private AgentXSystemPrompt() {
    }

    public static String build(String username, String memorySection, boolean subagentEnabled) {
        return build(username, memorySection, subagentEnabled, MainAgentProfile.defaults());
    }

    public static String build(String username, String memorySection, boolean subagentEnabled,
                               MainAgentProfile profile) {
        MainAgentProfile effective = (profile == null ? MainAgentProfile.defaults() : profile).normalized();
        ZonedDateTime now = ZonedDateTime.now(ZoneId.of(TimeFormats.ZONE_ASIA_SHANGHAI));
        String prompt = """
                %s

                当前用户：%s
                当前时间：%s（Asia/Shanghai）
                时间语义：「当前时间」是本轮基准；历史消息里的时间标注只代表那条消息发出时，不能用来推算现在；需要秒级精度或跨时区时调用 get_current_time。

                %s
                ## 规则
                %s
                """.formatted(effective.identity(),
                username == null ? "未知用户" : username,
                now.format(DATE),
                SAFETY_SECTION,
                effective.businessRules());
        prompt = prompt + (subagentEnabled
                ? "\n## 子智能体\n" + effective.delegationStrategy() + "\n"
                : SUBAGENT_DISABLED_SECTION);
        return memorySection == null || memorySection.isBlank() ? prompt : prompt + memorySection;
    }
}
