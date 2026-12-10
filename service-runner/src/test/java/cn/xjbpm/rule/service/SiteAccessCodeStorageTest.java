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

import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * 站点访问码存储：落库为密文 + 哈希，展示时解密
 */
class SiteAccessCodeStorageTest {

    private static final String ENCRYPTED_PREFIX = "enc:";

    private SiteRepository siteRepository;
    private SiteService siteService;
    private SiteEntity site;

    @BeforeEach
    void setUp() {
        siteRepository = mock(SiteRepository.class);
        CryptoService cryptoService = mock(CryptoService.class);
        when(cryptoService.encrypt(anyString()))
                .thenAnswer(inv -> ENCRYPTED_PREFIX + inv.getArgument(0));
        when(cryptoService.decrypt(anyString()))
                .thenAnswer(inv -> {
                    String value = inv.getArgument(0);
                    return value != null && value.startsWith(ENCRYPTED_PREFIX)
                            ? value.substring(ENCRYPTED_PREFIX.length())
                            : value;
                });

        siteService = new SiteService(siteRepository, mock(SysUserRepository.class),
                new SiteProperties(), mock(FileAccessUrlHelper.class), mock(SiteDbService.class),
                cryptoService);
        when(siteRepository.save(any(SiteEntity.class))).thenAnswer(inv -> inv.getArgument(0));
        UserContext.setUsername("alice");

        site = new SiteEntity();
        site.setId(7L);
        site.setSiteKey("demo");
        site.setName("演示站点");
        site.setOwnerId("alice");
        site.setAccessMode(SiteEntity.ACCESS_MODE_CODE);
        when(siteRepository.findById(7L)).thenReturn(Optional.of(site));
    }

    @AfterEach
    void tearDown() {
        UserContext.clear();
    }

    @Test
    void resetStoresCiphertextAndHashOnly() {
        SiteEntity saved = siteService.resetAccessCode(7L);

        assertThat(saved.getAccessCode()).startsWith(ENCRYPTED_PREFIX);
        String plain = saved.getAccessCode().substring(ENCRYPTED_PREFIX.length());
        assertThat(plain).hasSize(26);
        assertThat(saved.getAccessCodeHash()).isEqualTo(SiteEntity.hashAccessCode(plain));
    }

    @Test
    void detailReturnsDecryptedCode() {
        SiteEntity saved = siteService.resetAccessCode(7L);
        String plain = saved.getAccessCode().substring(ENCRYPTED_PREFIX.length());

        SiteVO.Detail detail = siteService.toDetail(saved);

        assertThat(detail.getAccessCode()).isEqualTo(plain);
    }

    @Test
    void switchingBackToPublicClearsCodeAndHash() {
        siteService.resetAccessCode(7L);

        SiteVO.Save request = new SiteVO.Save();
        request.setId(7L);
        request.setAccessMode(SiteEntity.ACCESS_MODE_PUBLIC);
        SiteEntity updated = siteService.update(request);

        assertThat(updated.getAccessCode()).isNull();
        assertThat(updated.getAccessCodeHash()).isNull();
    }

    @Test
    void hashNormalizesCaseAndWhitespace() {
        String upper = SiteEntity.hashAccessCode("ABCDEFGHJKLMNPQRSTUVWXYZ2345");
        assertThat(upper).hasSize(64);
        assertThat(SiteEntity.hashAccessCode("  abcdefghjklmnpqrstuvwxyz2345  ")).isEqualTo(upper);
        assertThat(SiteEntity.hashAccessCode(null)).isNull();
    }
}
