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
package cn.xjbpm.rule.agentx.schedule;

import cn.xjbpm.rule.agentx.chat.AgentXChatService;
import cn.xjbpm.rule.agentx.config.AgentXProperties;
import cn.xjbpm.rule.agentx.kernel.AgentXSelection;
import cn.xjbpm.rule.agentx.kernel.AgentXToolContext;
import cn.xjbpm.rule.agentx.stream.AgentXEventPublisher;
import cn.xjbpm.rule.repository.AgentXJobRepository;
import cn.xjbpm.rule.repository.AgentXSessionRepository;
import cn.xjbpm.rule.repository.entity.AgentXJobEntity;
import cn.xjbpm.rule.repository.entity.AgentXSessionEntity;
import cn.xjbpm.rule.service.UserContext;
import cn.xjbpm.rule.service.tool.ProbeCondition;
import cn.xjbpm.rule.service.tool.ToolExecutionContext;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.time.LocalDateTime;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 等待/定时作业：归属与轮次落库、活动等待互斥、取消回到原轮次、条件无效提示。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
class AgentXScheduleServiceTest {

    private AgentXJobRepository jobRepository;
    private AgentXSessionRepository sessionRepository;
    private AgentXScheduleService service;
    private AgentXChatService chatService;

    @BeforeEach
    void setUp() {
        jobRepository = mock(AgentXJobRepository.class);
        sessionRepository = mock(AgentXSessionRepository.class);
        chatService = mock(AgentXChatService.class);
        AgentXProperties properties = new AgentXProperties();
        service = new AgentXScheduleService(jobRepository, sessionRepository, properties,
                mock(AgentXEventPublisher.class), new ObjectMapper(), chatService);
        when(sessionRepository.findById("s1")).thenReturn(Optional.of(session()));
        when(jobRepository.save(any(AgentXJobEntity.class))).thenAnswer(invocation -> invocation.getArgument(0));
    }

    @Test
    void createSchedulePersistsModelSummary() {
        when(jobRepository.countBySessionIdAndKindAndStatus("s1", "SCHEDULE", "SCHEDULED")).thenReturn(0L);

        AgentXJobEntity job = service.createSchedule(context(), LocalDateTime.now().plusMinutes(5),
                "执行消息推送：调用 send_message 工具，channel 使用「企业微信机器人」",
                "推送企业微信消息", "用户要求稍后推送");

        assertEquals("推送企业微信消息", job.getSummary());
        assertEquals("推送企业微信消息", AgentXScheduleService.summaryOf(job));
    }

    @Test
    void createScheduleFallsBackToLeadingClauseWhenSummaryMissing() {
        when(jobRepository.countBySessionIdAndKindAndStatus("s1", "SCHEDULE", "SCHEDULED")).thenReturn(0L);

        AgentXJobEntity job = service.createSchedule(context(), LocalDateTime.now().plusMinutes(5),
                "执行消息推送：调用 send_message 工具，channel 使用「企业微信机器人」", "", null);

        assertEquals("执行消息推送", job.getSummary());
    }

    @Test
    void summaryOfDerivesLegacyRowsAndClipsLongText() {
        AgentXJobEntity legacy = new AgentXJobEntity();
        legacy.setTaskPrompt("执行消息推送：调用 send_message 工具");
        assertEquals("执行消息推送", AgentXScheduleService.summaryOf(legacy));

        AgentXJobEntity longText = new AgentXJobEntity();
        longText.setTaskPrompt("无分隔符的一长串任务说明".repeat(10));
        assertTrue(AgentXScheduleService.summaryOf(longText).length() <= 61);
        assertEquals("", AgentXScheduleService.summaryOf(null));
    }

    @Test
    void createWaitRecordsOwnerModelTurnAndDeadline() {
        AgentXJobEntity job = service.createWait(context(), new AgentXScheduleService.WaitSpec(
                "query_db", Map.of("sql", "select 1"),
                new ProbeCondition.Condition("$.status", "eq", "DONE"), null,
                10, 600, "等待构建"), "call-1");

        assertEquals("alice", job.getOwnerId());
        assertEquals("gpt-test", job.getModel());
        assertEquals("t1", job.getTurnId());
        assertEquals("WAIT", job.getKind());
        assertEquals("call-1", job.getToolCallId());
        assertEquals("wait_for", job.getToolName());
        assertTrue(job.getDeadlineAt().isAfter(LocalDateTime.now().plusSeconds(500)));
        assertEquals(0, job.getAttempts());
    }

    @Test
    void duplicateToolCallIdeIsIdempotent() {
        AgentXJobEntity existing = new AgentXJobEntity();
        existing.setJobId("job-existing");
        when(jobRepository.findFirstByToolCallIdOrderByCreateTimeDesc("call-1"))
                .thenReturn(Optional.of(existing));

        AgentXJobEntity job = service.createWait(context(), spec(), "call-1");

        assertEquals("job-existing", job.getJobId());
        verify(jobRepository, never()).save(any(AgentXJobEntity.class));
    }

    @Test
    void secondActiveWaitIsRejected() {
        AgentXJobEntity running = new AgentXJobEntity();
        running.setJobId("job-1");
        when(jobRepository.findFirstBySessionIdAndKindAndStatusOrderByCreateTimeDesc(
                "s1", AgentXJobEntity.KIND_WAIT, AgentXJobEntity.STATUS_WAITING))
                .thenReturn(Optional.of(running));

        assertThrows(IllegalStateException.class, () -> service.createWait(context(), spec(), "call-2"));
    }

