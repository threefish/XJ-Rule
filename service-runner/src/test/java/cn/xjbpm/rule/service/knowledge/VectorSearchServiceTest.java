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
import cn.xjbpm.rule.repository.KnowledgeChunkRepository;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * VectorSearchServiceTest服务
 *
 * @author 黄川 huchuc@vip.qq.com
 */
class VectorSearchServiceTest {

    private final KnowledgeChunkRepository repository = mock(KnowledgeChunkRepository.class);
    private final VectorCache vectorCache = new VectorCache(new KnowledgeProperties());
    private final VectorSearchService service = new VectorSearchService(repository, vectorCache);

    @Test
    void returnsTopKAboveThresholdInScoreOrder() {
        when(repository.streamVectorsByKnowledgeBaseId(1L)).thenReturn(Stream.of(
                chunk(1L, new float[]{1f, 0f}),
                chunk(2L, new float[]{0.8f, 0.6f}),
                chunk(3L, new float[]{0f, 1f}),
                chunk(4L, new float[]{1f, 0f, 0f})));
        when(repository.findContentsByIdIn(any())).thenReturn(List.of(
                content(1L, "alpha"), content(2L, "beta")));

        VectorSearchService.SearchOutcome outcome =
                service.search(1L, new float[]{1f, 0f}, 2, 0.5);

        assertThat(outcome.reason()).isEqualTo("ok");
        assertThat(outcome.bestScore()).isEqualTo(1.0);
        assertThat(outcome.results()).extracting(VectorSearchService.SearchResult::chunkId)
                .containsExactly(1L, 2L);
        assertThat(outcome.results()).extracting(VectorSearchService.SearchResult::content)
                .containsExactly("alpha", "beta");
        assertThat(outcome.results().get(0).score()).isGreaterThan(outcome.results().get(1).score());
    }

    @Test
    void emptyKnowledgeBaseIsReported() {
        when(repository.streamVectorsByKnowledgeBaseId(1L)).thenReturn(Stream.empty());

        VectorSearchService.SearchOutcome outcome =
                service.search(1L, new float[]{1f, 0f}, 5, 0.4);

        assertThat(outcome.reason()).isEqualTo("kb_empty");
        assertThat(outcome.bestScore()).isEqualTo(-1);
        assertThat(outcome.results()).isEmpty();
    }

    @Test
    void noMatchKeepsBestScoreWithoutResults() {
        when(repository.streamVectorsByKnowledgeBaseId(1L)).thenReturn(Stream.of(
                chunk(1L, new float[]{0f, 1f})));

        VectorSearchService.SearchOutcome outcome =
                service.search(1L, new float[]{1f, 0f}, 5, 0.45);

        assertThat(outcome.reason()).isEqualTo("no_match");
        assertThat(outcome.bestScore()).isEqualTo(0.0);
        assertThat(outcome.results()).isEmpty();
    }

    @Test
    void deletedHitIsSkipped() {
        when(repository.streamVectorsByKnowledgeBaseId(1L)).thenReturn(Stream.of(
                chunk(1L, new float[]{1f, 0f}),
                chunk(2L, new float[]{1f, 0f})));
        when(repository.findContentsByIdIn(any())).thenReturn(List.of(content(1L, "alpha")));

        VectorSearchService.SearchOutcome outcome =
                service.search(1L, new float[]{1f, 0f}, 2, 0.5);

        assertThat(outcome.results()).extracting(VectorSearchService.SearchResult::chunkId)
                .containsExactly(1L);
    }

    @Test
    void secondSearchReusesCachedVectors() {
        when(repository.streamVectorsByKnowledgeBaseId(1L)).thenReturn(Stream.of(
                chunk(1L, new float[]{1f, 0f})));
        when(repository.findContentsByIdIn(any())).thenReturn(List.of(content(1L, "alpha")));

        VectorSearchService.SearchOutcome first = service.search(1L, new float[]{1f, 0f}, 5, 0.5);
        VectorSearchService.SearchOutcome second = service.search(1L, new float[]{1f, 0f}, 5, 0.5);

        assertThat(second.results()).isEqualTo(first.results());
        verify(repository, times(1)).streamVectorsByKnowledgeBaseId(1L);
    }

    private KnowledgeChunkRepository.ChunkVectorProjection chunk(Long id, float[] vector) {
        byte[] bytes = EmbeddingService.floatsToBytes(vector);
        return new KnowledgeChunkRepository.ChunkVectorProjection() {
            @Override
            public Long getId() {
                return id;
            }

            @Override
            public Long getKnowledgeBaseId() {
                return 1L;
            }

            @Override
            public Long getDocumentId() {
                return 10L;
            }

            @Override
            public byte[] getEmbedding() {
                return bytes;
            }
        };
    }

    private KnowledgeChunkRepository.ChunkContentProjection content(Long id, String text) {
        return new KnowledgeChunkRepository.ChunkContentProjection() {
            @Override
            public Long getId() {
                return id;
            }

            @Override
            public String getContent() {
                return text;
            }
        };
    }
}
