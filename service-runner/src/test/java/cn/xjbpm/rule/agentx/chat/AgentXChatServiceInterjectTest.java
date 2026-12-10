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
import cn.xjbpm.rule.agentx.stream.AgentXRunContext;
import cn.xjbpm.rule.agentx.stream.AgentXRunRegistry;
import cn.xjbpm.rule.agentx.stream.AgentXStreamRegistry;
import cn.xjbpm.rule.agentx.stream.AgentXTurnBuffer;
import cn.xjbpm.rule.repository.entity.AgentXMessageEntity;
import cn.xjbpm.rule.repository.entity.AgentXSessionEntity;
import cn.xjbpm.rule.repository.entity.AgentXTurnEntity;
import cn.xjbpm.rule.service.llm.LlmQuotaService;
import cn.xjbpm.rule.vo.AgentXChatVO;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;

import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * 插话入口：只接受运行中的轮次；未入队时按「未生效」回标。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
class AgentXChatServiceInterjectTest {

    private AgentXSessionService sessionService;
    private AgentXTurnService turnService;
    private AgentXMessageService messageService;
    private AgentXRunRegistry runRegistry;
    private AgentXChatService service;

    @BeforeEach
    void setUp() {
        AgentXProperties properties = new AgentXProperties();
        sessionService = mock(AgentXSessionService.class);
        turnService = mock(AgentXTurnService.class);
        messageService = mock(AgentXMessageService.class);
        runRegistry = new AgentXRunRegistry(properties);
        service = new AgentXChatService(properties,
                sessionService,
                turnService,
                messageService,
                mock(AgentXSnapshotService.class),
                mock(AgentXStreamRegistry.class),
                mock(AgentXEventPublisher.class),
                runRegistry,
                mock(HarnessAgentFactory.class),
                mock(AgentXEventBridge.class),
                mock(AgentXEventStore.class),
                new ObjectMapper(),
                mock(AgentXScheduleService.class),
                mock(ObjectProvider.class),
                mock(AgentXBeans.class),
                mock(AgentXCompactionService.class),
                mock(LlmQuotaService.class),
                mock(AgentXDispatchRecorder.class));
    }

    @Test
    void rejectsWhenNoTurnIsRunning() {
        when(sessionService.getOwned("s1", "u1", false)).thenReturn(session());
        when(turnService.currentSuspended("s1")).thenReturn(Optional.empty());

        AgentXException error = assertThrows(AgentXException.class,
                () -> service.interject("u1", "s1", "补充一句"));

        assertEquals(AgentXException.CODE_INVALID_STATE, error.getCode());
        assertTrue(error.getMessage().contains("没有正在运行的回合"));
        verifyNoInteractions(messageService);
    }

    @Test
    void rejectsWhileTurnSuspended() {
        when(sessionService.getOwned("s1", "u1", false)).thenReturn(session());
        when(turnService.currentSuspended("s1"))
                .thenReturn(Optional.of(turn(AgentXTurnEntity.STATUS_SUSPENDED)));

        AgentXException error = assertThrows(AgentXException.class,
                () -> service.interject("u1", "s1", "补充一句"));

        assertEquals(AgentXException.CODE_INVALID_STATE, error.getCode());
        assertTrue(error.getMessage().contains("等待确认"));
        verifyNoInteractions(messageService);
    }

    @Test
    void rejectsBlankMessageBeforeTouchingSession() {
        AgentXException error = assertThrows(AgentXException.class,
                () -> service.interject("u1", "s1", "  "));

        assertEquals(AgentXException.CODE_INVALID_STATE, error.getCode());
        verifyNoInteractions(messageService);
    }

