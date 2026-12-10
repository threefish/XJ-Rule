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

package cn.xjbpm.rule.agentx.session;

import cn.xjbpm.rule.agentx.analytics.AgentXDispatchRecorder;
import cn.xjbpm.rule.agentx.config.AgentXProperties;
import cn.xjbpm.rule.agentx.stream.AgentXEventStore;
import cn.xjbpm.rule.agentx.stream.AgentXStreamRegistry;
import cn.xjbpm.rule.repository.AgentXSessionRepository;
import cn.xjbpm.rule.repository.entity.AgentXSessionEntity;
import cn.xjbpm.rule.vo.AgentXChatVO;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * 快照必须携带权限档位：前端断线重连/历史会话恢复以此为准，缺失会被误判为 AUTO。
 */
class AgentXSnapshotPermissionTest {

    private AgentXSessionRepository sessionRepository;
    private AgentXTurnService turnService;
    private AgentXMessageService messageService;
    private AgentXEventStore eventStore;
    private AgentXProperties properties;
    private AgentXSnapshotService service;

    @BeforeEach
    void setUp() {
        sessionRepository = mock(AgentXSessionRepository.class);
        turnService = mock(AgentXTurnService.class);
        messageService = mock(AgentXMessageService.class);
        eventStore = mock(AgentXEventStore.class);
        properties = mock(AgentXProperties.class);
        service = new AgentXSnapshotService(sessionRepository, mock(AgentXSessionService.class), turnService,
                messageService, eventStore, mock(AgentXStreamRegistry.class), properties, new ObjectMapper(),
                mock(AgentXDispatchRecorder.class));
    }

    @Test
    void nullModeFallsBackToAuto() {
        AgentXChatVO.SnapshotSession session = sessionView(null, null);
        assertThat(session.getPermissionMode()).isEqualTo("AUTO");
        assertThat(session.getPermissionTools()).isNull();
    }

    @Test
    void illegalModeFallsBackToAuto() {
        AgentXChatVO.SnapshotSession session = sessionView("WHATEVER", null);
        assertThat(session.getPermissionMode()).isEqualTo("AUTO");
    }

    @Test
    void emptyToolsJsonStaysEmptyInsteadOfDefault() {
        AgentXChatVO.SnapshotSession session = sessionView("SELECTIVE", "[]");
        assertThat(session.getPermissionMode()).isEqualTo("SELECTIVE");
        assertThat(session.getPermissionTools()).isEmpty();
    }

    @Test
    void selectiveExplicitToolsAreReturned() {
        AgentXChatVO.SnapshotSession session = sessionView("SELECTIVE",
                "[\"memory_save\",\"execute_db_ddl\"]");
        assertThat(session.getPermissionTools()).containsExactlyInAnyOrder("memory_save", "execute_db_ddl");
    }

    @Test
    void fullModeKeepsNullTools() {
        AgentXChatVO.SnapshotSession session = sessionView("FULL", null);
        assertThat(session.getPermissionMode()).isEqualTo("FULL");
        assertThat(session.getPermissionTools()).isNull();
    }

    private AgentXChatVO.SnapshotSession sessionView(String mode, String toolsJson) {
        AgentXSessionEntity entity = new AgentXSessionEntity();
        entity.setSessionId("s1");
        entity.setTitle("t");
        entity.setPermissionMode(mode);
        entity.setPermissionToolsJson(toolsJson);
        when(sessionRepository.findById("s1")).thenReturn(Optional.of(entity));
        when(turnService.listBySession("s1")).thenReturn(List.of());
        when(properties.getSnapshotMessages()).thenReturn(20);
        when(messageService.recent("s1", 20)).thenReturn(List.of());
        when(properties.getReplayLimit()).thenReturn(20);
        when(eventStore.recent("s1", 20)).thenReturn(List.of());
        when(eventStore.lastSeq("s1")).thenReturn(0L);
        when(turnService.currentRunning("s1")).thenReturn(Optional.empty());
        return service.snapshot("s1").getSession();
    }
}
