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
package cn.xjbpm.rule.agentx.subagent;

import cn.xjbpm.rule.repository.SubagentDefinitionRepository;
import cn.xjbpm.rule.repository.entity.SubagentDefinitionEntity;
import cn.xjbpm.rule.vo.SubagentVO;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 管理服务：唯一键/保留名、工具范围硬约束、轮次范围、内置保护与重置、启停。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
class SubagentDefinitionServiceTest {

    private SubagentDefinitionRepository repository;
    private SubagentDefinitionService service;

    @BeforeEach
    void setUp() {
        repository = mock(SubagentDefinitionRepository.class);
        service = new SubagentDefinitionService(repository, new SubagentSeed());
    }

    @Test
    void createRejectsDuplicateAndReservedKeys() {
        when(repository.findByAgentKey("explorer")).thenReturn(Optional.of(new SubagentDefinitionEntity()));

        IllegalArgumentException duplicate = assertThrows(IllegalArgumentException.class,
                () -> service.save(request(null, "explorer")));
        assertTrue(duplicate.getMessage().contains("标识已存在"), duplicate.getMessage());

        IllegalArgumentException reserved = assertThrows(IllegalArgumentException.class,
                () -> service.save(request(null, "general-purpose")));
        assertTrue(reserved.getMessage().contains("系统保留"), reserved.getMessage());

        IllegalArgumentException invalid = assertThrows(IllegalArgumentException.class,
                () -> service.save(request(null, "Explorer!")));
        assertTrue(invalid.getMessage().contains("小写字母"), invalid.getMessage());
    }

    @Test
    void createNormalizesKeyAndPersistsDefaults() {
        service.save(request(null, "  Data-Reader "));

        ArgumentCaptor<SubagentDefinitionEntity> captor = ArgumentCaptor.forClass(SubagentDefinitionEntity.class);
        verify(repository).save(captor.capture());
        SubagentDefinitionEntity saved = captor.getValue();
        assertEquals("data-reader", saved.getAgentKey());
        assertFalse(saved.getBuiltin());
        assertEquals("read_a", saved.getToolScope());
        assertEquals(8, saved.getMaxTurns());
        assertFalse(saved.getAllowWrite());
        assertTrue(saved.getEnabled());
        assertEquals(0, saved.getSortOrder());
    }

    @Test
    void saveRequiresExplicitToolScope() {
        SubagentVO.Save empty = request(null, "reader");
        empty.setToolScope(List.of());

        IllegalArgumentException error = assertThrows(IllegalArgumentException.class,
                () -> service.save(empty));
        assertTrue(error.getMessage().contains("至少选择 1 个"), error.getMessage());

        SubagentVO.Save excluded = request(null, "reader");
        excluded.setToolScope(List.of("read_a", "ask_user_question"));
        IllegalArgumentException excludedError = assertThrows(IllegalArgumentException.class,
                () -> service.save(excluded));
        assertTrue(excludedError.getMessage().contains("ask_user_question"), excludedError.getMessage());
        verify(repository, never()).save(any());
    }

    @Test
    void saveRejectsOutOfRangeTurns() {
        SubagentVO.Save tooMany = request(null, "reader");
        tooMany.setMaxTurns(21);
        assertThrows(IllegalArgumentException.class, () -> service.save(tooMany));

        SubagentVO.Save zero = request(null, "reader");
        zero.setMaxTurns(0);
        assertThrows(IllegalArgumentException.class, () -> service.save(zero));
    }

    @Test
    void builtinSaveOnlyUpdatesAllowedFields() {
        SubagentDefinitionEntity builtin = builtinEntity();
        builtin.setId(1L);
        when(repository.findById(1L)).thenReturn(Optional.of(builtin));
        SubagentVO.Save request = request(1L, null);
        request.setName("被改名称");
        request.setAllowWrite(true);
        request.setMaxTurns(15);
        request.setToolScope(List.of("read_b"));
        request.setEnabled(false);
        request.setSortOrder(99);

        service.save(request);

        assertEquals("探索者", builtin.getName(), "内置名称由代码基线维护");
        assertEquals("说明", builtin.getDescription(), "说明允许修改");
        assertEquals("read_b", builtin.getToolScope());
        assertFalse(builtin.getAllowWrite(), "内置写权限锁定");
        assertEquals(8, builtin.getMaxTurns(), "内置轮次锁定");
        assertFalse(builtin.getEnabled());
        assertEquals(99, builtin.getSortOrder());
    }

