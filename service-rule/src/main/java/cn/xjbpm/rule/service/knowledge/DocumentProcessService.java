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

import cn.xjbpm.rule.common.utils.TokenEstimator;
import cn.xjbpm.rule.properties.KnowledgeProperties;
import cn.xjbpm.rule.repository.KnowledgeDocumentRepository;
import cn.xjbpm.rule.repository.entity.KnowledgeChunkEntity;
import cn.xjbpm.rule.repository.entity.KnowledgeDocumentEntity;
import cn.xjbpm.rule.constant.Messages;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.List;

/**
 * 文档处理服务
 * <p>
 * 由 {@link KnowledgeDocumentWorker} 按队列顺序串行调用，执行解析、分块与本地 ONNX 向量化，
 * 避免多文档并发推理打满 CPU。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class DocumentProcessService {

    private final KnowledgeDocumentRepository documentRepository;
    private final DocumentParserService documentParserService;
    private final TextChunkingService textChunkingService;
    private final EmbeddingService embeddingService;
    private final DocumentChunkStore chunkStore;
    /** 分块落库重试次数与退避等运行期参数 */
    private final KnowledgeProperties knowledgeProperties;

    public void processDocument(Long documentId, String filePath, String fileType,
                                int chunkSize, int chunkOverlap) {
        KnowledgeDocumentEntity doc = documentRepository.findById(documentId).orElse(null);
        if (doc == null) {
            log.error("文档处理失败，文档不存在: {}", documentId);
            return;
        }

        Runtime rt = Runtime.getRuntime();
        log.info("文档处理开始: docId={}, JVM空闲={}MB, 最大={}MB",
                documentId, rt.freeMemory() / 1024 / 1024, rt.maxMemory() / 1024 / 1024);

        try {
            doc.setStatus(KnowledgeDocumentEntity.STATUS_PROCESSING);
            documentRepository.save(doc);

            // 1. 解析文档
            log.info("开始解析文档: docId={}, fileType={}", documentId, fileType);
            String text = documentParserService.parse(filePath, fileType);
            if (text == null || text.isBlank()) {
                throw new RuntimeException("文档内容为空");
            }
            log.info("文档解析完成: docId={}, 文本长度={}, JVM空闲={}MB",
                    documentId, text.length(), rt.freeMemory() / 1024 / 1024);

            // 2. 分块
            List<String> chunks = textChunkingService.chunk(text, chunkSize, chunkOverlap);
            log.info("文档分块完成: docId={}, 分块数={}, JVM空闲={}MB",
                    documentId, chunks.size(), rt.freeMemory() / 1024 / 1024);

            if (chunks.isEmpty()) {
                // 空文档同样走整篇替换：清掉历史残留分块后再标 READY
                chunkStore.replaceChunks(documentId, List.of());
                return;
            }

            // 3. 本地生成 Embedding
            long beforeEmbed = rt.freeMemory();
            log.info("开始生成本地 Embedding: docId={}, 批次数={}, JVM空闲={}MB",
                    documentId, chunks.size(), beforeEmbed / 1024 / 1024);
            List<float[]> embeddings = embeddingService.embedBatch(chunks, 20);
            long afterEmbed = rt.freeMemory();
            log.info("Embedding 生成完成: docId={}, 向量数={}, 维度={}, 内存变化={}MB, JVM空闲={}MB",
                    documentId, embeddings.size(), embeddings.get(0).length,
                    (beforeEmbed - afterEmbed) / 1024 / 1024,
                    afterEmbed / 1024 / 1024);

            // 4. 存储分块（整篇替换 + 分批写入 + 失败重试）
            List<KnowledgeChunkEntity> entities = new ArrayList<>(chunks.size());
            for (int i = 0; i < chunks.size(); i++) {
                KnowledgeChunkEntity chunk = new KnowledgeChunkEntity();
                chunk.setKnowledgeBaseId(doc.getKnowledgeBaseId());
                chunk.setDocumentId(documentId);
                chunk.setContent(chunks.get(i));
                chunk.setEmbedding(EmbeddingService.floatsToBytes(embeddings.get(i)));
                chunk.setEmbeddingDim(embeddings.get(i).length);
                chunk.setChunkIndex(i);
                chunk.setTokenCount(TokenEstimator.estimate(chunks.get(i)));
                entities.add(chunk);
            }
            persistWithRetry(documentId, entities);

            log.info("文档处理完成: docId={}, chunks={}, JVM空闲={}MB",
                    documentId, chunks.size(), rt.freeMemory() / 1024 / 1024);

        } catch (OutOfMemoryError oom) {
            log.error("文档处理时内存不足(OOM): docId={}, JVM空闲={}MB, 最大={}MB",
                    documentId, rt.freeMemory() / 1024 / 1024, rt.maxMemory() / 1024 / 1024, oom);
            markFailedSafely(documentId, "内存不足(OOM)");
        } catch (Exception e) {
            if (Thread.currentThread().isInterrupted()) {
                log.warn("文档处理被中断，保留 PROCESSING 等待重启恢复: docId={}", documentId);
                return;
            }
            log.error("文档处理失败: docId={}", documentId, e);
            markFailedSafely(documentId, e.getMessage() != null ? e.getMessage() : Messages.UNKNOWN_ERROR);
        }
    }

    /**
     * 整篇分块落库，失败按次数重试。每次尝试都是独立事务（含"先删后写"），
     * 失败已整体回滚，重试不需要再清理半篇数据
     */
    private void persistWithRetry(Long documentId, List<KnowledgeChunkEntity> entities) {
        // 分块落库失败后的重试次数（不含首次）；数据库短暂不可用时不至于整篇作废
        int attempts = Math.max(1, knowledgeProperties.getPersistRetries() + 1);
        RuntimeException last = null;
        for (int attempt = 1; attempt <= attempts; attempt++) {
            try {
                chunkStore.replaceChunks(documentId, entities);
                return;
            } catch (RuntimeException e) {
                last = e;
                log.warn("分块落库失败: docId={}, 第 {}/{} 次, error={}",
                        documentId, attempt, attempts, e.getMessage());
                if (attempt < attempts && !sleepBackoff(attempt)) {
                    break;
                }
            }
        }
        throw last;
    }

    private boolean sleepBackoff(int attempt) {
        try {
            Thread.sleep(Math.max(0L, knowledgeProperties.getRetryBackoffMs()) * attempt);
            return true;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        }
    }

    private void markFailedSafely(Long documentId, String message) {
        try {
            chunkStore.markFailed(documentId, message);
        } catch (RuntimeException e) {
            log.error("文档失败状态落库失败，需人工修复: docId={}", documentId, e);
        }
    }
}
