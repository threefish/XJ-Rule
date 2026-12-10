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
package cn.xjbpm.rule.agentx.analytics;

import cn.xjbpm.rule.agentx.config.AgentXProperties;
import cn.xjbpm.rule.agentx.session.AgentXTurnService;
import cn.xjbpm.rule.repository.AgentXDispatchRepository;
import cn.xjbpm.rule.repository.AgentXSessionRepository;
import cn.xjbpm.rule.repository.AgentXTurnRepository;
import cn.xjbpm.rule.repository.entity.AgentXDispatchEntity;
import cn.xjbpm.rule.repository.entity.AgentXToolCallEntity;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 调度采集器：父结果与子结束两条权威的合并规则、唯一候选推断、回合收敛与异常隔离。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
class AgentXDispatchRecorderTest {

    private static final String SESSION = "session-1";
    private static final String TURN = "turn-1";
    private static final String TOOL = "tool-call-1";
    private static final String RUN = "run-1";
    private static final String AGENT = "customer-service";

    private AgentXDispatchRepository repository;
    private AgentXTurnRepository turnRepository;
    private AgentXTurnService turnService;
    private AgentXProperties properties;
    private AgentXDispatchRecorder recorder;
    private AgentXDispatchEntity[] holder;

    @BeforeEach
    void setUp() {
        repository = mock(AgentXDispatchRepository.class);
        turnRepository = mock(AgentXTurnRepository.class);
        turnService = mock(AgentXTurnService.class);
        AgentXSessionRepository sessionRepository = mock(AgentXSessionRepository.class);
        properties = new AgentXProperties();
        recorder = new AgentXDispatchRecorder(repository, turnRepository, sessionRepository, turnService,
                properties);
        holder = new AgentXDispatchEntity[1];
        when(sessionRepository.findById(SESSION)).thenReturn(Optional.empty());
        when(repository.save(any())).thenAnswer(invocation -> {
            holder[0] = invocation.getArgument(0);
            return holder[0];
        });
    }

    @Test
    void parentOkWithoutChildFailureMarksDone() {
        when(repository.findByTurnIdAndParentSpawnToolCallId(TURN, TOOL)).thenReturn(Optional.empty());

        recorder.onSpawnRequest(SESSION, TURN, TOOL, AGENT, "客服助手", 1L);
        recorder.onSpawnResult(SESSION, TURN, TOOL, AGENT, "客服助手",
                AgentXToolCallEntity.STATE_SUCCESS, "ok", null, 2L);

        AgentXDispatchEntity row = holder[0];
        assertEquals(AgentXDispatchEntity.OUTCOME_DONE, row.getTerminalOutcome());
        assertEquals(AgentXDispatchEntity.AUTHORITY_PARENT_RESULT, row.getTerminalAuthority());
        assertEquals(AgentXDispatchEntity.DISPATCH_ACCEPTED, row.getDispatchStatus());
        assertNotNull(row.getTerminalAt());
        assertFalse(Boolean.TRUE.equals(row.getConflictFlag()));
    }

    @Test
    void parentOkWithFailedChildBecomesUnknownConflict() {
        when(repository.findByTurnIdAndParentSpawnToolCallId(TURN, TOOL))
                .thenReturn(Optional.empty())
                .thenAnswer(invocation -> Optional.of(holder[0]));

        recorder.onSpawnRequest(SESSION, TURN, TOOL, AGENT, "客服助手", 1L);
        holder[0].setTerminalOutcome(AgentXDispatchEntity.OUTCOME_ERROR);

        recorder.onSpawnResult(SESSION, TURN, TOOL, AGENT, "客服助手",
                AgentXToolCallEntity.STATE_SUCCESS, "ok", null, 2L);

        AgentXDispatchEntity row = holder[0];
        assertEquals(AgentXDispatchEntity.OUTCOME_UNKNOWN, row.getTerminalOutcome());
        assertTrue(row.getConflictFlag());
        assertEquals("PARENT_CHILD_CONFLICT", row.getErrorCode());
        assertEquals(AgentXDispatchEntity.AUTHORITY_PARENT_RESULT, row.getTerminalAuthority());
    }

