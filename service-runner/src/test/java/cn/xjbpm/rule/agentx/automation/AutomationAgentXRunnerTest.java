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
package cn.xjbpm.rule.agentx.automation;

import cn.xjbpm.rule.agentx.AgentXException;
import cn.xjbpm.rule.agentx.chat.AgentXChatService;
import cn.xjbpm.rule.agentx.permission.AgentXPermissionMode;
import cn.xjbpm.rule.agentx.permission.AgentXPermissionPolicy;
import cn.xjbpm.rule.agentx.session.AgentXSessionService;
import cn.xjbpm.rule.agentx.stream.AgentXEventObserver;
import cn.xjbpm.rule.agentx.stream.AgentXEventObserverRegistry;
import cn.xjbpm.rule.agentx.stream.AgentXEventRecord;
import cn.xjbpm.rule.agentx.stream.AgentXEventType;
import cn.xjbpm.rule.properties.RuleServiceProperties;
import cn.xjbpm.rule.repository.ChatAttachmentRepository;
import cn.xjbpm.rule.repository.entity.AgentXSessionEntity;
import cn.xjbpm.rule.repository.entity.AutomationEntity;
import cn.xjbpm.rule.repository.entity.ChatAttachmentEntity;
import cn.xjbpm.rule.service.AttachmentAccessService;
import cn.xjbpm.rule.service.UserContext;
import cn.xjbpm.rule.vo.AgentXChatVO;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.time.LocalDateTime;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 自动化无头执行：同步等待终态、无人值守自动拒绝/回答、wait_for 挂起转后台、附件复制。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
class AutomationAgentXRunnerTest {

    private static final String SESSION = "11111111-1111-1111-1111-111111111111";
    private static final String TURN = "22222222-2222-2222-2222-222222222222";
    private static final String OWNER = "alice";

    private final AgentXSessionService sessionService = mock(AgentXSessionService.class);
    private final AgentXChatService chatService = mock(AgentXChatService.class);
    private final AgentXEventObserverRegistry registry = mock(AgentXEventObserverRegistry.class);
    private final ChatAttachmentRepository attachmentRepository = mock(ChatAttachmentRepository.class);
    private final AttachmentAccessService attachmentAccessService = mock(AttachmentAccessService.class);
    private final RuleServiceProperties properties = new RuleServiceProperties();
    private final ObjectMapper objectMapper = new ObjectMapper();
    private final AtomicReference<AgentXEventObserver> observerRef = new AtomicReference<>();

    private AutomationAgentXRunner runner;

    @BeforeEach
    void setUp() {
        UserContext.setCurrent(new UserContext.CurrentUser(OWNER, "user", false));
        runner = new AutomationAgentXRunner(sessionService, chatService, registry, attachmentRepository,
                attachmentAccessService, properties, objectMapper);
        doAnswer(invocation -> {
            observerRef.set(invocation.getArgument(1));
            return null;
        }).when(registry).register(anyString(), any());
        when(sessionService.ensure(anyString(), anyString(), anyString(), anyString(), any(), anyString(), any()))
                .thenReturn(session(false));
        when(chatService.approve(anyString(), anyString(), anyString(), anyBoolean(), any()))
                .thenAnswer(invocation -> {
                    emit(AgentXEventType.RUN_STARTED, "{\"resumed\":true}");
                    emit(AgentXEventType.RUN_FINISHED, "{}");
                    return resumeResult();
                });
        when(chatService.answer(anyString(), anyString(), anyString(), anyString(), any()))
                .thenAnswer(invocation -> {
                    emit(AgentXEventType.RUN_STARTED, "{\"resumed\":true}");
                    emit(AgentXEventType.RUN_FINISHED, "{}");
                    return resumeResult();
                });
    }

    @AfterEach
    void tearDown() {
        runner.shutdown();
        UserContext.clear();
    }

    @Test
    void successRunCountsParentIterationsOnly() {
        stubSend(() -> {
            emit(AgentXEventType.RUN_STARTED, "{}");
            emit(AgentXEventType.CONTEXT_USAGE, "{\"inputTokens\":10,\"outputTokens\":5}");
            emit(AgentXEventType.CONTEXT_USAGE, "{\"inputTokens\":1,\"source\":\"subagent\"}");
            emit(AgentXEventType.CONTEXT_USAGE, "{\"inputTokens\":20,\"outputTokens\":7}");
            emit(AgentXEventType.RUN_FINISHED, "{}");
        });

        AutomationAgentXRunner.RunOutcome outcome = runner.run(automation(), null, SESSION, OWNER);

        assertEquals(2, outcome.iterations());
        assertFalse(outcome.waiting());
        verify(registry).unregister(SESSION, observerRef.get());
        verify(chatService, never()).stopBySession(anyString());
    }

