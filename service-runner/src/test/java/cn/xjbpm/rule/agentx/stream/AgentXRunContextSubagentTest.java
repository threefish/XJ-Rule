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
package cn.xjbpm.rule.agentx.stream;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 子代理运行态：卡片入库、摘要/token/工具数累加、终态收尾与结果修正。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
class AgentXRunContextSubagentTest {

    @Test
    void beginSubagentBuildsRunningCardInBlocks() {
        AgentXRunContext context = context();

        Map<String, Object> card = context.beginSubagent("run-1", "explorer", "child-1", "sub-1", "探索者");

        assertEquals("subagent", card.get("type"));
        assertEquals("run-1", card.get("runId"));
        assertEquals("explorer", card.get("agentId"));
        assertEquals("探索者", card.get("agentName"));
        assertEquals("child-1", card.get("childSessionId"));
        assertEquals("sub-1", card.get("source"));
        assertEquals("running", card.get("status"));
        assertEquals("", card.get("summary"));
        assertEquals(0L, card.get("tokensIn"));
        assertEquals(0L, card.get("tokensOut"));
        assertEquals(0, card.get("toolCalls"));
        assertNotNull(card.get("startTime"));
        assertEquals(true, card.get("isStreaming"));

        List<Map<String, Object>> blocks = context.blocksSnapshot();
        assertEquals(1, blocks.size());
        assertEquals("subagent", blocks.get(0).get("type"));
        assertEquals("run-1", blocks.get(0).get("runId"));
    }

    @Test
    void duplicateBeginReturnsExistingCard() {
        AgentXRunContext context = context();

        Map<String, Object> first = context.beginSubagent("run-1", "explorer", "child-1", "sub-1", null);
        Map<String, Object> second = context.beginSubagent("run-1", "explorer", "child-2", "sub-2", null);

        assertTrue(first == second);
        assertEquals(1, context.subagentCards().size());
        assertEquals(1, context.blocksSnapshot().size());
    }

    @Test
    void textUsageAndToolCallsAccumulateOnLatestCard() {
        AgentXRunContext context = context();
        context.beginSubagent("run-1", "explorer", "child-1", "sub-1", null);

        context.resetSubagentText("sub-1");
        context.noteSubagentText("sub-1", "查到 3 条");
        context.noteSubagentText("sub-1", "相关记录");
        context.resetSubagentText("sub-1");
        context.noteSubagentText("sub-1", "最终结论");
        context.noteSubagentUsage("sub-1", 7, 3);
        context.noteSubagentUsage("sub-1", 5, 2);
        context.noteSubagentToolCall("sub-1");
        context.noteSubagentToolCall("sub-1");

        Map<String, Object> card = context.subagentCard("run-1");
        assertEquals("最终结论", card.get("summary"), "摘要只取最后一个文本块");
        assertEquals(12L, card.get("tokensIn"));
        assertEquals(5L, card.get("tokensOut"));
        assertEquals(2, card.get("toolCalls"));
        assertEquals("最终结论", context.subagentText("sub-1"));
    }

    @Test
    void usageWithoutCardIsIgnored() {
        AgentXRunContext context = context();

        context.noteSubagentUsage("ghost", 9, 9);
        context.noteSubagentToolCall("ghost");
        context.markSubagentBlocked("ghost");

        assertTrue(context.subagentCards().isEmpty());
    }

    @Test
    void markBlockedOnlyFromRunning() {
        AgentXRunContext context = context();
        context.beginSubagent("run-1", "explorer", "child-1", "sub-1", null);

        context.markSubagentBlocked("sub-1");
        assertEquals("blocked", context.subagentCard("run-1").get("status"));

        context.finishSubagent("run-1", "done", "结论");
        context.markSubagentBlocked("sub-1");
        assertEquals("done", context.subagentCard("run-1").get("status"), "终态不再被 blocked 覆盖");
    }

