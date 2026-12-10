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
package cn.xjbpm.rule.agentx.chat;

import cn.xjbpm.rule.agentx.AgentXException;
import cn.xjbpm.rule.agentx.compaction.AgentXCompactionService;
import cn.xjbpm.rule.agentx.config.AgentXBeans;
import cn.xjbpm.rule.agentx.analytics.AgentXDispatchRecorder;
import cn.xjbpm.rule.agentx.config.AgentXProperties;
import cn.xjbpm.rule.agentx.kernel.HarnessAgentFactory;
import cn.xjbpm.rule.agentx.schedule.AgentXScheduleService;
import cn.xjbpm.rule.agentx.session.AgentXMessageService;
import cn.xjbpm.rule.agentx.session.AgentXSessionService;
import cn.xjbpm.rule.agentx.session.AgentXSnapshotService;
import cn.xjbpm.rule.agentx.session.AgentXTurnService;
import cn.xjbpm.rule.agentx.stream.AgentXEventBridge;
import cn.xjbpm.rule.agentx.stream.AgentXEventPublisher;
import cn.xjbpm.rule.agentx.stream.AgentXEventStore;
import cn.xjbpm.rule.agentx.stream.AgentXRunRegistry;
import cn.xjbpm.rule.agentx.stream.AgentXStreamRegistry;
import cn.xjbpm.rule.repository.entity.AgentXSessionEntity;
import cn.xjbpm.rule.repository.entity.AgentXTurnEntity;
import cn.xjbpm.rule.service.llm.LlmQuotaService;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.agentscope.core.message.Msg;
import io.agentscope.core.message.MsgRole;
import io.agentscope.core.message.TextBlock;
import io.agentscope.core.message.ToolResultBlock;
import io.agentscope.core.message.ToolUseBlock;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;

import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * HITL 入口校验：挂起中的会话必须先处理确认，应答只接受挂起轮次。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
class AgentXChatServiceHitlTest {

    private AgentXSessionService sessionService;
    private AgentXTurnService turnService;
    private AgentXEventStore eventStore;
    private AgentXChatService service;

    @BeforeEach
    void setUp() {
        AgentXProperties properties = new AgentXProperties();
        sessionService = mock(AgentXSessionService.class);
        turnService = mock(AgentXTurnService.class);
        eventStore = mock(AgentXEventStore.class);
        service = new AgentXChatService(properties,
                sessionService,
                turnService,
                mock(AgentXMessageService.class),
                mock(AgentXSnapshotService.class),
                mock(AgentXStreamRegistry.class),
                mock(AgentXEventPublisher.class),
                new AgentXRunRegistry(properties),
                mock(HarnessAgentFactory.class),
                mock(AgentXEventBridge.class),
                eventStore,
                new ObjectMapper(),
                mock(AgentXScheduleService.class),
                mock(ObjectProvider.class),
                mock(AgentXBeans.class),
                mock(AgentXCompactionService.class),
                mock(LlmQuotaService.class),
                mock(AgentXDispatchRecorder.class));
    }

    @Test
    void sendIsBlockedWhileTurnSuspended() {
        when(sessionService.getOwned("s1", "u1", false)).thenReturn(session());
        when(turnService.currentSuspended("s1")).thenReturn(Optional.of(turn(AgentXTurnEntity.STATUS_SUSPENDED)));

        AgentXException error = assertThrows(AgentXException.class,
                () -> service.send("u1", "s1", null, null, "新消息"));
        assertEquals(AgentXException.CODE_BUSY, error.getCode());
    }

    @Test
    void approveRejectsRunningTurn() {
        when(sessionService.getOwned("s1", "u1", false)).thenReturn(session());
        when(turnService.require("t1")).thenReturn(turn(AgentXTurnEntity.STATUS_RUNNING));

        AgentXException error = assertThrows(AgentXException.class,
                () -> service.approve("u1", "s1", "t1", true, null));
        assertEquals(AgentXException.CODE_INVALID_STATE, error.getCode());
    }

