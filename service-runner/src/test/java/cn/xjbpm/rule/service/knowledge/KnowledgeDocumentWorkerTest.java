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
import cn.xjbpm.rule.repository.KnowledgeBaseRepository;
import cn.xjbpm.rule.repository.KnowledgeDocumentRepository;
import cn.xjbpm.rule.repository.entity.KnowledgeBaseEntity;
import cn.xjbpm.rule.repository.entity.KnowledgeDocumentEntity;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.time.LocalDateTime;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * 文档队列：按上传顺序领取、缺源文件/知识库标失败、领取竞争与异常不丢任务
 */
class KnowledgeDocumentWorkerTest {

    private KnowledgeDocumentRepository documentRepository;
    private KnowledgeBaseRepository knowledgeBaseRepository;
    private KnowledgeStorage knowledgeStorage;
    private DocumentChunkStore chunkStore;
    private DocumentProcessService documentProcessService;
    private EmbeddingService embeddingService;
    private KnowledgeDocumentWorker worker;

    @BeforeEach
    void setUp() {
        documentRepository = mock(KnowledgeDocumentRepository.class);
        knowledgeBaseRepository = mock(KnowledgeBaseRepository.class);
        knowledgeStorage = mock(KnowledgeStorage.class);
        chunkStore = mock(DocumentChunkStore.class);
        documentProcessService = mock(DocumentProcessService.class);
        embeddingService = mock(EmbeddingService.class);
        worker = new KnowledgeDocumentWorker(documentRepository, knowledgeBaseRepository,
                knowledgeStorage, chunkStore, documentProcessService, embeddingService,
                new KnowledgeProperties());
        when(embeddingService.isReady()).thenReturn(true);
    }

    @Test
    void processesOldestPendingDocument() {
        stubPendingDoc();
        when(knowledgeBaseRepository.findById(1L)).thenReturn(Optional.of(knowledgeBase()));
        when(knowledgeStorage.findSource(eq(1L), eq(5L), eq("test.txt"), any(LocalDateTime.class)))
                .thenReturn(Optional.of(Path.of("f.txt")));
        when(chunkStore.claimForProcessing(5L)).thenReturn(true);

        assertTrue(worker.processNextDocument());

        verify(chunkStore).claimForProcessing(5L);
        verify(documentProcessService).processDocument(5L, "f.txt", "txt", 500, 50);
    }

    @Test
    void waitsWhenEmbeddingNotReady() {
        when(embeddingService.isReady()).thenReturn(false);

        assertFalse(worker.processNextDocument());

        verifyNoInteractions(documentRepository, chunkStore, documentProcessService);
    }

    @Test
    void doesNothingWhenQueueEmpty() {
        when(documentRepository.findFirstByStatusOrderByIdAsc(KnowledgeDocumentEntity.STATUS_PENDING))
                .thenReturn(Optional.empty());

        assertFalse(worker.processNextDocument());

        verifyNoInteractions(chunkStore, documentProcessService);
    }

    @Test
    void marksFailedWhenKnowledgeBaseMissing() {
        stubPendingDoc();
        when(knowledgeBaseRepository.findById(1L)).thenReturn(Optional.empty());

        assertFalse(worker.processNextDocument());

        verify(chunkStore).markFailed(eq(5L), contains("知识库已删除"));
        verify(chunkStore, never()).claimForProcessing(anyLong());
        verifyNoInteractions(documentProcessService);
    }

    @Test
    void marksFailedWhenSourceMissing() {
        stubPendingDoc();
        when(knowledgeBaseRepository.findById(1L)).thenReturn(Optional.of(knowledgeBase()));
        when(knowledgeStorage.findSource(eq(1L), eq(5L), eq("test.txt"), any(LocalDateTime.class)))
                .thenReturn(Optional.empty());

        assertFalse(worker.processNextDocument());

        verify(chunkStore).markFailed(eq(5L), contains("源文件已丢失"));
        verify(chunkStore, never()).claimForProcessing(anyLong());
        verifyNoInteractions(documentProcessService);
    }

    @Test
    void skipsWhenClaimLost() {
        stubPendingDoc();
        when(knowledgeBaseRepository.findById(1L)).thenReturn(Optional.of(knowledgeBase()));
        when(knowledgeStorage.findSource(eq(1L), eq(5L), eq("test.txt"), any(LocalDateTime.class)))
                .thenReturn(Optional.of(Path.of("f.txt")));
        when(chunkStore.claimForProcessing(5L)).thenReturn(false);

        assertFalse(worker.processNextDocument());

        verifyNoInteractions(documentProcessService);
    }

    @Test
    void marksFailedWhenProcessingThrows() {
        stubPendingDoc();
        when(knowledgeBaseRepository.findById(1L)).thenReturn(Optional.of(knowledgeBase()));
        when(knowledgeStorage.findSource(eq(1L), eq(5L), eq("test.txt"), any(LocalDateTime.class)))
                .thenReturn(Optional.of(Path.of("f.txt")));
        when(chunkStore.claimForProcessing(5L)).thenReturn(true);
        doThrow(new RuntimeException("boom")).when(documentProcessService)
                .processDocument(anyLong(), anyString(), anyString(), anyInt(), anyInt());

        assertFalse(worker.processNextDocument());

        verify(chunkStore).markFailed(5L, "boom");
    }

    private void stubPendingDoc() {
        when(documentRepository.findFirstByStatusOrderByIdAsc(KnowledgeDocumentEntity.STATUS_PENDING))
                .thenReturn(Optional.of(document()));
    }

    private KnowledgeDocumentEntity document() {
        KnowledgeDocumentEntity doc = new KnowledgeDocumentEntity();
        doc.setId(5L);
        doc.setKnowledgeBaseId(1L);
        doc.setFileName("test.txt");
        doc.setFileType("txt");
        doc.setStatus(KnowledgeDocumentEntity.STATUS_PENDING);
        doc.setCreateTime(LocalDateTime.now());
        return doc;
    }

    private KnowledgeBaseEntity knowledgeBase() {
        KnowledgeBaseEntity kb = new KnowledgeBaseEntity();
        kb.setId(1L);
        kb.setChunkSize(500);
        kb.setChunkOverlap(50);
        return kb;
    }
}