    @Test
    void unattendedApprovalIsRejectedAfterBusyRetry() {
        AtomicInteger tries = new AtomicInteger();
        when(chatService.approve(anyString(), anyString(), anyString(), anyBoolean(), any()))
                .thenAnswer(invocation -> {
                    if (tries.incrementAndGet() == 1) {
                        throw new AgentXException(AgentXException.CODE_BUSY, "会话正在运行");
                    }
                    emit(AgentXEventType.RUN_STARTED, "{\"resumed\":true}");
                    emit(AgentXEventType.RUN_FINISHED, "{}");
                    return resumeResult();
                });
        stubSend(() -> {
            emit(AgentXEventType.APPROVAL_REQUIRED, "{\"kind\":\"approval\",\"toolCalls\":[]}");
            emit(AgentXEventType.RUN_SUSPENDED, "{}");
        });

        AutomationAgentXRunner.RunOutcome outcome = runner.run(automation(), null, SESSION, OWNER);

        assertFalse(outcome.waiting());
        assertEquals(2, tries.get(), "终态先于 lease 释放广播，应重试一次 CODE_BUSY");
        verify(chatService, org.mockito.Mockito.times(2))
                .approve(OWNER, SESSION, TURN, false, AutomationAgentXRunner.REJECT_UNATTENDED);
    }

    @Test
    void planExitIsAutoApproved() {
        stubSend(() -> {
            emit(AgentXEventType.APPROVAL_REQUIRED, "{\"kind\":\"plan_exit\",\"toolCalls\":[]}");
            emit(AgentXEventType.RUN_SUSPENDED, "{}");
        });

        runner.run(automation(), null, SESSION, OWNER);

        verify(chatService).approve(OWNER, SESSION, TURN, true, null);
    }

    @Test
    void questionIsAutoAnswered() {
        stubSend(() -> {
            emit(AgentXEventType.QUESTION_ASKED, "{\"kind\":\"question\",\"toolCalls\":[]}");
            emit(AgentXEventType.RUN_SUSPENDED, "{}");
        });

        runner.run(automation(), null, SESSION, OWNER);

        verify(chatService).answer(OWNER, SESSION, TURN, AutomationAgentXRunner.ANSWER_UNATTENDED, null);
    }

    @Test
    void waitSuspensionReturnsWaitingAndBackgroundTakesOver() {
        stubSend(() -> {
            emit(AgentXEventType.QUESTION_ASKED, "{\"kind\":\"wait\",\"toolCalls\":[]}");
            emit(AgentXEventType.RUN_SUSPENDED, "{}");
        });

        AutomationAgentXRunner.RunOutcome outcome = runner.run(automation(), null, SESSION, OWNER);

        assertTrue(outcome.waiting());
        verify(chatService, never()).answer(anyString(), anyString(), anyString(), anyString(), any());

        // 作业恢复后再次挂起在提问上：后台观察者接管应答，终态注销观察者
        emit(AgentXEventType.QUESTION_ASKED, "{\"kind\":\"question\",\"toolCalls\":[]}");
        emit(AgentXEventType.RUN_SUSPENDED, "{}");
        verify(chatService, timeout(3000))
                .answer(OWNER, SESSION, TURN, AutomationAgentXRunner.ANSWER_UNATTENDED, null);
        verify(registry, timeout(3000)).unregister(SESSION, observerRef.get());
    }

    @Test
    void runErrorFailsAndStopsSession() {
        stubSend(() -> emit(AgentXEventType.RUN_ERROR,
                "{\"title\":\"模型调用失败\",\"message\":\"服务暂不可用\"}"));

        IllegalStateException error = assertThrows(IllegalStateException.class,
                () -> runner.run(automation(), null, SESSION, OWNER));

        assertTrue(error.getMessage().contains("模型调用失败"));
        verify(chatService).stopBySession(SESSION);
        verify(registry).unregister(SESSION, observerRef.get());
    }

    @Test
    void planModeIsForcedOffBeforeRun() {
        when(sessionService.ensure(anyString(), anyString(), anyString(), anyString(), any(), anyString(), any()))
                .thenReturn(session(true));
        stubSend(() -> emit(AgentXEventType.RUN_FINISHED, "{}"));

        runner.run(automation(), null, SESSION, OWNER);

        verify(sessionService).updatePlanMode(SESSION, false);
    }