    @Test
    void parentTimeoutOverridesChildDone() {
        when(repository.findByTurnIdAndParentSpawnToolCallId(TURN, TOOL))
                .thenReturn(Optional.empty())
                .thenAnswer(invocation -> Optional.of(holder[0]));

        recorder.onSpawnRequest(SESSION, TURN, TOOL, AGENT, "客服助手", 1L);
        holder[0].setTerminalOutcome(AgentXDispatchEntity.OUTCOME_DONE);
        holder[0].setStartedAt(holder[0].getRequestedAt().plusSeconds(1));
        holder[0].setEndedAt(holder[0].getStartedAt().plusSeconds(2));

        recorder.onSpawnResult(SESSION, TURN, TOOL, AGENT, "客服助手",
                AgentXToolCallEntity.STATE_SUCCESS, "timeout", "超过 180s", 2L);

        AgentXDispatchEntity row = holder[0];
        assertEquals(AgentXDispatchEntity.OUTCOME_TIMEOUT, row.getTerminalOutcome());
        assertEquals("SPAWN_TIMEOUT", row.getErrorCode());
        assertEquals("超过 180s", row.getErrorMessage());
        assertEquals(AgentXDispatchEntity.AUTHORITY_PARENT_RESULT, row.getTerminalAuthority());
    }

    @Test
    void childStartInfersSinglePendingRequest() {
        when(repository.findByTurnIdAndFrameworkRunId(TURN, RUN)).thenReturn(Optional.empty());
        when(repository.findPendingRequests(TURN, AGENT, AgentXDispatchEntity.LINK_NONE))
                .thenAnswer(invocation -> List.of(holder[0]));

        recorder.onSpawnRequest(SESSION, TURN, TOOL, AGENT, "客服助手", 1L);
        recorder.onChildStart(SESSION, TURN, RUN, AGENT, "客服助手", "child-session", "subagent", 2L);

        AgentXDispatchEntity row = holder[0];
        assertEquals(AgentXDispatchEntity.LINK_INFERRED, row.getLinkStatus());
        assertEquals(RUN, row.getFrameworkRunId());
        assertNotNull(row.getStartedAt());
        assertEquals(AgentXDispatchEntity.RUN_RUNNING, row.getRunStatus());
    }

    @Test
    void childStartWithMultipleCandidatesMarksAmbiguousAndStopsInference() {
        when(repository.findByTurnIdAndFrameworkRunId(TURN, RUN)).thenReturn(Optional.empty());
        AgentXDispatchEntity first = newRequest();
        AgentXDispatchEntity second = newRequest();
        when(repository.findPendingRequests(TURN, AGENT, AgentXDispatchEntity.LINK_NONE))
                .thenReturn(List.of(first, second));

        recorder.onChildStart(SESSION, TURN, RUN, AGENT, "客服助手", "child-session", "subagent", 9L);

        assertEquals(AgentXDispatchEntity.LINK_AMBIGUOUS, first.getLinkStatus());
        assertEquals(AgentXDispatchEntity.LINK_AMBIGUOUS, second.getLinkStatus());
        assertNull(first.getFrameworkRunId());
        assertNull(second.getFrameworkRunId());
        assertEquals(AgentXDispatchEntity.LINK_AMBIGUOUS, holder[0].getLinkStatus());
        assertNull(holder[0].getParentSpawnToolCallId());
        assertEquals(RUN, holder[0].getFrameworkRunId());
    }

    @Test
    void turnFinishedConvergesOpenDispatchesWithoutGuessingOutcome() {
        AgentXDispatchEntity started = newRequest();
        started.setStartedAt(started.getRequestedAt());
        started.setRunStatus(AgentXDispatchEntity.RUN_RUNNING);
        AgentXDispatchEntity notStarted = newRequest();
        when(repository.findByTurnIdAndTerminalAtIsNull(TURN)).thenReturn(List.of(started, notStarted));

        assertTrue(recorder.onTurnFinished(SESSION, TURN, "ERROR"));

        assertEquals(AgentXDispatchEntity.OUTCOME_ERROR, started.getTerminalOutcome());
        assertEquals(AgentXDispatchEntity.AUTHORITY_TURN_FINISH, started.getTerminalAuthority());
        assertEquals(AgentXDispatchEntity.OUTCOME_NO_START, notStarted.getTerminalOutcome());
        assertEquals(AgentXDispatchEntity.AUTHORITY_TURN_FINISH, notStarted.getTerminalAuthority());
    }

