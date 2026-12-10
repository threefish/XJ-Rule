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
package cn.xjbpm.rule.agentx.mainagent;

import cn.xjbpm.rule.repository.MainAgentDefinitionRepository;
import cn.xjbpm.rule.repository.entity.MainAgentDefinitionEntity;
import cn.xjbpm.rule.vo.MainAgentVO;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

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
 * 主智能体配置：按会话解析、回退、多实例创建与内置行保护。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
class MainAgentDefinitionServiceTest {

    private MainAgentDefinitionRepository repository;
    private MainAgentDefinitionService service;

    @BeforeEach
    void setUp() {
        repository = mock(MainAgentDefinitionRepository.class);
        service = new MainAgentDefinitionService(repository, new MainAgentSeed());
    }

    @Test
    void profileFallsBackToBaselineWhenNoAgentAvailable() {
        when(repository.findFirstByEnabledTrueOrderByBuiltinDescIdAsc()).thenReturn(Optional.empty());
        when(repository.findFirstByBuiltinTrueOrderByIdAsc()).thenReturn(Optional.empty());

        MainAgentProfile profile = service.profile();

        assertEquals(MainAgentProfile.DEFAULT_IDENTITY, profile.identity());
        assertEquals(MainAgentProfile.DEFAULT_BUSINESS_RULES, profile.businessRules());
        assertEquals(MainAgentProfile.DEFAULT_DELEGATION_STRATEGY, profile.delegationStrategy());
    }

    @Test
    void profileUsesAgentBoundToSession() {
        MainAgentDefinitionEntity entity = entity(7L, "会话助手", "你是会话助手。", "1. 只答会话。", "- 需要时委派。");
        when(repository.findById(7L)).thenReturn(Optional.of(entity));

        MainAgentProfile profile = service.profile(7L);

        assertEquals("你是会话助手。", profile.identity());
        assertEquals("1. 只答会话。", profile.businessRules());
        assertEquals("- 需要时委派。", profile.delegationStrategy());
    }

    @Test
    void profileFallsBackWhenBoundAgentDisabled() {
        MainAgentDefinitionEntity disabled = entity(7L, "已禁用", "你是已禁用。", "1. 旧规则。", "- 委派。");
        disabled.setEnabled(false);
        MainAgentDefinitionEntity fallback = entity(1L, "默认助手", "你是默认助手。", "1. 默认规则。", "- 默认委派。");
        when(repository.findById(7L)).thenReturn(Optional.of(disabled));
        when(repository.findFirstByEnabledTrueOrderByBuiltinDescIdAsc()).thenReturn(Optional.of(fallback));

        MainAgentProfile profile = service.profile(7L);

        assertEquals("你是默认助手。", profile.identity());
    }

    @Test
    void saveCreatesCustomAgentAndTrimsText() {
        MainAgentVO.Detail detail = service.save(request(null, " 测试助手 ", " 你是测试助手。\n",
                " 1. 只答测试。\n", " - 需要时委派。\n"));

        ArgumentCaptor<MainAgentDefinitionEntity> captor =
                ArgumentCaptor.forClass(MainAgentDefinitionEntity.class);
        verify(repository).save(captor.capture());
        MainAgentDefinitionEntity saved = captor.getValue();
        assertEquals("测试助手", saved.getName());
        assertEquals("你是测试助手。", saved.getIdentity());
        assertEquals("1. 只答测试。", saved.getBusinessRules());
        assertEquals("- 需要时委派。", saved.getDelegationStrategy());
        assertFalse(saved.getBuiltin());
        assertTrue(saved.getEnabled());
        assertEquals("测试助手", detail.getName());
    }

    @Test
    void saveUpdatesExistingAgentAndKeepsStatus() {
        MainAgentDefinitionEntity entity = entity(3L, "旧名称", "旧身份", "旧规则", "旧委派");
        entity.setBuiltin(true);
        entity.setEnabled(false);
        when(repository.findById(3L)).thenReturn(Optional.of(entity));

        service.save(request(3L, "新名称", "新身份", "新规则", "新委派"));

        assertEquals("新名称", entity.getName());
        assertEquals("新身份", entity.getIdentity());
        assertTrue(entity.getBuiltin());
        assertFalse(entity.getEnabled());
        verify(repository).save(entity);
    }

    @Test
    void blankSectionIsRejected() {
        assertThrows(IllegalArgumentException.class,
                () -> service.save(request(null, "测试助手", "你是测试助手。", " ", "- 委派。")));
        verify(repository, never()).save(any(MainAgentDefinitionEntity.class));
    }

    @Test
    void deleteRejectsBuiltinAgent() {
        MainAgentDefinitionEntity entity = entity(1L, "企业智能助手", "身份", "规则", "委派");
        entity.setBuiltin(true);
        when(repository.findById(1L)).thenReturn(Optional.of(entity));

        assertThrows(IllegalArgumentException.class, () -> service.delete(1L));
        verify(repository, never()).delete(any(MainAgentDefinitionEntity.class));
    }

    @Test
    void toggleUpdatesEnabledFlag() {
        MainAgentDefinitionEntity entity = entity(9L, "自定义助手", "身份", "规则", "委派");
        when(repository.findById(9L)).thenReturn(Optional.of(entity));

        MainAgentVO.Detail detail = service.toggle(9L, false);

        assertFalse(entity.getEnabled());
        assertFalse(detail.getEnabled());
        verify(repository).save(entity);
    }

    private MainAgentDefinitionEntity entity(Long id, String name, String identity, String rules, String delegation) {
        MainAgentDefinitionEntity entity = new MainAgentDefinitionEntity();
        entity.setId(id);
        entity.setName(name);
        entity.setIdentity(identity);
        entity.setBusinessRules(rules);
        entity.setDelegationStrategy(delegation);
        entity.setBuiltin(false);
        entity.setEnabled(true);
        return entity;
    }

    private MainAgentVO.Save request(Long id, String name, String identity, String rules, String delegation) {
        MainAgentVO.Save request = new MainAgentVO.Save();
        request.setId(id);
        request.setName(name);
        request.setIdentity(identity);
        request.setBusinessRules(rules);
        request.setDelegationStrategy(delegation);
        return request;
    }
}
