/**
 * Copyright 2025 threefish.
 * <p>
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 * <p>
 * http://www.apache.org/licenses/LICENSE-2.0
 */

package cn.xjbpm.rule.service.knowledge;

import cn.xjbpm.rule.properties.KnowledgeProperties;
import cn.xjbpm.rule.repository.KnowledgeDocumentRepository;
import cn.xjbpm.rule.repository.entity.KnowledgeDocumentEntity;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Optional;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 分块落库重试：失败重跑整篇，最终失败才标 FAILED
 */
class DocumentProcessServiceRetryTest {

    private KnowledgeDocumentRepository documentRepository;
    private DocumentParserService documentParserService;
    private TextChunkingService textChunkingService;
    private EmbeddingService embeddingService;
    private DocumentChunkStore chunkStore;
    private DocumentProcessService processService;

    @BeforeEach
    void setUp() throws Exception {
        documentRepository = mock(KnowledgeDocumentRepository.class);
        documentParserService = mock(DocumentParserService.class);
        textChunkingService = mock(TextChunkingService.class);
        embeddingService = mock(EmbeddingService.class);
        chunkStore = mock(DocumentChunkStore.class);
        KnowledgeProperties knowledgeProperties = new KnowledgeProperties();
        knowledgeProperties.setPersistRetries(1);
        knowledgeProperties.setRetryBackoffMs(0);
        processService = new DocumentProcessService(documentRepository, documentParserService,
                textChunkingService, embeddingService, chunkStore, knowledgeProperties);

        KnowledgeDocumentEntity doc = new KnowledgeDocumentEntity();
        doc.setId(9L);
        doc.setKnowledgeBaseId(1L);
        when(documentRepository.findById(9L)).thenReturn(Optional.of(doc));
        when(documentParserService.parse(anyString(), anyString())).thenReturn("正文内容");
        when(textChunkingService.chunk(anyString(), anyInt(), anyInt())).thenReturn(List.of("a", "b"));
        when(embeddingService.embedBatch(anyList(), anyInt()))
                .thenReturn(List.of(new float[]{1f, 2f}, new float[]{3f, 4f}));
    }

    @Test
    void retriesWholeDocumentAndSucceeds() {
        when(chunkStore.replaceChunks(eq(9L), anyList()))
                .thenThrow(new RuntimeException("db down"))
                .thenReturn(true);

        processService.processDocument(9L, "f.txt", "txt", 500, 50);

        verify(chunkStore, times(2)).replaceChunks(eq(9L), anyList());
        verify(chunkStore, never()).markFailed(anyLong(), anyString());
    }

    @Test
    void marksFailedAfterRetriesExhausted() {
        when(chunkStore.replaceChunks(eq(9L), anyList()))
                .thenThrow(new RuntimeException("db down"));

        processService.processDocument(9L, "f.txt", "txt", 500, 50);

        verify(chunkStore, times(2)).replaceChunks(eq(9L), anyList());
        verify(chunkStore).markFailed(9L, "db down");
    }

    @Test
    void parseFailureMarksFailedWithoutPersisting() {
        when(documentParserService.parse(anyString(), anyString())).thenThrow(new RuntimeException("bad file"));

        processService.processDocument(9L, "f.txt", "txt", 500, 50);

        verify(chunkStore, never()).replaceChunks(anyLong(), any());
        verify(chunkStore).markFailed(9L, "bad file");
    }
}
