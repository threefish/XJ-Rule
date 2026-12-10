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
import cn.xjbpm.rule.repository.AgentXSessionRepository;
import cn.xjbpm.rule.repository.AgentXToolCallRepository;
import cn.xjbpm.rule.repository.entity.AgentXSessionEntity;
import cn.xjbpm.rule.repository.entity.AgentXToolCallEntity;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.dao.DataIntegrityViolationException;

import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 埋点采集器：成功路径写执行/总耗时，重复结束与写库异常都不外溢。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
class AgentXToolCallRecorderTest {

    private AgentXToolCallRepository repository;
    private AgentXSessionRepository sessionRepository;
    private AgentXProperties properties;
    private AgentXToolCallRecorder recorder;

    @BeforeEach
    void setUp() {
        repository = mock(AgentXToolCallRepository.class);
        sessionRepository = mock(AgentXSessionRepository.class);
        properties = new AgentXProperties();
        recorder = new AgentXToolCallRecorder(repository, sessionRepository, properties);

        AgentXSessionEntity session = new AgentXSessionEntity();
        session.setSessionId("s1");
        session.setOwnerId("alice");
        session.setMainAgentId(7L);
        when(sessionRepository.findById(anyString())).thenReturn(Optional.of(session));
    }

    @Test
    void recordsExecAndTotalDuration() {
        recorder.onCallStart("s1", "t1", "call-1", "search_knowledge", null);
        recorder.onResultStart("s1", "t1", "call-1", "search_knowledge", null);
        recorder.onResultEnd("s1", "t1", "call-1", "search_knowledge", null, "SUCCESS", 120, 8000,
                "{\"ok\":true}");

        ArgumentCaptor<AgentXToolCallEntity> captor = ArgumentCaptor.forClass(AgentXToolCallEntity.class);
        verify(repository).save(captor.capture());
        AgentXToolCallEntity saved = captor.getValue();
        assertEquals("s1", saved.getSessionId());
        assertEquals("t1", saved.getTurnId());
        assertEquals("call-1", saved.getToolCallId());
        assertEquals("alice", saved.getOwnerId());
        assertEquals(7L, saved.getMainAgentId());
        assertEquals("SUCCESS", saved.getState());
        assertEquals(120, saved.getArgsChars());
        assertEquals(8000, saved.getResultChars());
        assertNull(saved.getErrorCode());
        assertNull(saved.getErrorMessage());
        assertNotNull(saved.getExecMs());
        assertTrue(saved.getTotalMs() >= saved.getExecMs());
        assertNotNull(saved.getStartedAt());
        assertNotNull(saved.getFinishedAt());
    }

    @Test
    void missingStartStillRecordsWithoutExecDuration() {
        recorder.onResultEnd("s1", "t1", "call-2", "query_db", "sub-1", "ERROR", 10, 20,
                "TOOL_ERROR: Table 'x' doesn't exist");

        ArgumentCaptor<AgentXToolCallEntity> captor = ArgumentCaptor.forClass(AgentXToolCallEntity.class);
        verify(repository).save(captor.capture());
        AgentXToolCallEntity saved = captor.getValue();
        assertNull(saved.getExecMs());
        assertNotNull(saved.getTotalMs());
        assertEquals("sub-1", saved.getSource());
        assertEquals("TOOL_ERROR", saved.getErrorCode());
        assertEquals("TOOL_ERROR: Table 'x' doesn't exist", saved.getErrorMessage());
    }

    @Test
    void deniedCallRecordsUserDeniedCode() {
        recorder.onResultEnd("s1", "t1", "call-6", "execute_db_write", null, "DENIED", 4, 0, null);

        ArgumentCaptor<AgentXToolCallEntity> captor = ArgumentCaptor.forClass(AgentXToolCallEntity.class);
        verify(repository).save(captor.capture());
        AgentXToolCallEntity saved = captor.getValue();
        assertEquals("USER_DENIED", saved.getErrorCode());
        assertNull(saved.getErrorMessage());
    }

    @Test
    void duplicateEndIsSwallowed() {
        doThrow(new DataIntegrityViolationException("duplicate"))
                .when(repository).save(any(AgentXToolCallEntity.class));

        recorder.onCallStart("s1", "t1", "call-3", "run_flow", null);
        recorder.onResultStart("s1", "t1", "call-3", "run_flow", null);
        recorder.onResultEnd("s1", "t1", "call-3", "run_flow", null, "SUCCESS", 1, 1, "ok");
        recorder.onResultEnd("s1", "t1", "call-3", "run_flow", null, "SUCCESS", 1, 1, "ok");

        verify(repository, times(2)).save(any(AgentXToolCallEntity.class));
    }

    @Test
    void repositoryFailureDoesNotPropagate() {
        doThrow(new IllegalStateException("db down"))
                .when(repository).save(any(AgentXToolCallEntity.class));

        recorder.onResultEnd("s1", "t1", "call-4", "run_flow", null, "SUCCESS", 1, 1, "ok");

        verify(repository).save(any(AgentXToolCallEntity.class));
    }

    @Test
    void disabledSkipsEverything() {
        properties.getAnalytics().setEnabled(false);

        recorder.onCallStart("s1", "t1", "call-5", "run_flow", null);
        recorder.onResultStart("s1", "t1", "call-5", "run_flow", null);
        recorder.onResultEnd("s1", "t1", "call-5", "run_flow", null, "SUCCESS", 1, 1, "ok");

        verify(repository, never()).save(any(AgentXToolCallEntity.class));
        verify(sessionRepository, never()).findById(anyString());
    }
}
