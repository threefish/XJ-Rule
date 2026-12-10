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
import cn.xjbpm.rule.properties.SiteProperties;
import cn.xjbpm.rule.repository.SiteRepository;
import cn.xjbpm.rule.repository.SysUserRepository;
import cn.xjbpm.rule.repository.entity.SiteEntity;
import cn.xjbpm.rule.repository.entity.SysRoleEntity;
import cn.xjbpm.rule.vo.SiteVO;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 站点服务归属校验：他人站点一律按不存在处理
 */
class SiteServiceOwnershipTest {

    private SiteRepository siteRepository;
    private SiteService siteService;
    private SiteEntity otherSite;

    @BeforeEach
    void setUp() {
        siteRepository = mock(SiteRepository.class);
        siteService = new SiteService(siteRepository, mock(SysUserRepository.class),
                new SiteProperties(), mock(FileAccessUrlHelper.class), mock(SiteDbService.class),
                mock(CryptoService.class));
        UserContext.setUsername("alice");

        otherSite = new SiteEntity();
        otherSite.setId(7L);
        otherSite.setSiteKey("other-site");
        otherSite.setOwnerId("bob");
        when(siteRepository.findById(7L)).thenReturn(Optional.of(otherSite));
    }

    @AfterEach
    void tearDown() {
        UserContext.clear();
    }

    @Test
    void otherUsersSiteIsNotFound() {
        assertThatThrownBy(() -> siteService.findAccessible(7L)).isInstanceOf(NotFoundException.class);
        assertThatThrownBy(() -> siteService.delete(7L)).isInstanceOf(NotFoundException.class);
        assertThatThrownBy(() -> siteService.toggle(7L, false)).isInstanceOf(NotFoundException.class);
        assertThatThrownBy(() -> siteService.resetAccessCode(7L)).isInstanceOf(NotFoundException.class);
        verify(siteRepository, never()).delete(org.mockito.ArgumentMatchers.any(SiteEntity.class));
    }

    @Test
    void updateOfOtherUsersSiteIsNotFound() {
        SiteVO.Save request = new SiteVO.Save();
        request.setId(7L);
        request.setName("renamed");

        assertThatThrownBy(() -> siteService.update(request)).isInstanceOf(NotFoundException.class);
        verify(siteRepository, never()).save(org.mockito.ArgumentMatchers.any());
    }

    @Test
    void ownerCanAccessOwnSite() {
        UserContext.setUsername("bob");

        assertThat(siteService.findAccessible(7L)).isSameAs(otherSite);
    }

    @Test
    void adminCanAccessAnySite() {
        UserContext.setCurrent(new UserContext.CurrentUser("root", SysRoleEntity.CODE_ADMIN, true));

        assertThat(siteService.findAccessible(7L)).isSameAs(otherSite);
    }
}
