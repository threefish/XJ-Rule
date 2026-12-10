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

package cn.xjbpm.rule.api;

import cn.xjbpm.rule.constant.ConfigKeys;
import cn.xjbpm.rule.repository.KnowledgeBaseRepository;
import cn.xjbpm.rule.repository.KnowledgeDocumentRepository;
import cn.xjbpm.rule.repository.entity.KnowledgeBaseEntity;
import cn.xjbpm.rule.repository.entity.KnowledgeDocumentEntity;
import cn.xjbpm.rule.security.RequireRole;
import cn.xjbpm.rule.service.knowledge.EmbeddingService;
import cn.xjbpm.rule.service.knowledge.KnowledgeBaseService;
import cn.xjbpm.rule.service.knowledge.VectorSearchService;
import cn.xjbpm.rule.vo.KnowledgeBaseVO;
import cn.xjbpm.rule.vo.KnowledgeCalibrateVO;
import cn.xjbpm.rule.vo.KnowledgeDocumentVO;
import cn.xjbpm.rule.vo.common.PageVO;
import cn.xjbpm.rule.vo.common.ResultVO;
import cn.xjbpm.rule.constant.Messages;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * 知识库管理 API
 */
@Slf4j
@RequireRole(RequireRole.Role.ADMIN)
@RestController
@RequestMapping("/manage/ruleflow/knowledge-base")
@RequiredArgsConstructor
@ConditionalOnProperty(prefix = ConfigKeys.KNOWLEDGE_PREFIX, name = "enabled", havingValue = "true", matchIfMissing = true)
public class KnowledgeBaseApi {

    private final KnowledgeBaseService knowledgeBaseService;
    private final EmbeddingService embeddingService;
    private final KnowledgeBaseRepository knowledgeBaseRepository;
    private final KnowledgeDocumentRepository documentRepository;

    /**
     * 文档列表默认返回上限；管理端一次展示不了更多，且限制单次响应体大小
     */
    private static final String DEFAULT_DOCUMENT_LIST_LIMIT = "200";
    private static final int MAX_DOCUMENT_LIST_LIMIT = 1000;

    @GetMapping("/embedding-status")
    public ResultVO<Map<String, Object>> embeddingStatus() {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("status", embeddingService.getStatus().name());
        result.put("modelName", embeddingService.getModelName());
        if (embeddingService.getStatus() == EmbeddingService.InitStatus.FAILED) {
            result.put("errorMessage", embeddingService.getErrorMessage());
        }
        return ResultVO.success(result);
    }

    @PostMapping("/embedding-retry")
    public ResultVO<String> embeddingRetry() {
        if (embeddingService.getStatus() == EmbeddingService.InitStatus.INITIALIZING) {
            return ResultVO.fail("模型正在初始化中，请稍候");
        }
        embeddingService.initAsync();
        return ResultVO.success("已重新触发初始化");
    }

    @PostMapping("/page")
    public ResultVO<PageVO<KnowledgeBaseVO.Detail>> page(Pageable pageable) {
        Page<KnowledgeBaseEntity> page = knowledgeBaseService.findPage(pageable);
        List<KnowledgeBaseVO.Detail> content = page.getContent().stream()
                .map(KnowledgeBaseVO.Detail::fromEntity)
                .toList();
        return ResultVO.success(PageVO.of(page, content));
    }

    @GetMapping("/list")
    public ResultVO<List<KnowledgeBaseVO.Detail>> list() {
        List<KnowledgeBaseVO.Detail> content = knowledgeBaseService.findAll().stream()
                .map(KnowledgeBaseVO.Detail::fromEntity)
                .toList();
        return ResultVO.success(content);
    }

    @GetMapping("/detail/{id}")
    public ResultVO<KnowledgeBaseVO.Detail> detail(@PathVariable Long id) {
        return ResultVO.success(KnowledgeBaseVO.Detail.fromEntity(knowledgeBaseService.findById(id)));
    }

    @PostMapping("/save")
    public ResultVO<Long> save(@RequestBody KnowledgeBaseEntity entity) {
        KnowledgeBaseEntity saved = knowledgeBaseService.save(entity);
        return ResultVO.success(saved.getId());
    }

    @PostMapping("/status")
    public ResultVO<String> updateStatus(@RequestBody Map<String, Object> body) {
        Object idValue = body.get("id");
        Object enabledValue = body.get("enabled");
        Long id = idValue instanceof Number num ? num.longValue() : null;
        if (id == null || !(enabledValue instanceof Boolean enabled)) {
            return ResultVO.fail("参数不完整：需要 id 与 enabled");
        }
        knowledgeBaseService.updateStatus(id, enabled);
        return ResultVO.success(enabled ? "知识库已启用" : "知识库已禁用");
    }

    @PostMapping("/delete")
    public ResultVO<String> delete(@RequestBody Map<String, Long> body) {
        knowledgeBaseService.delete(body.get("id"));
        return ResultVO.success(Messages.OK);
    }

    // ==================== 文档管理 ====================