    @Test
    void enqueuesIntoRunningTurnContext() {
        when(sessionService.getOwned("s1", "u1", false)).thenReturn(session());
        AgentXRunRegistry.RunLease lease = runRegistry.acquire("s1", "u1", "t1");
        AgentXRunContext runContext = new AgentXRunContext("s1", "t1",
                new AgentXTurnBuffer(1000, 1024));
        lease.bindRunContext(runContext);
        AgentXMessageEntity entity = message(11L);
        when(messageService.append(eq("s1"), eq("t1"), eq("user"), eq("补充一句"), isNull(),
                eq(AgentXMessageEntity.KIND_INTERJECTION))).thenReturn(entity);

        AgentXChatVO.InterjectResult result = service.interject("u1", "s1", "补充一句");

        assertTrue(result.isQueued());
        assertEquals(11L, result.getMessageId());
        assertEquals(List.of(11L), runContext.drainInterjections().stream()
                .map(AgentXRunContext.Interjection::messageId).toList());
        verify(messageService, never()).markKind(any(), anyString());
        lease.release();
    }

    @Test
    void marksDroppedWhenTurnContextNotBoundYet() {
        when(sessionService.getOwned("s1", "u1", false)).thenReturn(session());
        AgentXRunRegistry.RunLease lease = runRegistry.acquire("s1", "u1", "t1");
        when(messageService.append(eq("s1"), eq("t1"), eq("user"), eq("补充一句"), isNull(),
                eq(AgentXMessageEntity.KIND_INTERJECTION))).thenReturn(message(12L));

        AgentXChatVO.InterjectResult result = service.interject("u1", "s1", "补充一句");

        assertFalse(result.isQueued());
        verify(messageService).markKind(List.of(12L), AgentXMessageEntity.KIND_INTERJECTION_DROPPED);
        lease.release();
    }

    @Test
    void cancelRemovesQueuedInterjectionAndDeletesMessage() {
        when(sessionService.getOwned("s1", "u1", false)).thenReturn(session());
        AgentXRunRegistry.RunLease lease = runRegistry.acquire("s1", "u1", "t1");
        AgentXRunContext runContext = new AgentXRunContext("s1", "t1",
                new AgentXTurnBuffer(1000, 1024));
        lease.bindRunContext(runContext);
        runContext.enqueueInterjection(21L, "补充一句");
        when(messageService.deleteInterjection("s1", 21L)).thenReturn(true);

        AgentXChatVO.InterjectCancelResult result = service.cancelInterjection("u1", "s1", 21L);

        assertTrue(result.isCancelled());
        assertTrue(runContext.drainInterjections().isEmpty());
        verify(messageService).deleteInterjection("s1", 21L);
        lease.release();
    }

    @Test
    void cancelReturnsFalseOnceInjected() {
        when(sessionService.getOwned("s1", "u1", false)).thenReturn(session());
        AgentXRunRegistry.RunLease lease = runRegistry.acquire("s1", "u1", "t1");
        AgentXRunContext runContext = new AgentXRunContext("s1", "t1",
                new AgentXTurnBuffer(1000, 1024));
        lease.bindRunContext(runContext);
        runContext.enqueueInterjection(22L, "已注入");
        runContext.drainInterjections();

        AgentXChatVO.InterjectCancelResult result = service.cancelInterjection("u1", "s1", 22L);

        assertFalse(result.isCancelled());
        verify(messageService, never()).deleteInterjection(anyString(), any());
        lease.release();
    }

    @Test
    void cancelWithoutRunningTurnReturnsFalse() {
        when(sessionService.getOwned("s1", "u1", false)).thenReturn(session());

        AgentXChatVO.InterjectCancelResult result = service.cancelInterjection("u1", "s1", 23L);

        assertFalse(result.isCancelled());
        verifyNoInteractions(messageService);
    }

    private AgentXMessageEntity message(Long id) {
        AgentXMessageEntity entity = new AgentXMessageEntity();
        entity.setId(id);
        return entity;
    }

    private AgentXSessionEntity session() {
        AgentXSessionEntity session = new AgentXSessionEntity();
        session.setSessionId("s1");
        session.setOwnerId("u1");
        session.setModel("test-model");
        return session;
    }

    private AgentXTurnEntity turn(String status) {
        AgentXTurnEntity turn = new AgentXTurnEntity();
        turn.setTurnId("t1");
        turn.setSessionId("s1");
        turn.setStatus(status);
        return turn;
    }
}
