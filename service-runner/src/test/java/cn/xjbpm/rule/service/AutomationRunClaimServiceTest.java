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

import cn.xjbpm.rule.properties.RuleServiceProperties;
import cn.xjbpm.rule.repository.AutomationRepository;
import cn.xjbpm.rule.repository.AutomationRunRepository;
import cn.xjbpm.rule.repository.entity.AutomationEntity;
import cn.xjbpm.rule.repository.entity.AutomationRunEntity;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * AutomationRunClaimServiceTest服务
 *
 * @author 黄川 huchuc@vip.qq.com
 */
class AutomationRunClaimServiceTest {

    private final AutomationRepository automationRepository = mock(AutomationRepository.class);
    private final AutomationRunRepository runRepository = mock(AutomationRunRepository.class);
    private final RuleServiceProperties properties = new RuleServiceProperties();
    private final AutomationRunClaimService service = new AutomationRunClaimService(
            automationRepository, runRepository, properties);

    @Test
    void missingAutomationIsNotFound() {
        when(automationRepository.findByIdForUpdate(1L)).thenReturn(Optional.empty());

        assertThat(service.claim(1L, "MANUAL").status())
                .isEqualTo(AutomationRunClaimService.ClaimStatus.NOT_FOUND);
    }

    @Test
    void disabledAutomationIsRejected() {
        AutomationEntity entity = automation(false);
        when(automationRepository.findByIdForUpdate(1L)).thenReturn(Optional.of(entity));

        assertThat(service.claim(1L, "MANUAL").status())
                .isEqualTo(AutomationRunClaimService.ClaimStatus.DISABLED);
        verify(runRepository, never()).save(any());
    }

    @Test
    void expiredAutomationIsPaused() {
        AutomationEntity entity = automation(true);
        entity.setExpiryEnabled(true);
        entity.setExpiresAt(LocalDateTime.now().minusMinutes(1));
        when(automationRepository.findByIdForUpdate(1L)).thenReturn(Optional.of(entity));

        assertThat(service.claim(1L, "SCHEDULED").status())
                .isEqualTo(AutomationRunClaimService.ClaimStatus.EXPIRED);
        assertThat(entity.getEnabled()).isFalse();
        verify(automationRepository).save(entity);
    }

    @Test
    void freshRunningClaimIsSkippedAndSkippedHistoryPruned() {
        AutomationEntity entity = automation(true);
        AutomationRunEntity running = running(LocalDateTime.now().minusMinutes(5));
        when(automationRepository.findByIdForUpdate(1L)).thenReturn(Optional.of(entity));
        when(runRepository.findFirstByAutomationIdAndStatusOrderByStartedAtDesc(1L, "RUNNING"))
                .thenReturn(Optional.of(running));

        assertThat(service.claim(1L, "SCHEDULED").status())
                .isEqualTo(AutomationRunClaimService.ClaimStatus.SKIPPED);
        verify(runRepository).deleteByAutomationIdAndStatusAndStartedAtBefore(
                eq(1L), eq("SKIPPED"), any(LocalDateTime.class));
        verify(runRepository, never()).save(any());
    }

    @Test
    void staleRunningClaimIsFailedAndReclaimed() {
        AutomationEntity entity = automation(true);
        AutomationRunEntity stale = running(LocalDateTime.now().minusMinutes(121));
        when(automationRepository.findByIdForUpdate(1L)).thenReturn(Optional.of(entity));
        when(runRepository.findFirstByAutomationIdAndStatusOrderByStartedAtDesc(1L, "RUNNING"))
                .thenReturn(Optional.of(stale));
        when(runRepository.save(any(AutomationRunEntity.class)))
                .thenAnswer(invocation -> invocation.getArgument(0));

        AutomationRunClaimService.ClaimResult result = service.claim(1L, "SCHEDULED");

        assertThat(result.status()).isEqualTo(AutomationRunClaimService.ClaimStatus.CLAIMED);
        assertThat(stale.getStatus()).isEqualTo("FAILED");
        ArgumentCaptor<AutomationRunEntity> captor = ArgumentCaptor.forClass(AutomationRunEntity.class);
        verify(runRepository, org.mockito.Mockito.times(2)).save(captor.capture());
        List<AutomationRunEntity> saved = captor.getAllValues();
        assertThat(saved.get(1).getStatus()).isEqualTo("RUNNING");
        assertThat(result.run()).isSameAs(saved.get(1));
    }

    @Test
    void mergedModeCreatesSessionOnce() {
        AutomationEntity entity = automation(true);
        entity.setOutputMode("MERGED");
        when(automationRepository.findByIdForUpdate(1L)).thenReturn(Optional.of(entity));
        when(runRepository.findFirstByAutomationIdAndStatusOrderByStartedAtDesc(anyLong(), anyString()))
                .thenReturn(Optional.empty());
        when(runRepository.save(any(AutomationRunEntity.class)))
                .thenAnswer(invocation -> invocation.getArgument(0));

        AutomationRunClaimService.ClaimResult result = service.claim(1L, "SCHEDULED");

        assertThat(result.sessionId()).isNotBlank();
        assertThat(entity.getSessionId()).isEqualTo(result.sessionId());
        verify(automationRepository).save(entity);
    }

    @Test
    void legacyMergedSessionIdIsRegeneratedForAgentX() {
        AutomationEntity entity = automation(true);
        entity.setOutputMode("MERGED");
        String legacy = "legacy-session-id-for-react-line-0123456789-abcdefghij-klmnopqrst";
        entity.setSessionId(legacy);
        when(automationRepository.findByIdForUpdate(1L)).thenReturn(Optional.of(entity));
        when(runRepository.findFirstByAutomationIdAndStatusOrderByStartedAtDesc(anyLong(), anyString()))
                .thenReturn(Optional.empty());
        when(runRepository.save(any(AutomationRunEntity.class)))
                .thenAnswer(invocation -> invocation.getArgument(0));

        AutomationRunClaimService.ClaimResult result = service.claim(1L, "SCHEDULED");

        assertThat(result.sessionId()).isNotBlank().isNotEqualTo(legacy);
        assertThat(result.sessionId()).hasSize(36);
        assertThat(entity.getSessionId()).isEqualTo(result.sessionId());
        verify(automationRepository).save(entity);
    }

    @Test
    void independentModeAlwaysUsesFreshSession() {
        AutomationEntity entity = automation(true);
        entity.setOutputMode("INDEPENDENT");
        entity.setSessionId("old-session");
        when(automationRepository.findByIdForUpdate(1L)).thenReturn(Optional.of(entity));
        when(runRepository.findFirstByAutomationIdAndStatusOrderByStartedAtDesc(anyLong(), anyString()))
                .thenReturn(Optional.empty());
        when(runRepository.save(any(AutomationRunEntity.class)))
                .thenAnswer(invocation -> invocation.getArgument(0));

        AutomationRunClaimService.ClaimResult result = service.claim(1L, "SCHEDULED");

        assertThat(result.sessionId()).isNotBlank().isNotEqualTo("old-session");
    }

    private static AutomationEntity automation(boolean enabled) {
        AutomationEntity entity = new AutomationEntity();
        entity.setId(1L);
        entity.setEnabled(enabled);
        entity.setOutputMode("INDEPENDENT");
        return entity;
    }

    private static AutomationRunEntity running(LocalDateTime startedAt) {
        AutomationRunEntity run = new AutomationRunEntity();
        run.setId(10L);
        run.setAutomationId(1L);
        run.setSessionId("s1");
        run.setTriggerType("SCHEDULED");
        run.setStatus("RUNNING");
        run.setStartedAt(startedAt);
        return run;
    }
}