    @GetMapping("/document/list/{knowledgeBaseId}")
    public ResultVO<List<KnowledgeDocumentVO.Detail>> documentList(
            @PathVariable Long knowledgeBaseId,
            @RequestParam(defaultValue = DEFAULT_DOCUMENT_LIST_LIMIT) int limit) {
        int capped = Math.min(Math.max(limit, 1), MAX_DOCUMENT_LIST_LIMIT);
        List<KnowledgeDocumentEntity> documents = knowledgeBaseService.findDocuments(knowledgeBaseId);
        if (documents.size() > capped) {
            log.warn("知识库 {} 文档列表超过上限 {}，仅返回前 {} 条（共 {} 条）",
                    knowledgeBaseId, capped, capped, documents.size());
            documents = documents.subList(0, capped);
        }
        List<KnowledgeDocumentVO.Detail> content = documents.stream()
                .map(KnowledgeDocumentVO.Detail::fromEntity)
                .toList();
        return ResultVO.success(content);
    }

    @PostMapping("/document/upload")
    public ResultVO<KnowledgeDocumentVO.Detail> uploadDocument(
            @RequestParam("knowledgeBaseId") Long knowledgeBaseId,
            @RequestParam("file") MultipartFile file) {
        try {
            KnowledgeBaseService.UploadResult result = knowledgeBaseService.uploadDocument(knowledgeBaseId, file);
            return ResultVO.success(KnowledgeDocumentVO.Detail.fromEntity(
                    result.document(), result.duplicate()));
        } catch (Exception e) {
            log.error("文档上传失败", e);
            return ResultVO.fail("文档上传失败: " + e.getMessage());
        }
    }

    @PostMapping("/document/retry")
    public ResultVO<String> retryDocument(@RequestBody Map<String, Long> body) {
        try {
            knowledgeBaseService.retryDocument(body.get("id"));
            return ResultVO.success("已重新加入处理队列");
        } catch (Exception e) {
            log.error("文档重试失败", e);
            return ResultVO.fail("文档重试失败: " + e.getMessage());
        }
    }

    @PostMapping("/document/delete")
    public ResultVO<String> deleteDocument(@RequestBody Map<String, Long> body) {
        knowledgeBaseService.deleteDocument(body.get("id"));
        return ResultVO.success(Messages.OK);
    }

    // ==================== 搜索测试 ====================

    @PostMapping("/search")
    public ResultVO<List<Map<String, Object>>> search(@RequestBody Map<String, Object> body) {
        Object rawQuery = body.get("query");
        String query = rawQuery instanceof String str ? str : null;
        if (query == null || query.isBlank()) {
            log.warn("知识库检索测试缺少 query 参数，返回空结果（请求体字段名是 query）");
            return ResultVO.success(List.of());
        }
        Integer topK = body.get("topK") instanceof Number num ? num.intValue() : null;

        @SuppressWarnings("unchecked")
        List<Long> knowledgeBaseIds = body.containsKey("knowledgeBaseIds")
                ? ((List<Object>) body.get("knowledgeBaseIds")).stream()
                        .map(o -> o instanceof Number ? ((Number) o).longValue() : Long.parseLong(o.toString()))
                        .collect(Collectors.toList())
                : null;

        VectorSearchService.SearchOutcome outcome = knowledgeBaseService.search(knowledgeBaseIds, query, topK);
        List<VectorSearchService.SearchResult> results = outcome.results();
        log.info("知识库检索测试: query='{}', 返回 {} 条, 全库最高分 {}, reason={}",
                query, results.size(), outcome.bestScore(), outcome.reason());

        Set<Long> kbIds = results.stream().map(VectorSearchService.SearchResult::knowledgeBaseId).collect(Collectors.toSet());
        Set<Long> docIds = results.stream().map(VectorSearchService.SearchResult::documentId).collect(Collectors.toSet());

        Map<Long, String> kbNameMap = knowledgeBaseRepository.findAllById(kbIds).stream()
                .collect(Collectors.toMap(KnowledgeBaseEntity::getId, KnowledgeBaseEntity::getName));
        Map<Long, String> docNameMap = documentRepository.findAllById(docIds).stream()
                .collect(Collectors.toMap(KnowledgeDocumentEntity::getId, KnowledgeDocumentEntity::getFileName));

        List<Map<String, Object>> items = results.stream()
                .map(r -> {
                    Map<String, Object> item = new LinkedHashMap<>();
                    item.put("chunkId", r.chunkId());
                    item.put("knowledgeBaseId", r.knowledgeBaseId());
                    item.put("knowledgeBaseName", kbNameMap.getOrDefault(r.knowledgeBaseId(), ""));
                    item.put("documentId", r.documentId());
                    item.put("documentName", docNameMap.getOrDefault(r.documentId(), ""));
                    item.put("content", r.content());
                    item.put("score", r.score());
                    return item;
                })
                .collect(Collectors.toList());

        return ResultVO.success(items);
    }

    /**
     * 阈值标定：输出正样本 / 难负样本 / 易负样本三档余弦分布，供管理端回填
     * rule.knowledge.search.min-vector-score。响应形状只增不改。
     */
    @PostMapping("/calibrate")
    public ResultVO<Map<String, Object>> calibrate(@RequestBody KnowledgeCalibrateVO.Request request) {
        return ResultVO.success(knowledgeBaseService.calibrate(request));
    }
}
