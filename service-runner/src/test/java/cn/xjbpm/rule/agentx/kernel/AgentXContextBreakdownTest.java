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

import io.agentscope.core.message.Msg;
import io.agentscope.core.message.MsgRole;
import io.agentscope.core.model.ToolSchema;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * AgentXContextBreakdownTest服务
 *
 * @author 黄川 huchuc@vip.qq.com
 */
class AgentXContextBreakdownTest {

    private static final String SKILL_SECTION = """
            ## Available Skills

            <usage>
            Skills provide specialized capabilities.
            Load skill: load_skill_through_path(skillId="<skill-id>example_workspace</skill-id>", path="SKILL.md")
            </usage>

            <available_skills>

            <skill>
            <name>数据分析</name>
            <skill-id>data-analysis_workspace</skill-id>
            </skill>

            <skill>
            <name>站点管理</name>
            <skill-id>site-manager_workspace</skill-id>
            </skill>

            </available_skills>
            """;

    @Test
    void splitsSkillSectionAndCountsSkills() {
        String system = "你是星极规则引擎的智能助手。\n" + SKILL_SECTION;
        List<Msg> messages = List.of(
                Msg.builder().role(MsgRole.SYSTEM).textContent(system).build(),
                Msg.builder().role(MsgRole.USER).textContent("帮我分析一下最近的执行日志").build());
        List<ToolSchema> tools = List.of(ToolSchema.builder()
                .name("query_db")
                .description("执行只读 SQL 查询")
                .parameters(Map.of("type", "object", "properties", Map.of("sql", Map.of("type", "string"))))
                .build());

        AgentXContextBreakdown.Estimate estimate = AgentXContextBreakdown.analyze(messages, tools);

        assertEquals(2, estimate.skillCount());
        assertTrue(estimate.skills() > 0, "技能段应单独计量");
        assertTrue(estimate.system() > 0, "系统提示词应剔除技能段后仍大于 0");
        assertTrue(estimate.messages() > 0);
        assertTrue(estimate.tools() > 0);

        // 同一段系统提示词去掉技能段后，system 估算应与上面一致
        AgentXContextBreakdown.Estimate withoutSkills = AgentXContextBreakdown.analyze(
                List.of(Msg.builder().role(MsgRole.SYSTEM)
                        .textContent("你是星极规则引擎的智能助手。\n").build()), List.of());
        assertEquals(withoutSkills.system(), estimate.system());
        assertEquals(0, withoutSkills.skillCount());
    }

    @Test
    void systemWithoutSkillSectionCountsAsPromptOnly() {
        AgentXContextBreakdown.Estimate estimate = AgentXContextBreakdown.analyze(
                List.of(Msg.builder().role(MsgRole.SYSTEM).textContent("你是一个助手。").build()), List.of());

        assertEquals(0, estimate.skills());
        assertEquals(0, estimate.skillCount());
        assertTrue(estimate.system() > 0);
        assertEquals(0, estimate.tools());
    }

    @Test
    void breakdownAddsRemainderToOtherWhenActualIsLarger() {
        AgentXContextBreakdown.Estimate estimate =
                new AgentXContextBreakdown.Estimate(100, 200, 50, 150, 3);

        Map<String, Object> breakdown = estimate.toBreakdown(1000);

        assertEquals(100, breakdown.get("system"));
        assertEquals(200, breakdown.get("tools"));
        assertEquals(50, breakdown.get("skills"));
        assertEquals(150, breakdown.get("messages"));
        assertEquals(500, breakdown.get("other"));
    }

    @Test
    void breakdownScalesDownWhenEstimateExceedsActual() {
        AgentXContextBreakdown.Estimate estimate =
                new AgentXContextBreakdown.Estimate(100, 200, 50, 150, 0);

        Map<String, Object> breakdown = estimate.toBreakdown(250);

        assertEquals(0, breakdown.get("other"));
        assertEquals(250, sum(breakdown));
    }

    @Test
    void breakdownWithoutRealUsageKeepsEstimate() {
        AgentXContextBreakdown.Estimate estimate =
                new AgentXContextBreakdown.Estimate(10, 20, 30, 40, 5);

        Map<String, Object> breakdown = estimate.toBreakdown(0);

        assertEquals(10, breakdown.get("system"));
        assertEquals(20, breakdown.get("tools"));
        assertEquals(30, breakdown.get("skills"));
        assertEquals(40, breakdown.get("messages"));
        assertEquals(0, breakdown.get("other"));
    }

    private int sum(Map<String, Object> breakdown) {
        return breakdown.values().stream().mapToInt(value -> (Integer) value).sum();
    }
}
