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

import cn.xjbpm.rule.repository.AuthoriztionRepository;
import cn.xjbpm.rule.repository.entity.AuthoriztionEntity;
import cn.xjbpm.rule.utils.ApiKeyHasher;
import cn.xjbpm.rule.vo.AuthoriztionVO;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;

import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * AuthoriztionServiceTest服务
 *
 * @author 黄川 huchuc@vip.qq.com
 */
class AuthoriztionServiceTest {

    private AuthoriztionRepository repository;
    private AuthoriztionService service;

    @BeforeEach
    void setUp() {
        repository = mock(AuthoriztionRepository.class);
        service = new AuthoriztionService(repository, mock(ApplicationEventPublisher.class));
    }

    @Test
    void createReturnsPlainKeyOnceAndStoresHash() {
        AuthoriztionVO.SaveRequest request = request(null);

        AuthoriztionVO.SaveResult result = service.save(request);

        ArgumentCaptor<AuthoriztionEntity> captor = ArgumentCaptor.forClass(AuthoriztionEntity.class);
        verify(repository).save(captor.capture());
        AuthoriztionEntity saved = captor.getValue();
        assertThat(result.isSuccess()).isTrue();
        assertThat(result.getApiKey()).hasSize(43);
        assertThat(saved.getApiKey()).isEqualTo(ApiKeyHasher.hash(result.getApiKey()));
        assertThat(saved.getApiKey()).hasSize(64);
        assertThat(saved.getEnabled()).isTrue();
    }

    @Test
    void updateKeepsExistingKeyAndDoesNotReturnPlainText() {
        AuthoriztionEntity existing = new AuthoriztionEntity();
        existing.setId(1L);
        existing.setApiKey(ApiKeyHasher.hash("existing-key"));
        when(repository.findById(1L)).thenReturn(Optional.of(existing));

        AuthoriztionVO.SaveResult result = service.save(request(1L));

        assertThat(result.getApiKey()).isNull();
        assertThat(existing.getApiKey()).isEqualTo(ApiKeyHasher.hash("existing-key"));
        verify(repository).save(existing);
    }

    @Test
    void resetKeyReplacesHashAndReturnsPlainKey() {
        AuthoriztionEntity existing = new AuthoriztionEntity();
        existing.setId(1L);
        existing.setApiKey(ApiKeyHasher.hash("old-key"));
        when(repository.findById(1L)).thenReturn(Optional.of(existing));

        AuthoriztionVO.SaveResult result = service.resetKey(1L);

        assertThat(result.getApiKey()).hasSize(43);
        assertThat(existing.getApiKey()).isEqualTo(ApiKeyHasher.hash(result.getApiKey()));
        assertThat(existing.getApiKey()).isNotEqualTo(ApiKeyHasher.hash("old-key"));
    }

    @Test
    void mcpPermissionMustBeExplicitlyGranted() {
        AuthoriztionVO.SaveRequest request = request(null);
        service.save(request);

        ArgumentCaptor<AuthoriztionEntity> captor = ArgumentCaptor.forClass(AuthoriztionEntity.class);
        verify(repository).save(captor.capture());
        assertThat(captor.getValue().getMcpEnabled()).isFalse();

        AuthoriztionEntity existing = new AuthoriztionEntity();
        existing.setId(2L);
        existing.setApiKey(ApiKeyHasher.hash("existing-key-2"));
        when(repository.findById(2L)).thenReturn(Optional.of(existing));
        AuthoriztionVO.SaveRequest update = request(2L);
        update.setMcpEnabled(true);
        service.save(update);

        verify(repository, org.mockito.Mockito.times(2)).save(captor.capture());
        assertThat(captor.getValue().getMcpEnabled()).isTrue();
    }

    @Test
    void findByApiKeyHashesInput() {
        AuthoriztionEntity entity = new AuthoriztionEntity();
        entity.setApiKey(ApiKeyHasher.hash("client-key"));
        when(repository.findByApiKeyAndEnabledTrue(ApiKeyHasher.hash("client-key")))
                .thenReturn(Optional.of(entity));

        assertThat(service.findByApiKey("client-key")).isSameAs(entity);
        assertThat(service.findByApiKey("")).isNull();
    }

    @Test
    void pageSearchHashesKeyword() {
        Pageable pageable = PageRequest.of(0, 10);
        when(repository.findAllByApiKey(ApiKeyHasher.hash("client-key"), pageable))
                .thenReturn(new PageImpl<>(java.util.List.of(), pageable, 0));

        service.findPage("client-key", pageable);

        verify(repository).findAllByApiKey(ApiKeyHasher.hash("client-key"), pageable);
    }

    private AuthoriztionVO.SaveRequest request(Long id) {
        AuthoriztionVO.SaveRequest request = new AuthoriztionVO.SaveRequest();
        request.setId(id);
        request.setName("demo");
        request.setDescription("desc");
        request.setAuthoriztion("[\"rule*\"]");
        return request;
    }
}
