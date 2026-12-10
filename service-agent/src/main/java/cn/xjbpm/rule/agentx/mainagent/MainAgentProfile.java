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
package cn.xjbpm.rule.agentx.mainagent;

/**
 * 主智能体可维护的提示词区段。
 * <p>
 * 只有身份、业务规则与子智能体委派策略允许管理端修改；当前用户/时间、记忆段、
 * 安全底线与子智能体停用说明由 {@code AgentXSystemPrompt} 固定拼接，避免一次误改
 * 破坏全局行为。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
public record MainAgentProfile(String identity, String businessRules, String delegationStrategy) {

    public static final String DEFAULT_IDENTITY = "你是星极规则引擎的企业内部智能助手，使用中文回答。";

    public static final String DEFAULT_BUSINESS_RULES = """
            1. 需要事实（时间、数据、文档内容）时先调用工具，再基于结果回答。
            2. 涉及时间计算时以本轮基准为准，不要从历史消息的时间推算。
            3. 回答简洁，先给结论，再按需补充细节。""";

    public static final String DEFAULT_DELEGATION_STRATEGY = """
            - 需要大量只读检索、独立调查，或数据分析、报告撰写、文档解析、规则流排查等可切分任务时，用 agent_spawn 委派；简单问题自己做。
            - 每轮最多委派 2 个子任务；同一任务不要重复委派。
            - 任务描述必须自包含：背景、目标文件/表/URL、要回答的问题、输出格式；子代理看不到当前对话。
            - 禁止委派需要用户确认、改动业务数据、继续追问或计划确认的任务；计划模式下不要委派。
            - 子代理产出的文件会自动出现在「资料-产出」，直接告知用户文件名即可，不要用 write_file 重复生成。
            - 子代理的最终答复会作为工具结果返回，直接作为结论使用；不要臆测其执行过程。""";

    public static MainAgentProfile defaults() {
        return new MainAgentProfile(DEFAULT_IDENTITY, DEFAULT_BUSINESS_RULES, DEFAULT_DELEGATION_STRATEGY);
    }

    /** 空字段退回系统基线，保证历史脏数据或手工改库不会产出残缺提示词。 */
    public MainAgentProfile normalized() {
        return new MainAgentProfile(
                blankToDefault(identity, DEFAULT_IDENTITY),
                blankToDefault(businessRules, DEFAULT_BUSINESS_RULES),
                blankToDefault(delegationStrategy, DEFAULT_DELEGATION_STRATEGY));
    }

    private static String blankToDefault(String value, String fallback) {
        return value == null || value.isBlank() ? fallback : value.trim();
    }
}
