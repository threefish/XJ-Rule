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
package cn.xjbpm.rule.api;

import cn.xjbpm.rule.agentx.session.AgentXSessionService;
import cn.xjbpm.rule.agentx.stream.AgentXStreamRegistry;
import cn.xjbpm.rule.repository.AgentXSessionRepository;
import cn.xjbpm.rule.repository.entity.AgentXSessionEntity;
import cn.xjbpm.rule.vo.AgentXSessionVO;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * 会话权限列语义：NULL→AUTO、空列表→仅 DDL、非法值兜底、非选择性模式清空工具列。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
class AgentXSessionPermissionTest {

    @Test
    void nullModeDisplaysAsAuto() {
        AgentXSessionEntity entity = session(null, null);

        AgentXSessionVO.SessionItem item = AgentXSessionVO.SessionItem.from(entity);

        assertEquals("AUTO", item.getPermissionMode());
        assertNull(item.getPermissionTools());
    }

    @Test
    void emptyToolsStayDistinctFromDefault() {
        AgentXSessionEntity entity = session("SELECTIVE", "[]");

        AgentXSessionVO.SessionItem item = AgentXSessionVO.SessionItem.from(entity);

        assertEquals("SELECTIVE", item.getPermissionMode());
        assertEquals(List.of(), item.getPermissionTools());
    }

    @Test
    void illegalStoredValuesFallBackToAuto() {
        AgentXSessionEntity entity = session("NOPE", "not-json");

        AgentXSessionVO.SessionItem item = AgentXSessionVO.SessionItem.from(entity);

        assertEquals("AUTO", item.getPermissionMode());
        assertNull(item.getPermissionTools());
    }

    @Test
    void updatePermissionKeepsToolsOnlyForSelective() {
        AgentXSessionRepository repository = mock(AgentXSessionRepository.class);
        AgentXSessionService service = new AgentXSessionService(repository,
                mock(AgentXStreamRegistry.class));
        AgentXSessionEntity entity = session(null, null);
        when(repository.findById("s1")).thenReturn(Optional.of(entity));
        when(repository.save(any())).thenAnswer(invocation -> invocation.getArgument(0));

        service.updatePermission("s1", "SELECTIVE", "[\"memory_save\"]");
        assertEquals("SELECTIVE", entity.getPermissionMode());
        assertEquals("[\"memory_save\"]", entity.getPermissionToolsJson());

        service.updatePermission("s1", "FULL", "[\"memory_save\"]");
        assertEquals("FULL", entity.getPermissionMode());
        assertNull(entity.getPermissionToolsJson(), "非选择性模式不保留工具列表");
    }

    private static AgentXSessionEntity session(String mode, String toolsJson) {
        AgentXSessionEntity entity = new AgentXSessionEntity();
        entity.setSessionId("s1");
        entity.setPermissionMode(mode);
        entity.setPermissionToolsJson(toolsJson);
        return entity;
    }
}