    @Test
    void approveWithoutPendingEventFails() {
        when(sessionService.getOwned("s1", "u1", false)).thenReturn(session());
        when(turnService.require("t1")).thenReturn(turn(AgentXTurnEntity.STATUS_SUSPENDED));
        when(eventStore.lastEvent(anyString(), anyString(), anyString())).thenReturn(Optional.empty());

        AgentXException error = assertThrows(AgentXException.class,
                () -> service.approve("u1", "s1", "t1", true, null));
        assertEquals(AgentXException.CODE_INVALID_STATE, error.getCode());
    }

    @Test
    void blankAnswerIsRejected() {
        AgentXException error = assertThrows(AgentXException.class,
                () -> service.answer("u1", "s1", "t1", "  "));
        assertEquals(AgentXException.CODE_INVALID_STATE, error.getCode());
    }

    @Test
    void answerRejectsTurnFromAnotherSession() {
        AgentXSessionEntity session = session();
        when(sessionService.getOwned("s1", "u1", false)).thenReturn(session);
        AgentXTurnEntity foreign = turn(AgentXTurnEntity.STATUS_SUSPENDED);
        foreign.setSessionId("s2");
        when(turnService.require("t1")).thenReturn(foreign);

        AgentXException error = assertThrows(AgentXException.class,
                () -> service.answer("u1", "s1", "t1", "回答"));
        assertEquals(AgentXException.CODE_INVALID_STATE, error.getCode());
    }

    @Test
    void buildAnswerTextLabelsEachQuestion() {
        ToolUseBlock call = new ToolUseBlock("call-1", "ask_user_question", Map.of("questions", List.of(
                Map.of("question", "想要什么画面风格？"),
                Map.of("question", "画面尺寸？"))));

        String text = AgentXChatService.buildAnswerText(List.of(call), List.of(
                new AgentXChatService.QuestionAnswer(0, List.of("写实摄影"), null),
                new AgentXChatService.QuestionAnswer(1, List.of(), "16:9")), "原始回答");

        assertEquals("1. 想要什么画面风格？\n答：写实摄影\n2. 画面尺寸？\n答：16:9", text);
    }

    @Test
    void buildAnswerTextSupportsLegacySingleQuestionInput() {
        ToolUseBlock call = new ToolUseBlock("call-1", "ask_user_question",
                Map.of("question", "旧版单题", "options", List.of("A", "B")));

        String text = AgentXChatService.buildAnswerText(List.of(call),
                List.of(new AgentXChatService.QuestionAnswer(0, List.of("A", "B"), "补充说明")), "");

        assertEquals("1. 旧版单题\n答：A、B（补充：补充说明）", text);
    }

    @Test
    void buildAnswerTextFallsBackToPlainTextWithoutStructuredAnswers() {
        assertEquals("用户原话", AgentXChatService.buildAnswerText(List.of(), null, " 用户原话 "));
    }

    @Test
    void toolResultsResumeUsesToolRole() {
        ToolResultBlock block = new ToolResultBlock("call-1", "ask_user_question",
                TextBlock.builder().text("回答").build());

        Msg msg = AgentXChatService.resumeToolResults(java.util.List.of(block));

        assertEquals(MsgRole.TOOL, msg.getRole());
        assertEquals(1, msg.getContentBlocks(ToolResultBlock.class).size());
    }

    private AgentXSessionEntity session() {
        AgentXSessionEntity session = new AgentXSessionEntity();
        session.setSessionId("s1");
        session.setOwnerId("u1");
        session.setModel("gpt-test");
        session.setStatus(AgentXSessionEntity.STATUS_SUSPENDED);
        return session;
    }

    private AgentXTurnEntity turn(String status) {
        AgentXTurnEntity turn = new AgentXTurnEntity();
        turn.setTurnId("t1");
        turn.setSessionId("s1");
        turn.setStatus(status);
        turn.setModel("gpt-test");
        return turn;
    }
}
