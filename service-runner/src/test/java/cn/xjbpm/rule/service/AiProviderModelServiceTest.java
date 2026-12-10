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

import cn.xjbpm.rule.repository.AiProviderModelRepository;
import cn.xjbpm.rule.repository.entity.AiProviderModelEntity;
import cn.xjbpm.rule.vo.AiProviderModelVO;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * AiProviderModelServiceTest服务
 *
 * @author 黄川 huchuc@vip.qq.com
 */
@ExtendWith(MockitoExtension.class)
class AiProviderModelServiceTest {

    @Mock
    private AiProviderModelRepository repository;

    @Mock
    private AiModelService aiModelService;

    @Mock
    private AiProviderService aiProviderService;

    private AiProviderModelService service;

    @BeforeEach
    void setUp() {
        service = new AiProviderModelService(repository, aiModelService, aiProviderService);
    }

    private static AiProviderModelEntity model(Integer contextWindow, String source) {
        AiProviderModelEntity entity = new AiProviderModelEntity();
        entity.setProviderId(2L);
        entity.setModelId("auto");
        entity.setContextWindow(contextWindow);
        entity.setContextWindowSource(source);
        return entity;
    }

    private static AiProviderModelService.ContextWindowInfo manual(Integer window) {
        return new AiProviderModelService.ContextWindowInfo(window, AiProviderModelEntity.WINDOW_SOURCE_MANUAL);
    }

    @Test
    void observedWithinConfiguredWindowKeepsValue() {
        AiProviderModelService.ContextWindowInfo result =
                service.calibrateContextWindow(2L, "auto", manual(128000), 120000);

        assertThat(result.window()).isEqualTo(128000);
        assertThat(result.predicted()).isFalse();
        verifyNoInteractions(repository);
    }

    @Test
    void unsetWindowIsNotCalibrated() {
        AiProviderModelService.ContextWindowInfo result =
                service.calibrateContextWindow(2L, "auto", null, 200000);

        assertThat(result).isNull();
        verifyNoInteractions(repository);
    }

    @Test
    void observedOverConfiguredRaisesWindowAndPersists() {
        AiProviderModelEntity entity = model(128000, AiProviderModelEntity.WINDOW_SOURCE_MANUAL);
        when(repository.findByProviderIdAndModelId(2L, "auto")).thenReturn(Optional.of(entity));

        AiProviderModelService.ContextWindowInfo result =
                service.calibrateContextWindow(2L, "auto", manual(128000), 205539);

        assertThat(result.window()).isEqualTo(247000);
        assertThat(result.predicted()).isTrue();
        assertThat(entity.getContextWindow()).isEqualTo(247000);
        assertThat(entity.getContextWindowSource()).isEqualTo(AiProviderModelEntity.WINDOW_SOURCE_AUTO_USAGE);
        verify(repository).save(entity);
    }

    @Test
    void neverLowersWindowAlreadyRaisedByAnotherSession() {
        AiProviderModelEntity entity = model(300000, AiProviderModelEntity.WINDOW_SOURCE_MANUAL);
        when(repository.findByProviderIdAndModelId(2L, "auto")).thenReturn(Optional.of(entity));

        AiProviderModelService.ContextWindowInfo result =
                service.calibrateContextWindow(2L, "auto", manual(128000), 205539);

        assertThat(result.window()).isEqualTo(300000);
        assertThat(result.predicted()).isFalse();
        verify(repository, never()).save(entity);
    }

    @Test
    void alreadyCalibratedWindowKeepsAutoSource() {
        AiProviderModelEntity entity = model(247000, AiProviderModelEntity.WINDOW_SOURCE_AUTO_USAGE);
        when(repository.findByProviderIdAndModelId(2L, "auto")).thenReturn(Optional.of(entity));

        AiProviderModelService.ContextWindowInfo result =
                service.calibrateContextWindow(2L, "auto", manual(128000), 205539);

        assertThat(result.window()).isEqualTo(247000);
        assertThat(result.predicted()).isTrue();
        verify(repository, never()).save(entity);
    }

    @Test
    void missingModelRowStillReturnsRaisedValue() {
        when(repository.findByProviderIdAndModelId(2L, "auto")).thenReturn(Optional.empty());

        AiProviderModelService.ContextWindowInfo result =
                service.calibrateContextWindow(2L, "auto", manual(128000), 205539);

        assertThat(result.window()).isEqualTo(247000);
        assertThat(result.predicted()).isTrue();
        verify(repository, never()).save(org.mockito.ArgumentMatchers.any());
    }

    @Test
    void findContextWindowInfoTreatsLegacyNullSourceAsManual() {
        when(repository.findByProviderIdAndModelId(2L, "auto")).thenReturn(Optional.of(model(128000, null)));

        AiProviderModelService.ContextWindowInfo info = service.findContextWindowInfo(2L, "auto");

        assertThat(info.window()).isEqualTo(128000);
        assertThat(info.source()).isEqualTo(AiProviderModelEntity.WINDOW_SOURCE_MANUAL);
    }

    @Test
    void findContextWindowInfoReturnsNullWhenUnset() {
        when(repository.findByProviderIdAndModelId(2L, "auto")).thenReturn(Optional.of(model(null, null)));

        assertThat(service.findContextWindowInfo(2L, "auto")).isNull();
        assertThat(service.findContextWindow(2L, "auto")).isNull();
    }

    @Test
    void manualWindowChangeMarksSourceAsManual() {
        AiProviderModelEntity entity = model(247000, AiProviderModelEntity.WINDOW_SOURCE_AUTO_USAGE);
        when(repository.findById(9L)).thenReturn(Optional.of(entity));

        service.save(saveRequest(9L, 128000));

        assertThat(entity.getContextWindow()).isEqualTo(128000);
        assertThat(entity.getContextWindowSource()).isEqualTo(AiProviderModelEntity.WINDOW_SOURCE_MANUAL);
        verify(repository).save(entity);
    }

    @Test
    void savingOtherFieldsKeepsAutoSource() {
        AiProviderModelEntity entity = model(247000, AiProviderModelEntity.WINDOW_SOURCE_AUTO_USAGE);
        when(repository.findById(9L)).thenReturn(Optional.of(entity));

        service.save(saveRequest(9L, 247000));

        assertThat(entity.getContextWindowSource()).isEqualTo(AiProviderModelEntity.WINDOW_SOURCE_AUTO_USAGE);
    }

    @Test
    void clearingWindowClearsSource() {
        AiProviderModelEntity entity = model(247000, AiProviderModelEntity.WINDOW_SOURCE_AUTO_USAGE);
        when(repository.findById(9L)).thenReturn(Optional.of(entity));

        service.save(saveRequest(9L, null));

        assertThat(entity.getContextWindow()).isNull();
        assertThat(entity.getContextWindowSource()).isNull();
    }

    private static AiProviderModelVO.Save saveRequest(Long id, Integer contextWindow) {
        AiProviderModelVO.Save request = new AiProviderModelVO.Save();
        request.setId(id);
        request.setProviderId(2L);
        request.setModelId("auto");
        request.setContextWindow(contextWindow);
        return request;
    }

    @Test
    void raisedWindowAddsHeadroomAndRoundsUpToThousand() {
        assertThat(AiProviderModelService.raisedWindow(205539)).isEqualTo(247000);
        assertThat(AiProviderModelService.raisedWindow(1001)).isEqualTo(2000);
        assertThat(AiProviderModelService.raisedWindow(128000)).isEqualTo(154000);
    }
}
