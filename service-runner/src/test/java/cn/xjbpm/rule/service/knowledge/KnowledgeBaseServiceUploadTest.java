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
import cn.xjbpm.rule.repository.KnowledgeBaseRepository;
import cn.xjbpm.rule.repository.KnowledgeChunkRepository;
import cn.xjbpm.rule.repository.KnowledgeDocumentRepository;
import cn.xjbpm.rule.repository.entity.KnowledgeBaseEntity;
import cn.xjbpm.rule.repository.entity.KnowledgeDocumentEntity;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.mock.web.MockMultipartFile;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class KnowledgeBaseServiceUploadTest {

    private static final String HELLO_SHA256 =
            "2cf24dba5fb0a30e26e83b2ac5b9e29e1b161e5c1fa7425e73043362938b9824";

    @TempDir
    private Path tempDir;

    private KnowledgeBaseRepository knowledgeBaseRepository;
    private KnowledgeDocumentRepository documentRepository;
    private KnowledgeChunkRepository chunkRepository;
    private KnowledgeStorage knowledgeStorage;
    private KnowledgeBaseService service;

    @BeforeEach
    void setUp() {
        knowledgeBaseRepository = mock(KnowledgeBaseRepository.class);
        documentRepository = mock(KnowledgeDocumentRepository.class);
        chunkRepository = mock(KnowledgeChunkRepository.class);
        knowledgeStorage = mock(KnowledgeStorage.class);
        service = new KnowledgeBaseService(knowledgeBaseRepository, documentRepository,
                chunkRepository, mock(EmbeddingService.class), mock(VectorSearchService.class),
                new KnowledgeProperties(), knowledgeStorage, mock(ApplicationEventPublisher.class));
    }

    @Test
    void uploadsNewContentWithSha256AndPendingStatus() throws IOException {
        KnowledgeBaseEntity kb = knowledgeBase();
        when(knowledgeBaseRepository.findByIdForUpdate(1L)).thenReturn(Optional.of(kb));
        when(documentRepository.findFirstByKnowledgeBaseIdAndContentHashOrderByIdAsc(1L, HELLO_SHA256))
                .thenReturn(Optional.empty());
        when(documentRepository.save(any(KnowledgeDocumentEntity.class))).thenAnswer(invocation -> {
            KnowledgeDocumentEntity doc = invocation.getArgument(0);
            doc.setId(10L);
            return doc;
        });
        when(documentRepository.countByKnowledgeBaseId(1L)).thenReturn(1L);
        when(knowledgeStorage.dir(1L)).thenReturn(tempDir);
        when(knowledgeStorage.storedName(10L, "hello.txt")).thenReturn("10_hello.txt");

        KnowledgeBaseService.UploadResult result = service.uploadDocument(1L, file("hello.txt", "hello"));

        assertFalse(result.duplicate());
        assertEquals(HELLO_SHA256, result.document().getContentHash());
        assertEquals(KnowledgeDocumentEntity.STATUS_PENDING, result.document().getStatus());
        assertTrue(Files.exists(tempDir.resolve("10_hello.txt")));
        assertEquals(1, kb.getDocumentCount());
        verify(knowledgeBaseRepository).save(kb);
    }

    @Test
    void skipsSameContentEvenWhenFileNameChanges() throws IOException {
        KnowledgeDocumentEntity existing = document(7L, "hello.txt", KnowledgeDocumentEntity.STATUS_READY);
        when(knowledgeBaseRepository.findByIdForUpdate(1L)).thenReturn(Optional.of(knowledgeBase()));
        when(documentRepository.findFirstByKnowledgeBaseIdAndContentHashOrderByIdAsc(1L, HELLO_SHA256))
                .thenReturn(Optional.of(existing));

        KnowledgeBaseService.UploadResult result = service.uploadDocument(1L, file("renamed.txt", "hello"));

        assertTrue(result.duplicate());
        assertEquals(7L, result.document().getId());
        assertEquals("hello.txt", result.document().getFileName());
        verify(documentRepository, never()).save(any());
        verifyNoInteractions(knowledgeStorage);
    }

    @Test
    void rejectsEmptyFileBeforeDatabaseAccess() {
        MockMultipartFile empty = new MockMultipartFile("file", "empty.txt", "text/plain", new byte[0]);

        assertThrows(IllegalArgumentException.class, () -> service.uploadDocument(1L, empty));

        verifyNoInteractions(knowledgeBaseRepository, documentRepository, knowledgeStorage);
    }

    @Test
    void retriesFailedDocumentAndClearsFailureState() {
        KnowledgeDocumentEntity doc = document(7L, "hello.txt", KnowledgeDocumentEntity.STATUS_FAILED);
        doc.setErrorMessage("解析失败");
        doc.setChunkCount(3);
        when(documentRepository.findById(7L)).thenReturn(Optional.of(doc));
        when(knowledgeStorage.findSource(eq(1L), eq(7L), eq("hello.txt"), any(LocalDateTime.class)))
                .thenReturn(Optional.of(tempDir.resolve("7_hello.txt")));

        service.retryDocument(7L);

        assertEquals(KnowledgeDocumentEntity.STATUS_PENDING, doc.getStatus());
        assertNull(doc.getErrorMessage());
        assertEquals(0, doc.getChunkCount());
        verify(documentRepository).save(doc);
    }

    @Test
    void rejectsRetryWhenDocumentIsNotFailed() {
        KnowledgeDocumentEntity doc = document(7L, "hello.txt", KnowledgeDocumentEntity.STATUS_READY);
        when(documentRepository.findById(7L)).thenReturn(Optional.of(doc));

        assertThrows(IllegalArgumentException.class, () -> service.retryDocument(7L));

        verify(documentRepository, never()).save(any());
        verifyNoInteractions(knowledgeStorage);
    }

    @Test
    void rejectsRetryWhenSourceFileIsMissing() {
        KnowledgeDocumentEntity doc = document(7L, "hello.txt", KnowledgeDocumentEntity.STATUS_FAILED);
        when(documentRepository.findById(7L)).thenReturn(Optional.of(doc));
        when(knowledgeStorage.findSource(eq(1L), eq(7L), eq("hello.txt"), any(LocalDateTime.class)))
                .thenReturn(Optional.empty());

        assertThrows(IllegalArgumentException.class, () -> service.retryDocument(7L));

        verify(documentRepository, never()).save(any());
    }

    private KnowledgeBaseEntity knowledgeBase() {
        KnowledgeBaseEntity kb = new KnowledgeBaseEntity();
        kb.setId(1L);
        kb.setName("测试知识库");
        return kb;
    }

    private KnowledgeDocumentEntity document(Long id, String fileName, String status) {
        KnowledgeDocumentEntity doc = new KnowledgeDocumentEntity();
        doc.setId(id);
        doc.setKnowledgeBaseId(1L);
        doc.setFileName(fileName);
        doc.setStatus(status);
        doc.setCreateTime(LocalDateTime.now());
        return doc;
    }

    private MockMultipartFile file(String name, String content) {
        return new MockMultipartFile("file", name, "text/plain", content.getBytes());
    }
}
