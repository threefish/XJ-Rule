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
import cn.xjbpm.rule.vo.SiteVO;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * 站点标识只由服务端生成：客户端提交的 key 被忽略，冲突（行或目录）时追加随机后缀，
 * 从而避免通过“标识已存在”提示枚举他人站点
 */
class SiteKeyGenerationTest {

    @TempDir
    Path siteRoot;

    private SiteRepository siteRepository;
    private SiteService siteService;

    @BeforeEach
    void setUp() {
        siteRepository = mock(SiteRepository.class);
        SiteProperties properties = new SiteProperties();
        properties.setPath(siteRoot.toString());
        siteService = new SiteService(siteRepository, mock(SysUserRepository.class), properties,
                mock(FileAccessUrlHelper.class), mock(SiteDbService.class), mock(CryptoService.class));
        UserContext.setUsername("alice");
    }

    @AfterEach
    void tearDown() {
        UserContext.clear();
    }

    @Test
    void clientSuppliedSiteKeyIsIgnored() {
        SiteVO.Save request = new SiteVO.Save();
        request.setName("Monthly Dashboard");
        request.setSiteKey("chosen-by-user");

        SiteEntity created = siteService.create(request, SiteEntity.SOURCE_MANUAL);

        assertThat(created.getSiteKey()).isEqualTo("monthly-dashboard");
        assertThat(Files.isDirectory(siteRoot.resolve("monthly-dashboard"))).isTrue();
        assertThat(Files.exists(siteRoot.resolve("chosen-by-user"))).isFalse();
    }

    @Test
    void rowCollisionAppendsRandomSuffixWithoutRevealingConflict() {
        when(siteRepository.existsBySiteKey("demo")).thenReturn(true);
        SiteVO.Save request = new SiteVO.Save();
        request.setName("demo");

        SiteEntity created = siteService.create(request, SiteEntity.SOURCE_MANUAL);

        assertThat(created.getSiteKey()).startsWith("demo-").isNotEqualTo("demo");
        assertThat(created.getSiteKey()).matches("^demo-[a-z2-9]{4}$");
    }

    @Test
    void leftoverDirectoryAlsoCountsAsCollision() throws Exception {
        Files.createDirectories(siteRoot.resolve("demo"));
        SiteVO.Save request = new SiteVO.Save();
        request.setName("demo");

        SiteEntity created = siteService.create(request, SiteEntity.SOURCE_MANUAL);

        assertThat(created.getSiteKey()).startsWith("demo-").isNotEqualTo("demo");
    }

    @Test
    void nameWithoutUsableSlugFallsBackToRandomKey() {
        SiteVO.Save request = new SiteVO.Save();
        request.setName("月度经营看板");

        SiteEntity created = siteService.create(request, SiteEntity.SOURCE_MANUAL);

        assertThat(created.getSiteKey()).matches("^site-[a-z2-9]{4}$");
    }
}
