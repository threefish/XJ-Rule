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

import io.agentscope.core.permission.PermissionBehavior;
import io.agentscope.core.permission.PermissionContextState;
import io.agentscope.core.permission.PermissionMode;
import io.agentscope.core.permission.PermissionRule;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 三档权限策略：BYPASS 兜底 + 按模式挂 askRule，NULL 与 "[]" 语义区分，轮次快照优先。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
class AgentXPermissionPolicyTest {

    private static final List<String> DEFAULTS = List.of("execute_ruleflow", "memory_save");

    @Test
    void fullModeOnlyGatesPlanExit() {
        PermissionContextState state = new AgentXPermissionPolicy(AgentXPermissionMode.FULL, null)
                .toContextState(DEFAULTS);

        assertEquals(PermissionMode.BYPASS, state.getMode());
        assertEquals(Set.of(AgentXPermissionPolicy.PLAN_EXIT_TOOL), state.getAskRules().keySet(),
                "完全访问只保留计划退出门禁");
        assertTrue(state.getDenyRules().isEmpty());
        assertTrue(state.getAllowRules().isEmpty());
        assertFalse(state.isTrivial(), "非 DEFAULT 模式应进入完整权限引擎");
    }

    @Test
    void autoModeAsksForDdlAndPlanExit() {
        PermissionContextState state = new AgentXPermissionPolicy(AgentXPermissionMode.AUTO, null)
                .toContextState(DEFAULTS);

        assertEquals(PermissionMode.BYPASS, state.getMode());
        assertEquals(Set.of(AgentXPermissionPolicy.DDL_TOOL, AgentXPermissionPolicy.PLAN_EXIT_TOOL),
                state.getAskRules().keySet());
        PermissionRule rule = state.getAskRules().get(AgentXPermissionPolicy.DDL_TOOL).get(0);
        assertEquals(PermissionBehavior.ASK, rule.behavior());
        assertEquals(AgentXPermissionPolicy.RULE_SOURCE, rule.source());
        assertNull(rule.ruleContent(), "工具名级规则对所有调用生效");
    }

    @Test
    void planExitAlwaysRequiresConfirmation() {
        for (AgentXPermissionMode mode : AgentXPermissionMode.values()) {
            PermissionContextState state = new AgentXPermissionPolicy(mode, null)
                    .toContextState(DEFAULTS);
            assertEquals(1, state.getAskRules().get(AgentXPermissionPolicy.PLAN_EXIT_TOOL).size(),
                    mode + " 档位必须为 plan_exit 挂且只挂一条 askRule");
        }

        PermissionContextState selective = new AgentXPermissionPolicy(AgentXPermissionMode.SELECTIVE,
                List.of(AgentXPermissionPolicy.PLAN_EXIT_TOOL)).toContextState(DEFAULTS);
        assertEquals(1, selective.getAskRules().get(AgentXPermissionPolicy.PLAN_EXIT_TOOL).size(),
                "显式勾选 plan_exit 不应重复挂规则");
    }

    @Test
    void selectiveWithoutToolsUsesDefaultWriteTools() {
        PermissionContextState state = new AgentXPermissionPolicy(AgentXPermissionMode.SELECTIVE, null)
                .toContextState(DEFAULTS);

        assertEquals(Set.of("execute_ruleflow", "memory_save", AgentXPermissionPolicy.DDL_TOOL,
                        AgentXPermissionPolicy.PLAN_EXIT_TOOL), state.getAskRules().keySet());
    }

    @Test
    void selectiveExplicitListReplacesDefaultsAndKeepsDdl() {
        PermissionContextState state = new AgentXPermissionPolicy(AgentXPermissionMode.SELECTIVE,
                List.of("memory_save")).toContextState(DEFAULTS);

        assertEquals(Set.of("memory_save", AgentXPermissionPolicy.DDL_TOOL,
                AgentXPermissionPolicy.PLAN_EXIT_TOOL), state.getAskRules().keySet());
        assertFalse(state.getAskRules().containsKey("execute_ruleflow"),
                "显式列表不应再包含未勾选的默认写工具");
    }

