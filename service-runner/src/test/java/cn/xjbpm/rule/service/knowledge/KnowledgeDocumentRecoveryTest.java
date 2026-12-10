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

package cn.xjbpm.rule.service.knowledge;

import cn.xjbpm.rule.properties.KnowledgeProperties;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * 启动补偿：中断任务退回排队，开关关闭时不动作
 */
class KnowledgeDocumentRecoveryTest {

    private DocumentChunkStore chunkStore;
    private KnowledgeProperties properties;
    private KnowledgeDocumentRecovery recovery;

    @BeforeEach
    void setUp() {
        chunkStore = mock(DocumentChunkStore.class);
        properties = new KnowledgeProperties();
        recovery = new KnowledgeDocumentRecovery(chunkStore, properties);
    }

    @Test
    void resetsInterruptedProcessingOnStartup() {
        when(chunkStore.resetProcessingToPending()).thenReturn(2);

        recovery.onStartup();

        verify(chunkStore).resetProcessingToPending();
    }

    @Test
    void doesNothingWhenRecoveryDisabled() {
        properties.getRecovery().setEnabled(false);

        recovery.onStartup();

        verifyNoInteractions(chunkStore);
    }

    @Test
    void resetFailureDoesNotBreakStartup() {
        when(chunkStore.resetProcessingToPending()).thenThrow(new RuntimeException("db down"));

        assertDoesNotThrow(() -> recovery.onStartup());
        verify(chunkStore).resetProcessingToPending();
    }
}