    @Test
    void cancelActiveWaitResumesTurnWithCancelledResult() {
        AgentXJobEntity job = new AgentXJobEntity();
        job.setJobId("job-1");
        job.setSessionId("s1");
        job.setTurnId("t1");
        job.setOwnerId("alice");
        job.setKind(AgentXJobEntity.KIND_WAIT);
        job.setStatus(AgentXJobEntity.STATUS_WAITING);
        job.setToolCallId("call-1");
        job.setToolName("wait_for");
        job.setProbeTool("query_db");
        job.setIntervalSeconds(10);
        when(jobRepository.findFirstBySessionIdAndTurnIdAndKindAndStatus(
                "s1", "t1", AgentXJobEntity.KIND_WAIT, AgentXJobEntity.STATUS_WAITING))
                .thenReturn(Optional.of(job));
        when(jobRepository.cancel(eq("job-1"), eq("s1"), any(), anyString(), anyString(), any()))
                .thenReturn(1);
        when(chatService.resumeWaiting(any(), anyString(), anyString(), any())).thenReturn(true);

        assertTrue(service.cancelActiveWait("s1", "t1", "用户停止等待"));

        ArgumentCaptor<String> text = ArgumentCaptor.forClass(String.class);
        verify(chatService).resumeWaiting(any(AgentXJobEntity.class), text.capture(),
                eq("wait_progress"), any());
        assertTrue(text.getValue().contains("用户取消了等待"), text.getValue());
    }

    @Test
    void noActiveWaitMeansStopIsNotHandledHere() {
        when(jobRepository.findFirstBySessionIdAndTurnIdAndKindAndStatus(
                "s1", "t1", AgentXJobEntity.KIND_WAIT, AgentXJobEntity.STATUS_WAITING))
                .thenReturn(Optional.empty());

        assertFalse(service.cancelActiveWait("s1", "t1", "停止"));
        verify(chatService, never()).resumeWaiting(any(), anyString(), anyString(), any());
    }

    @Test
    void conditionInvalidHintIsAppendedToModelText() {
        AgentXJobEntity job = new AgentXJobEntity();
        job.setJobId("job-1");
        job.setLastProbeResult("{\"state\":\"RUNNING\"}");

        String text = service.buildWaitResultText(job, AgentXJobEntity.TAG_CONDITION_INVALID,
                "$.status 在本次探测结果中不存在。可用路径：$.state=\"RUNNING\"。");

        assertTrue(text.contains("等待条件取不到值"), text);
        assertTrue(text.contains("$.state"), text);
        assertTrue(text.contains("重新调用 wait_for"), text);
    }

    @Test
    void waitStateMapsToFrontendVocabulary() {
        assertEquals("satisfied", AgentXScheduleService.waitState(AgentXJobEntity.TAG_SATISFIED));
        assertEquals("timeout", AgentXScheduleService.waitState(AgentXJobEntity.TAG_DEADLINE));
        assertEquals("invalid", AgentXScheduleService.waitState(AgentXJobEntity.TAG_CONDITION_INVALID));
        assertEquals("cancelled", AgentXScheduleService.waitState(AgentXJobEntity.TAG_CANCELLED));
        assertEquals("failed", AgentXScheduleService.waitState(AgentXJobEntity.TAG_PROBE_ERROR));
    }

    @Test
    void requeueStaleJobsReturnsInterruptedWorkToQueues() {
        when(jobRepository.requeueStale(eq(AgentXJobEntity.KIND_WAIT),
                eq(AgentXJobEntity.STATUS_RESUMING), eq(AgentXJobEntity.STATUS_WAITING), any()))
                .thenReturn(2);
        when(jobRepository.requeueStale(eq(AgentXJobEntity.KIND_SCHEDULE),
                eq(AgentXJobEntity.STATUS_RESUMING), eq(AgentXJobEntity.STATUS_SCHEDULED), any()))
                .thenReturn(1);

        assertEquals(3, service.requeueStaleJobs());
        verify(jobRepository).requeueStale(eq(AgentXJobEntity.KIND_WAIT),
                eq(AgentXJobEntity.STATUS_RESUMING), eq(AgentXJobEntity.STATUS_WAITING), any());
        verify(jobRepository).requeueStale(eq(AgentXJobEntity.KIND_SCHEDULE),
                eq(AgentXJobEntity.STATUS_RESUMING), eq(AgentXJobEntity.STATUS_SCHEDULED), any());
    }

    private AgentXScheduleService.WaitSpec spec() {
        return new AgentXScheduleService.WaitSpec("query_db", Map.of(),
                new ProbeCondition.Condition("$.status", "eq", "DONE"), null, 10, 600, "等待");
    }

    private AgentXToolContext context() {
        return new AgentXToolContext("s1", "t1", AgentXSelection.empty(),
                new ToolExecutionContext.Snapshot("s1",
                        new UserContext.CurrentUser("alice", "USER", false), null, Map.of()));
    }

    private AgentXSessionEntity session() {
        AgentXSessionEntity session = new AgentXSessionEntity();
        session.setSessionId("s1");
        session.setOwnerId("alice");
        session.setModel("gpt-test");
        session.setStatus(AgentXSessionEntity.STATUS_RUNNING);
        return session;
    }
}