    @Test
    void finishSubagentSetsTerminalFields() {
        AgentXRunContext context = context();
        context.beginSubagent("run-1", "explorer", "child-1", "sub-1", "探索者");
        context.noteSubagentUsage("sub-1", 7, 3);

        Map<String, Object> card = context.finishSubagent("run-1", "done", "找到 3 条记录");

        assertNotNull(card);
        assertEquals("done", card.get("status"));
        assertEquals("找到 3 条记录", card.get("summary"));
        assertEquals(false, card.get("isStreaming"));
        assertNotNull(card.get("endTime"));
        assertTrue(((Number) card.get("durationMs")).longValue() >= 0);
        assertEquals(7L, card.get("tokensIn"));

        assertNull(context.finishSubagent("missing", "done", null), "未知 runId 返回 null");
        assertNull(context.finishSubagent(null, "done", null));
    }

    @Test
    void finishKeepsExistingSummaryWhenSummaryIsNull() {
        AgentXRunContext context = context();
        context.beginSubagent("run-1", "explorer", "child-1", "sub-1", null);
        context.noteSubagentText("sub-1", "已有摘要");

        Map<String, Object> card = context.finishSubagent("run-1", "timeout", null);

        assertEquals("已有摘要", card.get("summary"));
        assertEquals("timeout", card.get("status"));
    }

    @Test
    void correctFinishedPrefersRunningCardOfSameAgent() {
        AgentXRunContext context = context();
        context.beginSubagent("run-1", "explorer", "child-1", "sub-1", null);
        context.beginSubagent("run-2", "explorer", "child-2", "sub-2", null);
        context.finishSubagent("run-1", "done", "旧结论");

        Map<String, Object> card = context.correctFinished("explorer", "timeout", "超时");

        assertEquals("run-2", card.get("runId"), "优先修正仍在运行的卡片");
        assertEquals("timeout", card.get("status"));
        assertEquals("done", context.subagentCard("run-1").get("status"));
        assertNull(context.correctFinished("ghost", "done", null));
    }

    @Test
    void finishUnfinishedSubagentsClosesRunningAndBlockedOnly() {
        AgentXRunContext context = context();
        context.beginSubagent("done-1", "explorer", "child-1", "sub-1", null);
        context.finishSubagent("done-1", "done", "完成");
        context.beginSubagent("run-2", "explorer", "child-2", "sub-2", null);
        context.beginSubagent("run-3", "explorer", "child-3", "sub-3", null);
        context.markSubagentBlocked("sub-3");

        List<Map<String, Object>> finished = context.finishUnfinishedSubagents("interrupted");

        assertEquals(2, finished.size());
        assertEquals("interrupted", context.subagentCard("run-2").get("status"));
        assertEquals("interrupted", context.subagentCard("run-3").get("status"));
        assertEquals("done", context.subagentCard("done-1").get("status"));
        assertFalse(Boolean.TRUE.equals(context.subagentCard("run-2").get("isStreaming")));
    }

    @Test
    void subagentToolBuffersAreIsolatedBySourceAndClearedPerCall() {
        AgentXRunContext context = context();

        context.appendSubagentToolArg("sub-1", "call-1", "{\"sql\":");
        context.appendSubagentToolArg("sub-2", "call-1", "{\"url\":");
        context.appendSubagentToolResult("sub-1", "call-1", "结果A");

        assertEquals("{\"sql\":", context.subagentToolArgs("sub-1", "call-1"));
        assertEquals("{\"url\":", context.subagentToolArgs("sub-2", "call-1"));
        assertEquals("结果A", context.subagentToolResult("sub-1", "call-1"));
        assertEquals("", context.subagentToolResult("sub-2", "call-1"));

        context.clearSubagentToolBuffers("sub-1", "call-1");
        assertEquals("", context.subagentToolArgs("sub-1", "call-1"));
        assertEquals("{\"url\":", context.subagentToolArgs("sub-2", "call-1"), "其它 source 不受影响");
        assertEquals("", context.getBuffer().toolArgs("call-1"), "子代理缓冲与父缓冲不共享");
    }

    private static AgentXRunContext context() {
        return new AgentXRunContext("s1", "t1", new AgentXTurnBuffer(1000, 1024));
    }
}
