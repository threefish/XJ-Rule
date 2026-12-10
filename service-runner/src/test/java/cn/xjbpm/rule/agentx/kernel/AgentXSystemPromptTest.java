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
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 主提示词分段：可维护区段随配置变化，用户/时间、安全底线、记忆与停用说明固定拼接。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
class AgentXSystemPromptTest {

    @Test
    void defaultPromptKeepsFixedSectionsAndBaseline() {
        String prompt = AgentXSystemPrompt.build("alice", "\n\n已知记忆（历史会话沉淀）：\n- 偏好中文", true);

        assertTrue(prompt.contains(MainAgentProfile.DEFAULT_IDENTITY));
        assertTrue(prompt.contains("当前用户：alice"));
        assertTrue(prompt.contains("时间语义：「当前时间」是本轮基准"));
        assertTrue(prompt.contains("## 安全底线\n1. 结论必须来自真实的工具调用结果"));
        assertTrue(prompt.contains("## 规则\n" + MainAgentProfile.DEFAULT_BUSINESS_RULES));
        assertTrue(prompt.contains("\n## 子智能体\n" + MainAgentProfile.DEFAULT_DELEGATION_STRATEGY));
        assertTrue(prompt.contains("已知记忆"));
    }

    @Test
    void customProfileOverridesEditableSectionsOnly() {
        MainAgentProfile profile = new MainAgentProfile(
                "你是测试助手。", "1. 只回答测试问题。", "- 需要时委派给 explorer。");

        String prompt = AgentXSystemPrompt.build("bob", null, true, profile);

        assertTrue(prompt.contains("你是测试助手。"));
        assertTrue(prompt.contains("1. 只回答测试问题。"));
        assertTrue(prompt.contains("- 需要时委派给 explorer。"));
        assertFalse(prompt.contains(MainAgentProfile.DEFAULT_IDENTITY));
        assertTrue(prompt.contains("## 安全底线"), "安全底线不随配置变化");
        assertTrue(prompt.contains("时间语义"), "时间语义不随配置变化");
        assertTrue(prompt.contains("当前用户：bob"));
    }

    @Test
    void disabledSubagentsIgnoreDelegationStrategy() {
        MainAgentProfile profile = new MainAgentProfile("你是测试助手。", "1. 只回答测试问题。", "- 这段不应出现。");

        String prompt = AgentXSystemPrompt.build("bob", null, false, profile);

        assertTrue(prompt.contains("子智能体当前已禁用"));
        assertFalse(prompt.contains("这段不应出现"));
    }

    @Test
    void blankProfileFieldsFallBackToDefaults() {
        MainAgentProfile profile = new MainAgentProfile(" ", "", null);

        String prompt = AgentXSystemPrompt.build("bob", null, true, profile);

        assertTrue(prompt.contains(MainAgentProfile.DEFAULT_IDENTITY));
        assertTrue(prompt.contains(MainAgentProfile.DEFAULT_BUSINESS_RULES));
        assertTrue(prompt.contains(MainAgentProfile.DEFAULT_DELEGATION_STRATEGY));
    }
}
