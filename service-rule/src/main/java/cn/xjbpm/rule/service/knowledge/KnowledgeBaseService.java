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

import cn.xjbpm.rule.constant.FileTypes;
import cn.xjbpm.rule.constant.SearchReasons;
import cn.xjbpm.rule.listener.event.KnowledgeVectorsChangedEvent;
import cn.xjbpm.rule.properties.KnowledgeProperties;
import cn.xjbpm.rule.repository.KnowledgeBaseRepository;
import cn.xjbpm.rule.repository.KnowledgeChunkRepository;
import cn.xjbpm.rule.repository.KnowledgeDocumentRepository;
import cn.xjbpm.rule.repository.entity.KnowledgeBaseEntity;
import cn.xjbpm.rule.repository.entity.KnowledgeChunkEntity;
import cn.xjbpm.rule.repository.entity.KnowledgeDocumentEntity;
import cn.xjbpm.rule.vo.KnowledgeCalibrateVO;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.HexFormat;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ThreadLocalRandom;
import java.util.stream.Collectors;

/**
 * 知识库管理服务
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class KnowledgeBaseService {

    private static final long MAX_DOCUMENT_SIZE = 10L * 1024 * 1024;

    private final KnowledgeBaseRepository knowledgeBaseRepository;
    private final KnowledgeDocumentRepository documentRepository;
    private final KnowledgeChunkRepository chunkRepository;
    private final EmbeddingService embeddingService;
    private final VectorSearchService vectorSearchService;
    private final KnowledgeProperties knowledgeProperties;
    private final KnowledgeStorage knowledgeStorage;
    private final ApplicationEventPublisher eventPublisher;

    // ==================== 知识库 CRUD ====================

    public Page<KnowledgeBaseEntity> findPage(Pageable pageable) {
        return knowledgeBaseRepository.findAll(pageable);
    }

    public List<KnowledgeBaseEntity> findAll() {
        return knowledgeBaseRepository.findAll();
    }

    /** 可被 AI 检索的知识库：仅启用状态，禁用与状态缺失一律不暴露 */
    public List<KnowledgeBaseEntity> findAllActive() {
        return knowledgeBaseRepository.findByStatus(KnowledgeBaseEntity.STATUS_ACTIVE);
    }

    public KnowledgeBaseEntity findById(Long id) {
        return knowledgeBaseRepository.findById(id)
                .orElseThrow(() -> new RuntimeException("知识库不存在: " + id));
    }

    @Transactional
    public KnowledgeBaseEntity save(KnowledgeBaseEntity entity) {
        if (entity.getId() != null) {
            KnowledgeBaseEntity existing = findById(entity.getId());
            existing.setName(entity.getName());
            existing.setDescription(entity.getDescription());
            existing.setChunkSize(entity.getChunkSize());
            existing.setChunkOverlap(entity.getChunkOverlap());
            return knowledgeBaseRepository.save(existing);
        }
        // 状态只由 /status 控制，新建一律启用，避免请求体携带状态绕过管理端
        entity.setStatus(KnowledgeBaseEntity.STATUS_ACTIVE);
        return knowledgeBaseRepository.save(entity);
    }

    /**
     * 启用/禁用知识库。禁用后不参与 AI 检索，也不出现在 list_knowledge_bases 清单中。
     */
    @Transactional
    public void updateStatus(Long id, boolean enabled) {
        KnowledgeBaseEntity kb = findById(id);
        String next = enabled ? KnowledgeBaseEntity.STATUS_ACTIVE : KnowledgeBaseEntity.STATUS_DISABLED;
        if (next.equals(kb.getStatus())) {
            return;
        }
        kb.setStatus(next);
        knowledgeBaseRepository.save(kb);
        log.info("知识库状态变更: id={}, name={}, status={}", id, kb.getName(), next);
    }

    @Transactional
    public void delete(Long id) {
        chunkRepository.deleteByKnowledgeBaseId(id);
        documentRepository.deleteByKnowledgeBaseId(id);
        knowledgeBaseRepository.deleteById(id);
        eventPublisher.publishEvent(new KnowledgeVectorsChangedEvent(id));
        afterCommit(() -> knowledgeStorage.deleteKnowledgeDir(id));
        log.info("知识库删除: id={}", id);
    }

    // ==================== 文档管理 ====================

    public List<KnowledgeDocumentEntity> findDocuments(Long knowledgeBaseId) {
        return documentRepository.findByKnowledgeBaseIdOrderByIdDesc(knowledgeBaseId);
    }

    /**
     * 上传文档。同一知识库内按内容 SHA-256 去重，重复时直接返回已有文档。
     * 先落库拿 docId，再按 docId 命名落盘：事务回滚时按 afterCompletion 把文件清掉，
     * 提交后文档保持 PENDING，由后台队列按上传顺序处理。
     */
    @Transactional
    public UploadResult uploadDocument(Long knowledgeBaseId, MultipartFile file) throws IOException {
        String fileName = file.getOriginalFilename();
        if (!org.springframework.util.StringUtils.hasText(fileName)) {
            throw new IllegalArgumentException("文件名不能为空");
        }
        if (file.isEmpty() || file.getSize() > MAX_DOCUMENT_SIZE) {
            throw new IllegalArgumentException(file.isEmpty() ? "文件不能为空" : "文件大小不能超过 10MB");
        }

        String contentHash = sha256(file);
        KnowledgeBaseEntity kb = knowledgeBaseRepository.findByIdForUpdate(knowledgeBaseId)
                .orElseThrow(() -> new IllegalArgumentException("知识库不存在: " + knowledgeBaseId));

        KnowledgeDocumentEntity existing = documentRepository
                .findFirstByKnowledgeBaseIdAndContentHashOrderByIdAsc(knowledgeBaseId, contentHash)
                .orElse(null);
        if (existing != null) {
            log.info("文档内容重复，跳过上传: knowledgeBaseId={}, fileName={}, existingDocId={}, status={}",
                    knowledgeBaseId, fileName, existing.getId(), existing.getStatus());
            return new UploadResult(existing, true);
        }

        KnowledgeDocumentEntity doc = new KnowledgeDocumentEntity();
        doc.setKnowledgeBaseId(knowledgeBaseId);
        doc.setFileName(fileName);
        doc.setFileType(getFileType(fileName));
        doc.setFileSize(file.getSize());
        doc.setContentHash(contentHash);
        doc.setStatus(KnowledgeDocumentEntity.STATUS_PENDING);
        doc = documentRepository.save(doc);

        Path filePath = knowledgeStorage.dir(knowledgeBaseId)
                .resolve(knowledgeStorage.storedName(doc.getId(), fileName));
        try {
            Files.createDirectories(filePath.getParent());
            file.transferTo(filePath.toFile());
        } catch (IOException | RuntimeException e) {
            knowledgeStorage.deleteQuietly(filePath);
            throw e;
        }

        kb.setDocumentCount((int) documentRepository.countByKnowledgeBaseId(knowledgeBaseId));
        knowledgeBaseRepository.save(kb);

        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCompletion(int status) {
                    if (status != TransactionSynchronization.STATUS_COMMITTED) {
                        knowledgeStorage.deleteQuietly(filePath);
                    }
                }
            });
        }

        log.info("文档上传: knowledgeBaseId={}, fileName={}, docId={}, contentHash={}",
                knowledgeBaseId, fileName, doc.getId(), contentHash);
        return new UploadResult(doc, false);
    }

    @Transactional
    public void retryDocument(Long documentId) {
        KnowledgeDocumentEntity doc = documentRepository.findById(documentId)
                .orElseThrow(() -> new IllegalArgumentException("文档不存在: " + documentId));
        if (!KnowledgeDocumentEntity.STATUS_FAILED.equals(doc.getStatus())) {
            throw new IllegalArgumentException("只有处理失败的文档可以重试");
        }
        knowledgeStorage.findSource(doc.getKnowledgeBaseId(), doc.getId(), doc.getFileName(), doc.getCreateTime())
                .orElseThrow(() -> new IllegalArgumentException("源文件已丢失，无法重试，请重新上传"));
        doc.setStatus(KnowledgeDocumentEntity.STATUS_PENDING);
        doc.setErrorMessage(null);
        doc.setChunkCount(0);
        documentRepository.save(doc);
        log.info("文档重新加入处理队列: documentId={}, knowledgeBaseId={}",
                documentId, doc.getKnowledgeBaseId());
    }

    private String sha256(MultipartFile file) throws IOException {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            try (InputStream input = file.getInputStream()) {
                byte[] buffer = new byte[8192];
                int read;
                while ((read = input.read(buffer)) != -1) {
                    digest.update(buffer, 0, read);
                }
            }
            return HexFormat.of().formatHex(digest.digest());
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 不可用", e);
        }
    }

    public record UploadResult(KnowledgeDocumentEntity document, boolean duplicate) {
    }

    @Transactional
    public void deleteDocument(Long documentId) {
        KnowledgeDocumentEntity doc = documentRepository.findById(documentId)
                .orElseThrow(() -> new RuntimeException("文档不存在: " + documentId));
        final Long knowledgeBaseId = doc.getKnowledgeBaseId();
        final String fileName = doc.getFileName();
        final java.time.LocalDateTime createTime = doc.getCreateTime();

        chunkRepository.deleteByDocumentId(documentId);
        documentRepository.deleteById(documentId);
        eventPublisher.publishEvent(new KnowledgeVectorsChangedEvent(knowledgeBaseId));

        KnowledgeBaseEntity kb = knowledgeBaseRepository.findById(knowledgeBaseId).orElse(null);
        if (kb != null) {
            kb.setDocumentCount((int) documentRepository.countByKnowledgeBaseId(kb.getId()));
            kb.setChunkCount((int) chunkRepository.countByKnowledgeBaseId(kb.getId()));
            knowledgeBaseRepository.save(kb);
        }
        // 数据库提交后再删文件：删除事务回滚时文档还在，源文件必须保留
        afterCommit(() -> knowledgeStorage.deleteSource(knowledgeBaseId, documentId, fileName, createTime));

        log.info("文档删除: documentId={}, knowledgeBaseId={}", documentId, knowledgeBaseId);
    }

    // ==================== 向量检索 ====================

    /** 使用配置阈值的检索 */
    public VectorSearchService.SearchOutcome search(List<Long> knowledgeBaseIds, String query, Integer topK) {
        return search(knowledgeBaseIds, query, topK, null);
    }

    /**
     * 向量检索。
     *
     * @param minScore 达标线；传 null 用配置的 rule.knowledge.search.min-vector-score
     */
    public VectorSearchService.SearchOutcome search(List<Long> knowledgeBaseIds, String query,
                                                    Integer topK, Double minScore) {
        double minVectorScore = minScore != null ? minScore : knowledgeProperties.getSearch().getMinVectorScore();
        int limit = topK != null && topK > 0 ? topK : knowledgeProperties.getSearch().getTopK();

        // 仅启用状态的知识库可检索：未指定时枚举全部启用库，指定时丢弃禁用/不存在的 ID
        Set<Long> activeIds = findAllActive().stream()
                .map(KnowledgeBaseEntity::getId)
                .collect(Collectors.toSet());
        List<Long> kbIds;
        if (knowledgeBaseIds == null || knowledgeBaseIds.isEmpty()) {
            kbIds = new ArrayList<>(activeIds);
        } else {
            kbIds = knowledgeBaseIds.stream()
                    .filter(activeIds::contains)
                    .distinct()
                    .collect(Collectors.toList());
            if (kbIds.size() < knowledgeBaseIds.stream().distinct().count()) {
                log.info("检索请求包含非启用知识库，已忽略: 请求 {} 个, 可用 {} 个",
                        knowledgeBaseIds.size(), kbIds.size());
            }
        }
        if (kbIds.isEmpty()) {
            return new VectorSearchService.SearchOutcome(List.of(), -1, SearchReasons.KB_EMPTY);
        }
        if (query == null || query.isBlank()) {
            return new VectorSearchService.SearchOutcome(List.of(), -1, "invalid_query");
        }

        float[] queryVector = embeddingService.tryEmbed(query);
        if (queryVector == null) {
            log.warn("Embedding 未就绪，知识库检索降级: query 长度={}", query.length());
            return new VectorSearchService.SearchOutcome(List.of(), -1, "model_not_ready");
        }

        List<VectorSearchService.SearchResult> allResults = new ArrayList<>();
        double bestScore = -1;
        for (Long kbId : kbIds) {
            VectorSearchService.SearchOutcome outcome =
                    vectorSearchService.search(kbId, queryVector, limit, minVectorScore);
            allResults.addAll(outcome.results());
            bestScore = Math.max(bestScore, outcome.bestScore());
        }

        allResults.sort((a, b) -> Double.compare(b.score(), a.score()));
        if (allResults.size() > limit) {
            allResults = allResults.subList(0, limit);
        }

        // 全库最高分为 -1 说明没有任何可比向量（各库都空或维度都不符），按 kb_empty 处理
        String reason = !allResults.isEmpty() ? SearchReasons.OK : (bestScore < 0 ? SearchReasons.KB_EMPTY : SearchReasons.NO_MATCH);
        List<VectorSearchService.SearchResult> results = List.copyOf(allResults);
        log.info("知识库检索汇总: 库 {} 个, 候选命中 {} 条, 全库最高分 {}, 阈值 {}, 返回 Top {}, reason={}",
                kbIds.size(), results.size(), String.format("%.4f", bestScore), minVectorScore,
                results.size(), reason);
        return new VectorSearchService.SearchOutcome(results, bestScore, reason);
    }

    /**
     * 检索结果补全为引用所需的展示字段。文档已删除时名称留空，引用仍可展示片段。
     */
    public List<KnowledgeReference> describeResults(List<VectorSearchService.SearchResult> results) {
        if (results == null || results.isEmpty()) {
            return List.of();
        }
        Set<Long> kbIds = results.stream()
                .map(VectorSearchService.SearchResult::knowledgeBaseId)
                .collect(Collectors.toSet());
        Set<Long> docIds = results.stream()
                .map(VectorSearchService.SearchResult::documentId)
                .collect(Collectors.toSet());
        Map<Long, String> kbNames = knowledgeBaseRepository.findAllById(kbIds).stream()
                .collect(Collectors.toMap(KnowledgeBaseEntity::getId, KnowledgeBaseEntity::getName));
        Map<Long, KnowledgeDocumentEntity> documents = documentRepository.findAllById(docIds).stream()
                .collect(Collectors.toMap(KnowledgeDocumentEntity::getId, doc -> doc));
        return results.stream().map(result -> {
            KnowledgeDocumentEntity document = documents.get(result.documentId());
            return new KnowledgeReference(
                    result.chunkId(),
                    result.knowledgeBaseId(),
                    kbNames.getOrDefault(result.knowledgeBaseId(), ""),
                    result.documentId(),
                    document == null ? "" : document.getFileName(),
                    document == null ? "" : document.getFileType(),
                    document == null || document.getFileSize() == null ? 0L : document.getFileSize(),
                    document == null ? null : document.getCreateTime(),
                    document == null ? null : document.getUpdateTime(),
                    result.content(),
                    result.score());
        }).toList();
    }

    /**
     * 定位引用对应的原始文件。数据库行在而磁盘文件缺失时同样返回空，由接口回 404。
     */
    public Optional<SourceDocument> findSourceDocument(Long documentId) {
        if (documentId == null) {
            return Optional.empty();
        }
        return documentRepository.findById(documentId).flatMap(document ->
                knowledgeStorage.findSource(document.getKnowledgeBaseId(), document.getId(),
                                document.getFileName(), document.getCreateTime())
                        .map(path -> new SourceDocument(document.getId(), document.getKnowledgeBaseId(),
                                document.getFileName(), document.getFileType(), path)));
    }

    /** 检索结果的引用展示字段；createTime 为入库时间，updateTime 为最近重新处理/更新时间 */
    public record KnowledgeReference(
            Long chunkId,
            Long knowledgeBaseId,
            String knowledgeBaseName,
            Long documentId,
            String documentName,
            String fileType,
            Long fileSize,
            LocalDateTime createTime,
            LocalDateTime updateTime,
            String content,
            double score
    ) {}

    /** 引用对应的原始文档文件 */
    public record SourceDocument(
            Long documentId,
            Long knowledgeBaseId,
            String fileName,
            String fileType,
            Path path
    ) {}

    // ==================== 阈值标定 ====================

    /**
     * 统计「正样本 / 难负样本 / 易负样本」三档余弦分布，供管理端回填 minVectorScore。
     * 输出只是分布，不是结论：样本不足时明确标注，不允许把猜测值当标定结果。
     */
    public Map<String, Object> calibrate(KnowledgeCalibrateVO.Request request) {
        Map<String, Object> result = new LinkedHashMap<>();
        Long kbId = request.getKnowledgeBaseId();
        if (kbId == null) {
            result.put("error", "knowledgeBaseId 不能为空");
            return result;
        }
        List<KnowledgeChunkEntity> chunks = chunkRepository.findByKnowledgeBaseId(kbId);
        if (chunks.isEmpty()) {
            result.put("error", "知识库 " + kbId + " 没有分块数据");
            return result;
        }
        if (!embeddingService.isReady()) {
            result.put("error", "Embedding 模型未就绪，无法标定");
            return result;
        }

        List<KnowledgeCalibrateVO.Sample> samples = request.getSamples() == null
                ? List.of() : request.getSamples().stream().filter(s -> s.getQuery() != null && !s.getQuery().isBlank()).toList();
        boolean autoGenerated = false;
        if (samples.isEmpty()) {
            if (!Boolean.TRUE.equals(request.getGenerateIfEmpty())) {
                result.put("error", "samples 为空。真实提问样本（P6）才是可靠输入；"
                        + "确需自动生成兜底样本时，请传 generateIfEmpty=true");
                return result;
            }
            int want = request.getAutoSampleCount() != null && request.getAutoSampleCount() > 0
                    ? Math.min(request.getAutoSampleCount(), 100) : 30;
            samples = buildAutoSamples(chunks, want);
            autoGenerated = true;
        }

        Map<Long, KnowledgeChunkEntity> chunkById = chunks.stream()
                .collect(Collectors.toMap(KnowledgeChunkEntity::getId, c -> c, (a, b) -> a));

        List<Double> positives = new ArrayList<>();
        List<Double> hardNegatives = new ArrayList<>();
        List<Double> easyNegatives = new ArrayList<>();
        int missingExpected = 0;

        for (KnowledgeCalibrateVO.Sample sample : samples) {
            float[] queryVector = embeddingService.tryEmbed(sample.getQuery());
            if (queryVector == null) {
                continue;
            }
            KnowledgeChunkEntity expected = chunkById.get(sample.getExpectedChunkId());
            for (KnowledgeChunkEntity chunk : chunks) {
                double score = cosine(queryVector, chunk);
                if (score < 0) {
                    continue;
                }
                boolean isExpected = expected != null && chunk.getId().equals(expected.getId());
                if (isExpected) {
                    positives.add(score);
                } else if (expected != null && chunk.getDocumentId().equals(expected.getDocumentId())) {
                    hardNegatives.add(score);
                } else {
                    easyNegatives.add(score);
                }
            }
            if (sample.getExpectedChunkId() == null || expected == null) {
                missingExpected++;
            }
        }

        int sampleCount = samples.size();
        result.put("knowledgeBaseId", kbId);
        result.put("chunkCount", chunks.size());
        result.put("sampleCount", sampleCount);
        result.put("autoGenerated", autoGenerated);
        result.put("missingExpectedCount", missingExpected);
        result.put("minVectorScore", knowledgeProperties.getSearch().getMinVectorScore());
        result.put("positive", summarize(positives));
        result.put("hardNegative", summarize(hardNegatives));
        result.put("easyNegative", summarize(easyNegatives));
        // 正负样本可分性：正样本 p50 与难负样本 p90 之间的空隙
        Double posP50 = percentile(positives, 50);
        Double hardP90 = percentile(hardNegatives, 90);
        result.put("separationGap", posP50 != null && hardP90 != null
                ? round(posP50 - hardP90) : null);
        boolean enough = !autoGenerated && sampleCount >= 20;
        result.put("representative", enough);
        result.put("note", autoGenerated
                ? "正样本由 chunk 中段随机句子生成，分数存在上偏，本次输出不足以代表生产分布"
                : (enough ? "样本量达标" : "真实样本不足 20 条，分布仅供参考，不要据此定阈值"));

        log.info("阈值标定完成: kbId={}, 样本 {} 条, 正样本 p50 {}, 难负 p90 {}, 易负 p50 {}, 自动生成={}",
                kbId, sampleCount, posP50, hardP90, percentile(easyNegatives, 50), autoGenerated);
        return result;
    }

    /**
     * 兜底正样本：从 chunk 中间随机取一句。
     * 不能取前 N 字 —— 前缀几乎是该 chunk 的子串，正样本分数虚高，标定等于白做。
     */
    private List<KnowledgeCalibrateVO.Sample> buildAutoSamples(List<KnowledgeChunkEntity> chunks, int want) {
        List<KnowledgeCalibrateVO.Sample> samples = new ArrayList<>();
        List<KnowledgeChunkEntity> shuffled = new ArrayList<>(chunks);
        Collections.shuffle(shuffled, ThreadLocalRandom.current());
        for (KnowledgeChunkEntity chunk : shuffled) {
            if (samples.size() >= want) {
                break;
            }
            String sentence = pickMiddleSentence(chunk.getContent());
            if (sentence == null) {
                continue;
            }
            KnowledgeCalibrateVO.Sample sample = new KnowledgeCalibrateVO.Sample();
            sample.setQuery(sentence);
            sample.setExpectedChunkId(chunk.getId());
            samples.add(sample);
        }
        return samples;
    }

    /** 取内容中段的一个句子（最多 60 字），取不到返回 null */
    private String pickMiddleSentence(String content) {
        if (content == null || content.isBlank()) {
            return null;
        }
        String[] parts = content.split("[。；;!！?？\\n]+");
        List<String> candidates = new ArrayList<>();
        for (String part : parts) {
            String trimmed = part.trim();
            if (trimmed.length() >= 10) {
                candidates.add(trimmed);
            }
        }
        if (candidates.isEmpty()) {
            return null;
        }
        int from = Math.max(1, candidates.size() / 3);
        int to = Math.max(from, candidates.size() - candidates.size() / 3);
        int index = from + ThreadLocalRandom.current().nextInt(Math.max(1, to - from));
        String sentence = candidates.get(Math.min(index, candidates.size() - 1));
        return sentence.length() > 60 ? sentence.substring(0, 60) : sentence;
    }

    /** 计算 query 向量与分块向量的余弦，向量缺失/维度不符返回 -1 */
    private double cosine(float[] queryVector, KnowledgeChunkEntity chunk) {
        try {
            float[] chunkVector = EmbeddingService.bytesToFloats(chunk.getEmbedding());
            if (chunkVector.length != queryVector.length) {
                return -1;
            }
            return EmbeddingService.cosineSimilarity(queryVector, chunkVector);
        } catch (Exception e) {
            log.warn("分块 {} 向量解析失败: {}", chunk.getId(), e.getMessage());
            return -1;
        }
    }

    private Map<String, Object> summarize(List<Double> scores) {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("count", scores.size());
        map.put("p50", percentile(scores, 50));
        map.put("p90", percentile(scores, 90));
        map.put("max", scores.isEmpty() ? null : round(Collections.max(scores)));
        return map;
    }

    private Double percentile(List<Double> scores, int p) {
        if (scores.isEmpty()) {
            return null;
        }
        List<Double> sorted = new ArrayList<>(scores);
        Collections.sort(sorted);
        int index = (int) Math.ceil(p / 100.0 * sorted.size()) - 1;
        return round(sorted.get(Math.max(0, Math.min(index, sorted.size() - 1))));
    }

    private Double round(double value) {
        return Math.round(value * 100000) / 100000.0;
    }

    // ==================== 辅助方法 ====================

    /**
     * 事务提交后执行磁盘清理类动作；没有事务上下文（单测直接调用）时立即执行
     */
    private void afterCommit(Runnable action) {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    action.run();
                }
            });
        } else {
            action.run();
        }
    }

    private String getFileType(String fileName) {
        if (fileName == null || !fileName.contains(".")) {
            return FileTypes.TXT;
        }
        return fileName.substring(fileName.lastIndexOf('.') + 1).toLowerCase();
    }
}