    @Test
    void selectiveEmptyListMeansDdlOnly() {
        PermissionContextState state = new AgentXPermissionPolicy(AgentXPermissionMode.SELECTIVE,
                List.of()).toContextState(DEFAULTS);

        assertEquals(Set.of(AgentXPermissionPolicy.DDL_TOOL, AgentXPermissionPolicy.PLAN_EXIT_TOOL),
                state.getAskRules().keySet());

        PermissionContextState fromJson = AgentXPermissionPolicy.fromJson(
                        "{\"mode\":\"SELECTIVE\",\"tools\":[]}")
                .toContextState(DEFAULTS);
        assertEquals(Set.of(AgentXPermissionPolicy.DDL_TOOL, AgentXPermissionPolicy.PLAN_EXIT_TOOL),
                fromJson.getAskRules().keySet());
    }

    @Test
    void selectiveWithoutDefaultsStillKeepsDdl() {
        PermissionContextState state = new AgentXPermissionPolicy(AgentXPermissionMode.SELECTIVE, null)
                .toContextState(null);

        assertEquals(Set.of(AgentXPermissionPolicy.DDL_TOOL, AgentXPermissionPolicy.PLAN_EXIT_TOOL),
                state.getAskRules().keySet(),
                "DDL 永远强制审批，不受默认集缺失影响");
    }

    @Test
    void normalizeDropsInvalidNamesAndDuplicates() {
        List<String> normalized = AgentXPermissionPolicy.normalize(
                Arrays.asList(" tool_a ", "tool_a", null, "bad name", "../etc", "tool_b"));

        assertEquals(List.of("tool_a", "tool_b"), normalized);
        assertNull(AgentXPermissionPolicy.normalize(null));
    }

    @Test
    void normalizeCapsAtTwoHundredTools() {
        List<String> many = new ArrayList<>();
        for (int i = 0; i < 250; i++) {
            many.add("tool_" + i);
        }

        List<String> normalized = AgentXPermissionPolicy.normalize(many);

        assertEquals(200, normalized.size());
        assertEquals("tool_199", normalized.get(199));
    }

    @Test
    void toolsJsonKeepsNullAndEmptyDistinct() {
        assertNull(new AgentXPermissionPolicy(AgentXPermissionMode.AUTO, null).toolsJson(),
                "null 表示默认全部写工具");
        assertEquals("[]", new AgentXPermissionPolicy(AgentXPermissionMode.SELECTIVE, List.of()).toolsJson(),
                "空列表表示仅 DDL");
        assertEquals(List.of("memory_save"), AgentXPermissionPolicy.parseTools(
                new AgentXPermissionPolicy(AgentXPermissionMode.SELECTIVE, List.of("memory_save")).toolsJson()));
        assertNull(AgentXPermissionPolicy.parseTools(null));
        assertNull(AgentXPermissionPolicy.parseTools("bad-json"));
        assertNull(AgentXPermissionPolicy.parseTools("{\"a\":1}"));
    }

    @Test
    void turnSnapshotRoundTrips() {
        AgentXPermissionPolicy full = AgentXPermissionPolicy.fromJson(
                new AgentXPermissionPolicy(AgentXPermissionMode.FULL, null).toJson());
        assertNotNull(full);
        assertEquals(AgentXPermissionMode.FULL, full.mode());
        assertNull(full.approvalTools());

        AgentXPermissionPolicy selective = AgentXPermissionPolicy.fromJson(
                new AgentXPermissionPolicy(AgentXPermissionMode.SELECTIVE, List.of()).toJson());
        assertNotNull(selective);
        assertEquals(AgentXPermissionMode.SELECTIVE, selective.mode());
        assertEquals(List.of(), selective.approvalTools());
    }

    @Test
    void turnSnapshotWinsOverSessionColumns() {
        AgentXPermissionPolicy policy = AgentXPermissionPolicy.resolve(
                "{\"mode\":\"FULL\",\"tools\":null}", "AUTO", "[\"memory_save\"]");

        assertEquals(AgentXPermissionMode.FULL, policy.mode());
        assertNull(policy.approvalTools(), "恢复中的轮次必须按快照执行，不受会话中途改档影响");
    }