    @Test
    void childEndAfterTurnFinishDoesNotOverwriteConvergedOutcome() {
        AgentXDispatchEntity row = newRequest();
        row.setTerminalOutcome(AgentXDispatchEntity.OUTCOME_INTERRUPTED);
        row.setTerminalAuthority(AgentXDispatchEntity.AUTHORITY_TURN_FINISH);
        when(repository.findByTurnIdAndFrameworkRunId(TURN, RUN)).thenReturn(Optional.of(row));

        recorder.onChildEnd(TURN, RUN, "迟到的子结束", 5L);

        assertEquals(AgentXDispatchEntity.OUTCOME_INTERRUPTED, row.getTerminalOutcome());
        assertEquals(AgentXDispatchEntity.AUTHORITY_TURN_FINISH, row.getTerminalAuthority());
        assertEquals(5L, row.getEndEventSeq());
    }

    @Test
    void childUsageDeduplicatesByEventSeq() {
        AgentXDispatchEntity row = newRequest();
        row.setStartedAt(row.getRequestedAt());
        row.setLastUsageEventSeq(10L);
        when(repository.findByTurnIdAndFrameworkRunId(TURN, RUN)).thenReturn(Optional.of(row));

        recorder.onChildUsage(TURN, RUN, 100L, 20L, 9L);
        assertNull(row.getTokensIn());

        recorder.onChildUsage(TURN, RUN, 100L, 20L, 11L);
        assertEquals(100L, row.getTokensIn());
        assertEquals(20L, row.getTokensOut());
        assertEquals(11L, row.getLastUsageEventSeq());
    }

    @Test
    void repositoryFailureDoesNotEscape() {
        when(repository.findByTurnIdAndParentSpawnToolCallId(TURN, TOOL)).thenReturn(Optional.empty());
        when(repository.save(any())).thenThrow(new IllegalStateException("db down"));

        assertDoesNotThrow(() ->
                recorder.onSpawnRequest(SESSION, TURN, TOOL, AGENT, "客服助手", 1L));
        assertDoesNotThrow(() -> recorder.onChildEnd(TURN, RUN, "ok", 2L));
        assertDoesNotThrow(() -> recorder.onMainUsage(TURN, 1L, 1L, 3L));
    }

    @Test
    void disabledAnalyticsSkipsAllWrites() {
        properties.getAnalytics().setEnabled(false);

        recorder.onSpawnRequest(SESSION, TURN, TOOL, AGENT, "客服助手", 1L);
        recorder.onSpawnResult(SESSION, TURN, TOOL, AGENT, "客服助手",
                AgentXToolCallEntity.STATE_SUCCESS, "ok", null, 2L);
        recorder.onChildStart(SESSION, TURN, RUN, AGENT, "客服助手", "child", "subagent", 3L);
        recorder.onMainUsage(TURN, 1L, 1L, 4L);
        recorder.onTurnFinished(SESSION, TURN, "DONE");

        verify(repository, never()).save(any());
        verify(turnService, never()).addMainUsage(any(), anyLong(), anyLong(), any());
    }

    private AgentXDispatchEntity newRequest() {
        AgentXDispatchEntity row = new AgentXDispatchEntity();
        row.setDispatchId(java.util.UUID.randomUUID().toString());
        row.setSessionId(SESSION);
        row.setTurnId(TURN);
        row.setAgentKey(AGENT);
        row.setRequestedAt(java.time.LocalDateTime.now());
        row.setLinkStatus(AgentXDispatchEntity.LINK_NONE);
        row.setDispatchStatus(AgentXDispatchEntity.DISPATCH_REQUESTED);
        row.setRunStatus(AgentXDispatchEntity.RUN_NOT_STARTED);
        row.setRevision(0);
        return row;
    }
}
