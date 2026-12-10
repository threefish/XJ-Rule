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

package cn.xjbpm.rule.service;

import cn.xjbpm.rule.error.NotFoundException;
import cn.xjbpm.rule.repository.SkillRepository;
import cn.xjbpm.rule.repository.SysUserRepository;
import cn.xjbpm.rule.repository.entity.SkillEntity;
import cn.xjbpm.rule.repository.entity.SysRoleEntity;
import cn.xjbpm.rule.vo.SkillVO;
import org.junit.jupiter.api.AfterEach;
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
 * 技能归属校验：他人技能不可见、不可改，内置技能仅管理员可改
 */
class SkillServiceOwnershipTest {

    private SkillRepository skillRepository;
    private SkillService skillService;
    private SkillEntity otherSkill;

    @BeforeEach
    void setUp() {
        skillRepository = mock(SkillRepository.class);
        skillService = new SkillService(skillRepository, mock(SysUserRepository.class),
                mock(BuiltinSkillLoader.class));
        UserContext.setUsername("alice");

        otherSkill = new SkillEntity();
        otherSkill.setId(9L);
        otherSkill.setOwnerId("bob");
        otherSkill.setBuiltin(false);
        when(skillRepository.findById(9L)).thenReturn(Optional.of(otherSkill));
    }

    @AfterEach
    void tearDown() {
        UserContext.clear();
    }

    @Test
    void detailOfOthersSkillIsNotFound() {
        assertThatThrownBy(() -> skillService.detail(9L)).isInstanceOf(NotFoundException.class);
    }

    @Test
    void updateOfOthersSkillIsNotFound() {
        SkillVO.Save request = new SkillVO.Save();
        request.setId(9L);
        request.setDescription("desc");

        assertThatThrownBy(() -> skillService.save(request)).isInstanceOf(NotFoundException.class);
        verify(skillRepository, never()).save(any());
    }

    @Test
    void deleteToggleAndResetOfOthersSkillAreNotFound() {
        assertThatThrownBy(() -> skillService.delete(9L)).isInstanceOf(NotFoundException.class);
        assertThatThrownBy(() -> skillService.toggle(9L, false)).isInstanceOf(NotFoundException.class);
        assertThatThrownBy(() -> skillService.resetBuiltin(9L)).isInstanceOf(NotFoundException.class);
        verify(skillRepository, never()).deleteById(9L);
    }

    @Test
    void ownerCanReadOwnSkill() {
        UserContext.setUsername("bob");

        assertThat(skillService.detail(9L)).isNotNull();
    }

    @Test
    void adminCanReadOthersSkill() {
        UserContext.setCurrent(new UserContext.CurrentUser("root", SysRoleEntity.CODE_ADMIN, true));

        assertThat(skillService.detail(9L)).isNotNull();
    }

    @Test
    void builtinSkillIsReadableButNotWritableByNormalUser() {
        SkillEntity builtin = new SkillEntity();
        builtin.setId(10L);
        builtin.setBuiltin(true);
        builtin.setSkillKey("tool-usage");
        when(skillRepository.findById(10L)).thenReturn(Optional.of(builtin));

        assertThat(skillService.detail(10L)).isNotNull();

        SkillVO.Save request = new SkillVO.Save();
        request.setId(10L);
        request.setDescription("desc");
        assertThatThrownBy(() -> skillService.save(request)).isInstanceOf(NotFoundException.class);
    }

    @Test
    void adminCanUpdateBuiltinSkill() {
        UserContext.setCurrent(new UserContext.CurrentUser("root", SysRoleEntity.CODE_ADMIN, true));
        SkillEntity builtin = new SkillEntity();
        builtin.setId(10L);
        builtin.setBuiltin(true);
        builtin.setSkillKey("tool-usage");
        when(skillRepository.findById(10L)).thenReturn(Optional.of(builtin));
        when(skillRepository.save(any())).thenAnswer(invocation -> invocation.getArgument(0));

        SkillVO.Save request = new SkillVO.Save();
        request.setId(10L);
        request.setDescription("desc");
        request.setContent("content");

        assertThat(skillService.save(request)).isEqualTo(10L);
    }
}