    @Test
    void deleteRejectsBuiltinAndRemovesUserDefinition() {
        SubagentDefinitionEntity builtin = builtinEntity();
        builtin.setId(1L);
        when(repository.findById(1L)).thenReturn(Optional.of(builtin));

        IllegalArgumentException error = assertThrows(IllegalArgumentException.class,
                () -> service.delete(1L));
        assertTrue(error.getMessage().contains("不可删除"), error.getMessage());
        verify(repository, never()).deleteById(1L);

        SubagentDefinitionEntity custom = new SubagentDefinitionEntity();
        custom.setId(2L);
        custom.setBuiltin(false);
        when(repository.findById(2L)).thenReturn(Optional.of(custom));
        service.delete(2L);
        verify(repository).deleteById(2L);
    }

    @Test
    void resetRestoresSeedBaselineButKeepsEnabledAndId() {
        SubagentDefinitionEntity builtin = builtinEntity();
        builtin.setId(9L);
        builtin.setDescription("被改说明");
        builtin.setBody("被改正文");
        builtin.setToolScope("read_b");
        builtin.setAllowWrite(true);
        builtin.setMaxTurns(20);
        builtin.setSortOrder(99);
        builtin.setEnabled(false);
        when(repository.findById(9L)).thenReturn(Optional.of(builtin));

        SubagentVO.Detail detail = service.reset(9L);

        assertEquals(9L, detail.getId());
        assertEquals("explorer", detail.getAgentKey());
        assertEquals("探索者", detail.getName());
        assertTrue(detail.getDescription().contains("只读探查"));
        assertEquals(SubagentSeed.EXPLORER_TOOLS, detail.getToolScope());
        assertFalse(detail.getAllowWrite());
        assertEquals(8, detail.getMaxTurns());
        assertEquals(10, detail.getSortOrder());
        assertFalse(detail.getEnabled(), "重置保留启停状态");
        assertEquals(detail.getBody(), builtin.getBody());
        assertFalse(builtin.getBody().contains("被改"));
    }

    @Test
    void resetRejectsNonBuiltinDefinition() {
        SubagentDefinitionEntity custom = new SubagentDefinitionEntity();
        custom.setId(3L);
        custom.setAgentKey("my-reader");
        when(repository.findById(3L)).thenReturn(Optional.of(custom));

        IllegalArgumentException error = assertThrows(IllegalArgumentException.class,
                () -> service.reset(3L));
        assertTrue(error.getMessage().contains("仅系统内置"), error.getMessage());
    }

    @Test
    void togglePersistsEnabledFlag() {
        SubagentDefinitionEntity entity = new SubagentDefinitionEntity();
        entity.setId(4L);
        entity.setEnabled(true);
        when(repository.findById(4L)).thenReturn(Optional.of(entity));

        service.toggle(4L, false);

        assertFalse(entity.getEnabled());
        verify(repository).save(entity);
    }

    @Test
    void toolScopeTextRoundTrips() {
        assertEquals(List.of("a", "b"), SubagentDefinitionService.parseTools(" a , b ,,a "));
        assertEquals(List.of(), SubagentDefinitionService.parseTools(" "));
        assertEquals("a,b", SubagentDefinitionService.joinTools(List.of("a", "b")));
        assertEquals(2, SubagentDefinitionService.toolCount("a,b"));
    }

    private static SubagentVO.Save request(Long id, String agentKey) {
        SubagentVO.Save request = new SubagentVO.Save();
        request.setId(id);
        request.setAgentKey(agentKey);
        request.setName("数据阅读器");
        request.setDescription("说明");
        request.setBody("正文");
        request.setToolScope(List.of("read_a"));
        request.setAllowWrite(false);
        request.setMaxTurns(8);
        request.setEnabled(true);
        request.setSortOrder(0);
        return request;
    }

    private static SubagentDefinitionEntity builtinEntity() {
        SubagentDefinitionEntity entity = new SubagentDefinitionEntity();
        entity.setAgentKey(SubagentSeed.EXPLORER_KEY);
        entity.setName("探索者");
        entity.setDescription("说明");
        entity.setBody("正文");
        entity.setToolScope("read_a");
        entity.setAllowWrite(false);
        entity.setMaxTurns(8);
        entity.setEnabled(true);
        entity.setBuiltin(true);
        entity.setSortOrder(10);
        return entity;
    }
}