    @Test
    void attachmentsAreCopiedToRunSessionAndManifested() {
        AutomationEntity entity = automation();
        entity.setAttachmentIds("5");
        ChatAttachmentEntity source = new ChatAttachmentEntity();
        source.setId(5L);
        source.setOriginalName("订单.xlsx");
        source.setStoragePath("2026/11/order.xlsx");
        source.setMimeType("application/vnd.ms-excel");
        source.setFileSize(2048L);
        when(attachmentRepository.findAllById(any())).thenReturn(List.of(source));
        when(attachmentRepository.findBySessionIdOrderByCreateTimeDesc(SESSION)).thenReturn(List.of());
        when(attachmentAccessService.isOwnedBy(source, OWNER)).thenReturn(true);
        when(attachmentRepository.save(any(ChatAttachmentEntity.class))).thenAnswer(invocation -> {
            ChatAttachmentEntity copy = invocation.getArgument(0);
            copy.setId(9L);
            return copy;
        });
        stubSend(() -> emit(AgentXEventType.RUN_FINISHED, "{}"));

        runner.run(entity, null, SESSION, OWNER);

        ArgumentCaptor<String> message = ArgumentCaptor.forClass(String.class);
        verify(chatService).send(eq(OWNER), eq(SESSION), eq("gpt-4o"), any(), message.capture(),
                any(), anyBoolean(), any(AgentXPermissionPolicy.class));
        assertTrue(message.getValue().contains("fileId=9"), "附件清单必须引用本轮会话内的副本");
        ArgumentCaptor<ChatAttachmentEntity> copy = ArgumentCaptor.forClass(ChatAttachmentEntity.class);
        verify(attachmentRepository).save(copy.capture());
        assertEquals(SESSION, copy.getValue().getSessionId());
        assertEquals(OWNER, copy.getValue().getOwnerId());
        assertNull(copy.getValue().getAccessCode());
    }

    @Test
    void unattendedFlagDrivesPermissionPolicy() {
        AutomationEntity unattended = automation();
        AgentXPermissionPolicy auto = AutomationAgentXRunner.policyOf(unattended);
        assertEquals(AgentXPermissionMode.AUTO, auto.mode());
        assertNull(auto.approvalTools());

        AutomationEntity attended = automation();
        attended.setUnattended(false);
        AgentXPermissionPolicy selective = AutomationAgentXRunner.policyOf(attended);
        assertEquals(AgentXPermissionMode.SELECTIVE, selective.mode());
        assertTrue(selective.askAllTools());
    }

    @Test
    void skillKeysBecomeSelection() {
        AutomationEntity entity = automation();
        entity.setSkillKeys("order_daily, report ,order_daily");
        assertEquals(List.of("order_daily", "report"),
                AutomationAgentXRunner.selectionOf(entity).skills());
        entity.setSkillKeys(" ");
        assertTrue(AutomationAgentXRunner.selectionOf(entity).isUnrestricted());
    }

    private void stubSend(Runnable script) {
        when(chatService.send(anyString(), anyString(), anyString(), any(), anyString(), any(), any(), any()))
                .thenAnswer(invocation -> {
                    Thread driver = new Thread(script, "automation-test-driver");
                    driver.setDaemon(true);
                    driver.start();
                    AgentXChatVO.SendResult sent = new AgentXChatVO.SendResult();
                    sent.setSessionId(SESSION);
                    sent.setTurnId(TURN);
                    sent.setModel("gpt-4o");
                    return sent;
                });
    }

    private AgentXChatVO.ResumeResult resumeResult() {
        AgentXChatVO.ResumeResult result = new AgentXChatVO.ResumeResult();
        result.setSessionId(SESSION);
        result.setTurnId(TURN);
        result.setResumed(true);
        return result;
    }

    private void emit(String type, String payloadJson) {
        AgentXEventObserver observer = observerRef.get();
        if (observer != null) {
            observer.onEvent(new AgentXEventRecord(1L, SESSION, TURN, type, payloadJson, LocalDateTime.now()));
        }
    }

    private static AutomationEntity automation() {
        AutomationEntity entity = new AutomationEntity();
        entity.setId(1L);
        entity.setName("每日汇总");
        entity.setPromptText("汇总昨日订单");
        entity.setModel("gpt-4o");
        entity.setOutputMode("INDEPENDENT");
        entity.setTimeZone("Asia/Shanghai");
        entity.setUnattended(true);
        return entity;
    }

    private static AgentXSessionEntity session(boolean planMode) {
        AgentXSessionEntity entity = new AgentXSessionEntity();
        entity.setSessionId(SESSION);
        entity.setOwnerId(OWNER);
        entity.setPlanMode(planMode);
        return entity;
    }
}
