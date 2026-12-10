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

import cn.xjbpm.rule.properties.SiteProperties;
import cn.xjbpm.rule.repository.SiteRepository;
import cn.xjbpm.rule.repository.SysUserRepository;
import cn.xjbpm.rule.repository.entity.SiteEntity;
import cn.xjbpm.rule.repository.entity.SysRoleEntity;
import cn.xjbpm.rule.repository.entity.SysUserEntity;
import cn.xjbpm.rule.vo.SiteVO;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 站点用户级配额、归属转移与对话上下文过滤
 */
class SiteQuotaOwnershipTest {

    @TempDir
    Path tempDir;

    private SiteRepository siteRepository;
    private SysUserRepository sysUserRepository;
    private SiteProperties siteProperties;
    private SiteService siteService;

    @BeforeEach
    void setUp() {
        siteRepository = mock(SiteRepository.class);
        sysUserRepository = mock(SysUserRepository.class);
        siteProperties = new SiteProperties();
        siteProperties.setPath(tempDir.toString());
        siteService = new SiteService(siteRepository, sysUserRepository, siteProperties,
                mock(FileAccessUrlHelper.class), mock(SiteDbService.class), mock(CryptoService.class));
        when(siteRepository.save(any(SiteEntity.class))).thenAnswer(invocation -> invocation.getArgument(0));
        UserContext.setUsername("alice");
    }

    @AfterEach
    void tearDown() {
        UserContext.clear();
    }

    @Test
    void createIsRejectedAtUserSiteLimitWithoutLeavingDirectory() {
        when(siteRepository.countByOwnerId("alice")).thenReturn(20L);
        SiteVO.Save request = saveRequest("demo");

        assertThatThrownBy(() -> siteService.create(request, SiteEntity.SOURCE_MANUAL))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("站点数量已达上限");

        verify(siteRepository, never()).save(any(SiteEntity.class));
        assertThat(Files.exists(tempDir.resolve("demo"))).isFalse();
    }

    @Test
    void adminCanCreateBeyondUserSiteLimit() {
        UserContext.setCurrent(new UserContext.CurrentUser("root", SysRoleEntity.CODE_ADMIN, true));
        when(siteRepository.countByOwnerId("root")).thenReturn(25L);

        SiteEntity created = siteService.create(saveRequest("admin-site"), SiteEntity.SOURCE_MANUAL);

        assertThat(created.getOwnerId()).isEqualTo("root");
        assertThat(Files.isDirectory(tempDir.resolve("admin-site"))).isTrue();
    }

    @Test
    void normalUserCannotChooseOwner() {
        when(siteRepository.countByOwnerId("alice")).thenReturn(0L);

        SiteVO.Save request = saveRequest("alice-site");
        request.setOwnerId("bob");
        SiteEntity created = siteService.create(request, SiteEntity.SOURCE_MANUAL);

        assertThat(created.getOwnerId()).isEqualTo("alice");
        verify(sysUserRepository, never()).findByUsernameAndDeletedFalse("bob");
    }

    @Test
    void adminCanTransferOwnership() {
        UserContext.setCurrent(new UserContext.CurrentUser("root", SysRoleEntity.CODE_ADMIN, true));
        SiteEntity site = site(7L, "bob");
        when(siteRepository.findById(7L)).thenReturn(Optional.of(site));
        SysUserEntity carol = new SysUserEntity();
        carol.setUsername("carol");
        when(sysUserRepository.findByUsernameAndDeletedFalse("carol")).thenReturn(Optional.of(carol));

        SiteVO.Save request = new SiteVO.Save();
        request.setId(7L);
        request.setOwnerId("carol");
        siteService.update(request);

        assertThat(site.getOwnerId()).isEqualTo("carol");
        verify(siteRepository).save(site);
    }

    @Test
    void transferToMissingUserIsRejected() {
        UserContext.setCurrent(new UserContext.CurrentUser("root", SysRoleEntity.CODE_ADMIN, true));
        SiteEntity site = site(7L, "bob");
        when(siteRepository.findById(7L)).thenReturn(Optional.of(site));
        when(sysUserRepository.findByUsernameAndDeletedFalse("ghost")).thenReturn(Optional.empty());

        SiteVO.Save request = new SiteVO.Save();
        request.setId(7L);
        request.setOwnerId("ghost");

        assertThatThrownBy(() -> siteService.update(request))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("归属用户不存在");
        assertThat(site.getOwnerId()).isEqualTo("bob");
        verify(siteRepository, never()).save(any(SiteEntity.class));
    }

    @Test
    void normalUserCannotTransferOwnership() {
        SiteEntity site = site(7L, "alice");
        when(siteRepository.findById(7L)).thenReturn(Optional.of(site));

        SiteVO.Save request = new SiteVO.Save();
        request.setId(7L);
        request.setOwnerId("bob");
        siteService.update(request);

        assertThat(site.getOwnerId()).isEqualTo("alice");
        verify(sysUserRepository, never()).findByUsernameAndDeletedFalse("bob");
    }

    @Test
    void ownerDiskQuotaRejectsWriteBeyondUserLimit() {
        SiteEntity site = site(7L, "alice");
        long incoming = 1024L * 1024L;
        when(siteRepository.sumTotalSizeByOwnerId("alice"))
                .thenReturn((long) siteProperties.getMaxUserTotalSizeMb() * 1024L * 1024L - 1024L);

        assertThatThrownBy(() -> siteService.requireOwnerDiskQuota(site, incoming * 2, 0L))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("超过上限");
    }

    @Test
    void ownerDiskQuotaCountsReplacedFileSize() {
        SiteEntity site = site(7L, "alice");
        long limit = (long) siteProperties.getMaxUserTotalSizeMb() * 1024L * 1024L;
        when(siteRepository.sumTotalSizeByOwnerId("alice")).thenReturn(limit);

        siteService.requireOwnerDiskQuota(site, 1024L, 2048L);
    }

    @Test
    void adminBypassesOwnerDiskQuota() {
        UserContext.setCurrent(new UserContext.CurrentUser("root", SysRoleEntity.CODE_ADMIN, true));
        SiteEntity site = site(7L, "bob");
        when(siteRepository.sumTotalSizeByOwnerId("bob")).thenReturn(Long.MAX_VALUE / 2);

        siteService.requireOwnerDiskQuota(site, 1024L, 0L);
    }

    @Test
    void conversationSiteIdsDropOtherOwners() {
        SiteEntity mine = site(1L, "alice");
        SiteEntity others = site(2L, "bob");
        when(siteRepository.findAllById(List.of(1L, 2L))).thenReturn(List.of(mine, others));

        List<SiteEntity> owned = siteService.findAllOwnedById(List.of(1L, 2L), "alice");

        assertThat(owned).containsExactly(mine);
    }

    private SiteVO.Save saveRequest(String name) {
        SiteVO.Save request = new SiteVO.Save();
        request.setName(name);
        return request;
    }

    private SiteEntity site(Long id, String ownerId) {
        SiteEntity site = new SiteEntity();
        site.setId(id);
        site.setSiteKey("site-" + id);
        site.setOwnerId(ownerId);
        site.setTotalSize(0L);
        return site;
    }
}
