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

import cn.xjbpm.rule.repository.AgentXSessionRepository;
import cn.xjbpm.rule.repository.entity.AgentXSessionEntity;
import org.junit.jupiter.api.Test;

import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * 规则侧会话归属查询：不存在、已删除、归属为空一律视为没有 owner。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
class AgentXSessionOwnerLookupTest {

    private final AgentXSessionRepository sessionRepository = mock(AgentXSessionRepository.class);
    private final AgentXSessionOwnerLookup lookup = new AgentXSessionOwnerLookup(sessionRepository);

    @Test
    void returnsOwnerOfActiveSession() {
        when(sessionRepository.findById("s1")).thenReturn(Optional.of(session("alice", false)));

        assertThat(lookup.ownerOf("s1")).contains("alice");
    }

    @Test
    void blankSessionIdHasNoOwner() {
        assertThat(lookup.ownerOf(" ")).isEmpty();
        assertThat(lookup.ownerOf(null)).isEmpty();
    }

    @Test
    void deletedSessionHasNoOwner() {
        when(sessionRepository.findById("s1")).thenReturn(Optional.of(session("alice", true)));

        assertThat(lookup.ownerOf("s1")).isEmpty();
    }

    @Test
    void blankOwnerIsTreatedAsMissing() {
        when(sessionRepository.findById("s1")).thenReturn(Optional.of(session(" ", false)));

        assertThat(lookup.ownerOf("s1")).isEmpty();
    }

    private static AgentXSessionEntity session(String ownerId, boolean deleted) {
        AgentXSessionEntity entity = new AgentXSessionEntity();
        entity.setOwnerId(ownerId);
        entity.setDeleted(deleted);
        return entity;
    }
}