    @Test
    void missingSessionStateFallsBackToAuto() {
        AgentXPermissionPolicy policy = AgentXPermissionPolicy.resolve(null, null, null);

        assertEquals(AgentXPermissionMode.AUTO, policy.mode());
        assertNull(policy.approvalTools());
        assertEquals(AgentXPermissionMode.AUTO, new AgentXPermissionPolicy(null, null).mode(),
                "构造器同样把 null 模式兜底为 AUTO");
    }

    @Test
    void illegalSessionStateFallsBackSafely() {
        assertEquals(AgentXPermissionMode.AUTO,
                AgentXPermissionPolicy.resolve(null, "NOPE", "not-json").mode());
        assertEquals(AgentXPermissionMode.SELECTIVE,
                AgentXPermissionPolicy.resolve(null, "SELECTIVE", "[]").mode());
        assertEquals(List.of(),
                AgentXPermissionPolicy.resolve(null, "SELECTIVE", "[]").approvalTools());
    }

    @Test
    void invalidSnapshotFallsBackToSessionColumns() {
        assertEquals(AgentXPermissionMode.SELECTIVE,
                AgentXPermissionPolicy.resolve("{oops", "SELECTIVE", "[]").mode());
        assertEquals(List.of(),
                AgentXPermissionPolicy.resolve("[]", "SELECTIVE", "[]").approvalTools());
    }

    @Test
    void selectiveExtraToolsAreAlwaysApproved() {
        PermissionContextState state = new AgentXPermissionPolicy(AgentXPermissionMode.SELECTIVE,
                null, List.of("send_message"), false).toContextState(DEFAULTS);

        // 路由指定工具与默认写工具并列，DDL 仍强制审批
        assertEquals(Set.of("execute_ruleflow", "memory_save", "send_message",
                AgentXPermissionPolicy.DDL_TOOL, AgentXPermissionPolicy.PLAN_EXIT_TOOL),
                state.getAskRules().keySet());
    }

    @Test
    void askAllToolsUsesEveryToolWhenProvided() {
        PermissionContextState state = new AgentXPermissionPolicy(AgentXPermissionMode.SELECTIVE,
                null, null, true).toContextState(DEFAULTS, List.of("read_file", "execute_ruleflow"));

        // MANUAL 口径：不只是默认写工具，只读工具也要先问过用户
        assertEquals(Set.of("read_file", "execute_ruleflow", AgentXPermissionPolicy.DDL_TOOL,
                AgentXPermissionPolicy.PLAN_EXIT_TOOL), state.getAskRules().keySet());
    }

    @Test
    void askAllToolsFallsBackToDefaultWriteTools() {
        PermissionContextState state = new AgentXPermissionPolicy(AgentXPermissionMode.SELECTIVE,
                null, null, true).toContextState(DEFAULTS, null);

        assertEquals(Set.of("execute_ruleflow", "memory_save", AgentXPermissionPolicy.DDL_TOOL,
                AgentXPermissionPolicy.PLAN_EXIT_TOOL), state.getAskRules().keySet());
    }

    @Test
    void snapshotKeepsExtraToolsAndAskAllFlag() {
        AgentXPermissionPolicy original = new AgentXPermissionPolicy(AgentXPermissionMode.SELECTIVE,
                List.of("memory_save"), List.of("send_message"), true);

        AgentXPermissionPolicy restored = AgentXPermissionPolicy.fromJson(original.toJson());

        assertNotNull(restored);
        assertEquals(original.mode(), restored.mode());
        assertEquals(List.of("memory_save"), restored.approvalTools());
        assertEquals(List.of("send_message"), restored.extraTools());
        assertTrue(restored.askAllTools());
        // 快照必须逐字复刻旧口径，恢复中的轮次不能因默认值丢失审批
        assertEquals(new AgentXPermissionPolicy(AgentXPermissionMode.SELECTIVE, List.of("memory_save"),
                        List.of("send_message"), true).toContextState(DEFAULTS).getAskRules().keySet(),
                restored.toContextState(DEFAULTS).getAskRules().keySet());
    }

    @Test
    void extraToolsAreNormalizedThroughTheSameRules() {
        AgentXPermissionPolicy policy = new AgentXPermissionPolicy(AgentXPermissionMode.SELECTIVE,
                null, Arrays.asList(" tool_a ", "bad name", null), false);

        assertEquals(List.of("tool_a"), policy.extraTools());
    }
}
