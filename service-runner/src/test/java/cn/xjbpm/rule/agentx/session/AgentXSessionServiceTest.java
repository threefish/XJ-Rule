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

import cn.xjbpm.rule.agentx.AgentXException;
import cn.xjbpm.rule.agentx.stream.AgentXStreamRegistry;
import cn.xjbpm.rule.repository.AgentXSessionRepository;
import cn.xjbpm.rule.repository.entity.AgentXSessionEntity;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 外部通道按确定性会话 ID 建会话：同一条聊天窗口始终落在同一个会话与同一个执行账号上。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
class AgentXSessionServiceTest {

    private AgentXSessionRepository repository;
    private AgentXSessionService service;

    @BeforeEach
    void setUp() {
        repository = mock(AgentXSessionRepository.class);
        service = new AgentXSessionService(repository, mock(AgentXStreamRegistry.class));
        when(repository.save(any())).thenAnswer(invocation -> invocation.getArgument(0));
    }

    @Test
    void ensureCreatesSessionWithGivenIdAndPermissionColumns() {
        when(repository.findById("sid")).thenReturn(Optional.empty());

        AgentXSessionEntity entity = service.ensure("zhangsan", "sid", "企业微信 · 张三", "gpt-4o", 3L,
                "SELECTIVE", "[\"execute_ruleflow\"]");

        assertThat(entity.getSessionId()).isEqualTo("sid");
        assertThat(entity.getOwnerId()).isEqualTo("zhangsan");
        assertThat(entity.getTitle()).isEqualTo("企业微信 · 张三");
        assertThat(entity.getModel()).isEqualTo("gpt-4o");
        assertThat(entity.getProviderId()).isEqualTo(3L);
        assertThat(entity.getStatus()).isEqualTo(AgentXSessionEntity.STATUS_IDLE);
        assertThat(entity.getPlanMode()).isFalse();
        assertThat(entity.getDeleted()).isFalse();
        assertThat(entity.getPermissionMode()).isEqualTo("SELECTIVE");
        assertThat(entity.getPermissionToolsJson()).isEqualTo("[\"execute_ruleflow\"]");
    }

    @Test
    void ensureDropsToolsColumnForNonSelectiveModes() {
        when(repository.findById("sid")).thenReturn(Optional.empty());

        AgentXSessionEntity entity = service.ensure("zhangsan", "sid", "t", "m", null, "AUTO", "[\"x\"]");

        assertThat(entity.getPermissionMode()).isEqualTo("AUTO");
        assertThat(entity.getPermissionToolsJson()).isNull();
    }

    @Test
    void ensureAlignsModelAndPermissionOnExistingSession() {
        AgentXSessionEntity existing = session("alice", "old-model", "AUTO", null);
        when(repository.findById("sid")).thenReturn(Optional.of(existing));

        AgentXSessionEntity entity = service.ensure("alice", "sid", "t", "new-model", 7L,
                "SELECTIVE", "[]");

        assertThat(entity.getModel()).isEqualTo("new-model");
        assertThat(entity.getProviderId()).isEqualTo(7L);
        assertThat(entity.getPermissionMode()).isEqualTo("SELECTIVE");
        // "[]" 与 null 语义不同：前者仅 DDL，后者默认全部写工具
        assertThat(entity.getPermissionToolsJson()).isEqualTo("[]");
        verify(repository).save(existing);
    }

    @Test
    void ensureLeavesUnchangedSessionUntouched() {
        AgentXSessionEntity existing = session("alice", "model", "SELECTIVE", "[]");
        existing.setProviderId(2L);
        when(repository.findById("sid")).thenReturn(Optional.of(existing));

        AgentXSessionEntity entity = service.ensure("alice", "sid", "ignored", "model", 2L,
                "SELECTIVE", "[]");

        assertThat(entity).isSameAs(existing);
        // title 只在新建时使用；已存在会话不因 IM 昵称变化被改名
        assertThat(entity.getTitle()).isEqualTo("会话");
        verify(repository, never()).save(any());
    }

    @Test
    void ensureRejectsOwnerMismatch() {
        when(repository.findById("sid")).thenReturn(Optional.of(session("alice", "model", "AUTO", null)));

        assertThatThrownBy(() -> service.ensure("bob", "sid", "t", "model", null, "AUTO", null))
                .isInstanceOf(AgentXException.class)
                .extracting("code").isEqualTo(AgentXException.CODE_NOT_FOUND);
    }

    @Test
    void ensureReplacesDeletedSession() {
        AgentXSessionEntity deleted = session("alice", "model", "AUTO", null);
        deleted.setDeleted(true);
        when(repository.findById("sid")).thenReturn(Optional.of(deleted));

        AgentXSessionEntity entity = service.ensure("alice", "sid", "t", "model", null, "AUTO", null);

        assertThat(entity).isNotSameAs(deleted);
        assertThat(entity.getDeleted()).isFalse();
    }

    @Test
    void updatePermissionClearsToolsForFullAndAuto() {
        AgentXSessionEntity existing = session("alice", "model", "SELECTIVE", "[\"x\"]");
        when(repository.findById("sid")).thenReturn(Optional.of(existing));

        service.updatePermission("sid", "FULL", "[\"x\"]");

        assertThat(existing.getPermissionMode()).isEqualTo("FULL");
        assertThat(existing.getPermissionToolsJson()).isNull();
    }

    @Test
    void updatePermissionKeepsNullAndEmptySemanticsForSelective() {
        AgentXSessionEntity existing = session("alice", "model", "AUTO", null);
        when(repository.findById("sid")).thenReturn(Optional.of(existing));

        service.updatePermission("sid", "SELECTIVE", null);

        assertThat(existing.getPermissionMode()).isEqualTo("SELECTIVE");
        // null = 默认全部写工具
        assertThat(existing.getPermissionToolsJson()).isNull();

        service.updatePermission("sid", "SELECTIVE", "[]");

        // "[]" = 仅 DDL
        assertThat(existing.getPermissionToolsJson()).isEqualTo("[]");
    }

    @Test
    void saveLearnedWindowClampsAndSkipsUnchanged() {
        AgentXSessionEntity existing = session("alice", "model", "AUTO", null);
        when(repository.findById("sid")).thenReturn(Optional.of(existing));

        assertThat(service.saveLearnedWindow("sid", 200000)).isTrue();
        assertThat(existing.getLearnedContextWindow()).isEqualTo(200000);

        assertThat(service.saveLearnedWindow("sid", 200000)).isFalse();
        assertThat(service.saveLearnedWindow("sid", 10)).isTrue();
        assertThat(existing.getLearnedContextWindow()).isEqualTo(AgentXSessionService.MIN_LEARNED_WINDOW);
    }

    @Test
    void switchingModelResetsLearnedWindow() {
        AgentXSessionEntity existing = session("alice", "model-a", "AUTO", null);
        existing.setLearnedContextWindow(64000);
        when(repository.findById("sid")).thenReturn(Optional.of(existing));

        service.updateModel("sid", "model-b", null);

        assertThat(existing.getLearnedContextWindow()).isNull();
    }

    private static AgentXSessionEntity session(String ownerId, String model, String mode, String toolsJson) {
        AgentXSessionEntity entity = new AgentXSessionEntity();
        entity.setSessionId("sid");
        entity.setOwnerId(ownerId);
        entity.setTitle("会话");
        entity.setModel(model);
        entity.setStatus(AgentXSessionEntity.STATUS_IDLE);
        entity.setPermissionMode(mode);
        entity.setPermissionToolsJson(toolsJson);
        entity.setDeleted(false);
        return entity;
    }
}
