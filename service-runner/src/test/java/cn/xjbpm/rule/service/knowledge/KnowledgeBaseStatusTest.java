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

import cn.xjbpm.rule.constant.SearchReasons;
import cn.xjbpm.rule.mcp.config.McpAuthorizer;
import cn.xjbpm.rule.mcp.tool.SearchKnowledgeToolHandler;
import cn.xjbpm.rule.properties.KnowledgeProperties;
import cn.xjbpm.rule.repository.KnowledgeBaseRepository;
import cn.xjbpm.rule.repository.KnowledgeChunkRepository;
import cn.xjbpm.rule.repository.KnowledgeDocumentRepository;
import cn.xjbpm.rule.repository.entity.KnowledgeBaseEntity;
import io.modelcontextprotocol.spec.McpSchema;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.context.ApplicationEventPublisher;

import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyDouble;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * 知识库启用/禁用：仅 ACTIVE 参与 AI 检索与清单。
 */
class KnowledgeBaseStatusTest {

    private KnowledgeBaseRepository knowledgeBaseRepository;
    private EmbeddingService embeddingService;
    private VectorSearchService vectorSearchService;
    private McpAuthorizer mcpAuthorizer;
    private KnowledgeBaseService service;

    @BeforeEach
    void setUp() {
        knowledgeBaseRepository = mock(KnowledgeBaseRepository.class);
        embeddingService = mock(EmbeddingService.class);
        vectorSearchService = mock(VectorSearchService.class);
        mcpAuthorizer = mock(McpAuthorizer.class);
        service = new KnowledgeBaseService(knowledgeBaseRepository,
                mock(KnowledgeDocumentRepository.class), mock(KnowledgeChunkRepository.class),
                embeddingService, vectorSearchService, new KnowledgeProperties(),
                mock(KnowledgeStorage.class), mock(ApplicationEventPublisher.class));
    }

    @Test
    void searchWithoutIdsOnlyUsesActiveKnowledgeBases() {
        when(knowledgeBaseRepository.findByStatus(KnowledgeBaseEntity.STATUS_ACTIVE))
                .thenReturn(List.of(knowledgeBase(1L), knowledgeBase(2L)));
        when(embeddingService.tryEmbed("q")).thenReturn(new float[]{1f, 0f});
        when(vectorSearchService.search(anyLong(), any(), anyInt(), anyDouble()))
                .thenReturn(new VectorSearchService.SearchOutcome(List.of(), -1, SearchReasons.OK));

        service.search(null, "q", 5, 0.5);

        verify(vectorSearchService).search(eq(1L), any(), eq(5), eq(0.5));
        verify(vectorSearchService).search(eq(2L), any(), eq(5), eq(0.5));
        verify(vectorSearchService, never()).search(eq(9L), any(), anyInt(), anyDouble());
    }

    @Test
    void searchDropsDisabledRequestedIds() {
        when(knowledgeBaseRepository.findByStatus(KnowledgeBaseEntity.STATUS_ACTIVE))
                .thenReturn(List.of(knowledgeBase(1L)));
        when(embeddingService.tryEmbed("q")).thenReturn(new float[]{1f, 0f});
        when(vectorSearchService.search(anyLong(), any(), anyInt(), anyDouble()))
                .thenReturn(new VectorSearchService.SearchOutcome(List.of(), -1, SearchReasons.OK));

        service.search(List.of(1L, 9L), "q", 5, 0.5);

        verify(vectorSearchService).search(eq(1L), any(), eq(5), eq(0.5));
        verify(vectorSearchService, never()).search(eq(9L), any(), anyInt(), anyDouble());
    }

    @Test
    void searchReturnsKbEmptyWhenOnlyDisabledRequested() {
        when(knowledgeBaseRepository.findByStatus(KnowledgeBaseEntity.STATUS_ACTIVE))
                .thenReturn(List.of(knowledgeBase(1L)));

        VectorSearchService.SearchOutcome outcome = service.search(List.of(9L), "q", 5, 0.5);

        assertEquals(SearchReasons.KB_EMPTY, outcome.reason());
        verifyNoInteractions(embeddingService, vectorSearchService);
    }

    @Test
    void updateStatusTogglesBothDirections() {
        KnowledgeBaseEntity kb = knowledgeBase(1L);
        when(knowledgeBaseRepository.findById(1L)).thenReturn(Optional.of(kb));

        service.updateStatus(1L, false);
        assertEquals(KnowledgeBaseEntity.STATUS_DISABLED, kb.getStatus());

        service.updateStatus(1L, true);
        assertEquals(KnowledgeBaseEntity.STATUS_ACTIVE, kb.getStatus());

        verify(knowledgeBaseRepository, times(2)).save(kb);
    }

    @Test
    void createForcesActiveStatusEvenWhenRequestCarriesDisabled() {
        KnowledgeBaseEntity entity = new KnowledgeBaseEntity();
        entity.setName("新建库");
        entity.setStatus(KnowledgeBaseEntity.STATUS_DISABLED);
        when(knowledgeBaseRepository.save(entity)).thenReturn(entity);

        KnowledgeBaseEntity saved = service.save(entity);

        assertEquals(KnowledgeBaseEntity.STATUS_ACTIVE, saved.getStatus());
    }

    @Test
    void listKnowledgeBasesToolExcludesDisabled() {
        KnowledgeBaseService serviceMock = mock(KnowledgeBaseService.class);
        KnowledgeBaseEntity active = knowledgeBase(1L);
        when(serviceMock.findAllActive()).thenReturn(List.of(active));
        SearchKnowledgeToolHandler handler =
                new SearchKnowledgeToolHandler(serviceMock, new KnowledgeProperties(), mcpAuthorizer);

        McpSchema.CallToolResult result = handler.listKnowledgeBases(null, Map.of());

        assertFalse(Boolean.TRUE.equals(result.isError()));
        String text = ((McpSchema.TextContent) result.content().get(0)).text();
        assertTrue(text.contains("\"id\":1"));
        verify(serviceMock, never()).findAll();
    }

    private KnowledgeBaseEntity knowledgeBase(Long id) {
        KnowledgeBaseEntity kb = new KnowledgeBaseEntity();
        kb.setId(id);
        kb.setName("库" + id);
        return kb;
    }
}
