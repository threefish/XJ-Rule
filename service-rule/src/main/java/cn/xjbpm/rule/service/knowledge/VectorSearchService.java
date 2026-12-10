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

import cn.xjbpm.rule.constant.SearchReasons;
import cn.xjbpm.rule.repository.KnowledgeChunkRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.PriorityQueue;
import java.util.stream.Stream;

/**
 * 向量检索服务
 * <p>
 * 基于 MySQL 存储的向量数据，在 Java 层计算余弦相似度，返回 Top-K 结果。
 * 适合中小规模知识库（&lt; 10 万条 chunk）。
 * <p>
 * 扫描过程只保留 Top-K 堆和向量投影，不再把全部分块实体（正文 + 向量）装进堆；
 * 命中后再按 id 回填正文。解码后的向量按知识库缓存在 {@link VectorCache}，
 * 未命中时流式加载，库数据变更后由事务提交事件失效。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class VectorSearchService {

    private final KnowledgeChunkRepository chunkRepository;
    private final VectorCache vectorCache;

    /**
     * 检索结果
     */
    public record SearchResult(
            Long chunkId,
            Long knowledgeBaseId,
            Long documentId,
            String content,
            double score
    ) {}

    /**
     * 检索结论
     *
     * @param results   过阈值的 Top-K 结果
     * @param bestScore 全库最高余弦，不受阈值影响；未计算时为 -1
     * @param reason    ok / kb_empty / no_match
     */
    public record SearchOutcome(List<SearchResult> results, double bestScore, String reason) {}

    /**
     * 在指定知识库中检索与查询向量最相似的 Top-K 分块
     *
     * @param knowledgeBaseId 知识库 ID
     * @param queryVector     查询向量
     * @param topK            返回结果数
     * @param minScore        最低相似度阈值
     * @return 检索结论，results 按相似度降序
     */
    @Transactional(readOnly = true)
    public SearchOutcome search(Long knowledgeBaseId, float[] queryVector, int topK, double minScore) {
        int limit = Math.max(1, topK);
        PriorityQueue<ScoredChunk> top = new PriorityQueue<>(limit, Comparator.comparingDouble(ScoredChunk::score));
        double bestScore = -1;
        int scanned = 0;
        int skipped = 0;

        List<VectorCache.CachedVector> vectors = vectorCache.getOrLoad(knowledgeBaseId,
                () -> loadVectors(knowledgeBaseId));
        for (VectorCache.CachedVector chunk : vectors) {
            scanned++;
            try {
                float[] chunkVector = chunk.embedding();
                if (chunkVector.length != queryVector.length) {
                    log.warn("分块 {} 向量维度 {} 与查询向量维度 {} 不一致，跳过",
                            chunk.chunkId(), chunkVector.length, queryVector.length);
                    skipped++;
                    continue;
                }
                double score = EmbeddingService.cosineSimilarity(queryVector, chunkVector);
                bestScore = Math.max(bestScore, score);
                if (score < minScore) {
                    continue;
                }
                if (top.size() < limit) {
                    top.add(new ScoredChunk(chunk, score));
                } else if (score > top.peek().score()) {
                    top.poll();
                    top.add(new ScoredChunk(chunk, score));
                }
            } catch (Exception e) {
                log.warn("计算分块 {} 相似度失败", chunk.chunkId(), e);
                skipped++;
            }
        }

        if (scanned == 0) {
            log.warn("知识库 {} 中没有分块数据", knowledgeBaseId);
            return new SearchOutcome(List.of(), -1, SearchReasons.KB_EMPTY);
        }

        List<ScoredChunk> ranked = new ArrayList<>(top);
        ranked.sort(Comparator.comparingDouble(ScoredChunk::score).reversed());

        List<Long> ids = ranked.stream().map(sc -> sc.chunk().chunkId()).toList();
        Map<Long, String> contentById = new HashMap<>();
        if (!ids.isEmpty()) {
            for (KnowledgeChunkRepository.ChunkContentProjection projection : chunkRepository.findContentsByIdIn(ids)) {
                contentById.put(projection.getId(), projection.getContent());
            }
        }

        List<SearchResult> results = new ArrayList<>(ranked.size());
        for (ScoredChunk sc : ranked) {
            String content = contentById.get(sc.chunk().chunkId());
            if (content == null) {
                // 扫描后分块被删除，跳过避免返回空正文
                continue;
            }
            results.add(new SearchResult(
                    sc.chunk().chunkId(),
                    sc.chunk().knowledgeBaseId(),
                    sc.chunk().documentId(),
                    content,
                    sc.score()
            ));
        }

        String reason = results.isEmpty() ? SearchReasons.NO_MATCH : SearchReasons.OK;
        log.info("知识库 {} 向量检索完成: 扫描 {} 个, 跳过 {} 个, 命中 {} 条 (阈值 {}), 全库最高分 {}, 返回 Top {}, reason={}",
                knowledgeBaseId, scanned, skipped, top.size(), minScore,
                String.format("%.4f", bestScore), results.size(), reason);
        return new SearchOutcome(results, bestScore, reason);
    }

    /**
     * 未命中缓存时流式加载并解码向量；单条解码失败只跳过该条，不影响整库检索
     */
    private List<VectorCache.CachedVector> loadVectors(Long knowledgeBaseId) {
        List<VectorCache.CachedVector> vectors = new ArrayList<>();
        try (Stream<KnowledgeChunkRepository.ChunkVectorProjection> stream =
                     chunkRepository.streamVectorsByKnowledgeBaseId(knowledgeBaseId)) {
            stream.forEach(chunk -> {
                try {
                    vectors.add(new VectorCache.CachedVector(
                            chunk.getId(),
                            chunk.getKnowledgeBaseId(),
                            chunk.getDocumentId(),
                            EmbeddingService.bytesToFloats(chunk.getEmbedding())));
                } catch (Exception e) {
                    log.warn("分块 {} 向量解码失败，跳过", chunk.getId(), e);
                }
            });
        }
        return vectors;
    }

    private record ScoredChunk(VectorCache.CachedVector chunk, double score) {}
}
