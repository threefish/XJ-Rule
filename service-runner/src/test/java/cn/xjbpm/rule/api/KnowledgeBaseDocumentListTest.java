/**
 * Copyright 2025 threefish.
 * <p>
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 * <p>
 * http://www.apache.org/licenses/LICENSE-2.0
 */

package cn.xjbpm.rule.api;

import cn.xjbpm.rule.repository.KnowledgeBaseRepository;
import cn.xjbpm.rule.repository.KnowledgeDocumentRepository;
import cn.xjbpm.rule.repository.entity.KnowledgeDocumentEntity;
import cn.xjbpm.rule.service.knowledge.EmbeddingService;
import cn.xjbpm.rule.service.knowledge.KnowledgeBaseService;
import cn.xjbpm.rule.vo.KnowledgeDocumentVO;
import cn.xjbpm.rule.vo.common.ResultVO;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * 文档列表必须受上限约束，避免一次拉回整个知识库
 */
class KnowledgeBaseDocumentListTest {

    private final KnowledgeBaseService knowledgeBaseService = mock(KnowledgeBaseService.class);
    private final KnowledgeBaseApi api = new KnowledgeBaseApi(
            knowledgeBaseService,
            mock(EmbeddingService.class),
            mock(KnowledgeBaseRepository.class),
            mock(KnowledgeDocumentRepository.class));

    @Test
    void defaultLimitIsTwoHundred() {
        when(knowledgeBaseService.findDocuments(1L)).thenReturn(documents(500));

        ResultVO<List<KnowledgeDocumentVO.Detail>> result = api.documentList(1L, 200);

        assertThat(result.getData()).hasSize(200);
    }

    @Test
    void limitIsCappedAtOneThousand() {
        when(knowledgeBaseService.findDocuments(1L)).thenReturn(documents(1200));

        ResultVO<List<KnowledgeDocumentVO.Detail>> result = api.documentList(1L, 5000);

        assertThat(result.getData()).hasSize(1000);
    }

    @Test
    void smallerLimitIsRespected() {
        when(knowledgeBaseService.findDocuments(1L)).thenReturn(documents(10));

        ResultVO<List<KnowledgeDocumentVO.Detail>> result = api.documentList(1L, 3);

        assertThat(result.getData()).hasSize(3);
    }

    private List<KnowledgeDocumentEntity> documents(int count) {
        return IntStream.range(0, count).mapToObj(index -> {
            KnowledgeDocumentEntity doc = new KnowledgeDocumentEntity();
            doc.setId((long) index);
            doc.setKnowledgeBaseId(1L);
            doc.setFileName("doc-" + index + ".txt");
            return doc;
        }).toList();
    }
}
