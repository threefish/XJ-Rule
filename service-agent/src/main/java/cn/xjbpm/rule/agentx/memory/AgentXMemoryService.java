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
package cn.xjbpm.rule.agentx.memory;

import cn.xjbpm.rule.agentx.AgentXException;
import cn.xjbpm.rule.agentx.config.AgentXProperties;
import cn.xjbpm.rule.constant.Messages;
import cn.xjbpm.rule.repository.AgentXMemoryRepository;
import cn.xjbpm.rule.repository.entity.AgentXMemoryEntity;
import cn.xjbpm.rule.service.knowledge.EmbeddingService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/**
 * 智能助手 记忆服务。
 * <p>
 * 检索沿用平台的本地 ONNX 向量 + 关键词双路倒数排名融合；作用域规则是硬约束：
 * 个人记忆只能读写自己的，全局记忆所有登录用户可读、仅管理员可写。
 * 向量推理放在事务外，避免持有数据库连接做 CPU 密集计算。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class AgentXMemoryService {

    public static final String SCOPE_GLOBAL = AgentXMemoryEntity.SCOPE_GLOBAL;
    public static final String SCOPE_PERSONAL = AgentXMemoryEntity.SCOPE_PERSONAL;
    public static final String SCOPE_ALL = "ALL";

    /** 倒数排名融合的常数，取检索领域通用值 */
    private static final int RRF_K = 60;
    private static final int MAX_KEY_LENGTH = 100;
    private static final int MAX_CONTENT_LENGTH = 1000;
    private static final int MAX_CATEGORY_LENGTH = 32;

    private final AgentXMemoryRepository memoryRepository;
    private final EmbeddingService embeddingService;
    private final TransactionTemplate transactionTemplate;
    private final AgentXProperties properties;

    /** 列表：personal 只返回本人，global 返回全部，all 拼接（个人在前）。 */
    public List<AgentXMemoryEntity> list(String userId, String rawScope, String rawKeyword, int limit) {
        String scope = normalizeScope(rawScope, SCOPE_ALL);
        String keyword = rawKeyword == null ? "" : rawKeyword.trim();
        int cap = clampLimit(limit, 20, 50);
        List<AgentXMemoryEntity> result = new ArrayList<>();
        if (SCOPE_PERSONAL.equals(scope) || SCOPE_ALL.equals(scope)) {
            String owner = requireUser(userId);
            result.addAll(keyword.isEmpty()
                    ? memoryRepository.findByScopeAndOwnerIdOrderByUpdateTimeDesc(SCOPE_PERSONAL, owner)
                    : memoryRepository.searchByOwner(SCOPE_PERSONAL, owner, keyword));
        }
        if (SCOPE_GLOBAL.equals(scope) || SCOPE_ALL.equals(scope)) {
            result.addAll(keyword.isEmpty()
                    ? memoryRepository.findByScopeOrderByUpdateTimeDesc(SCOPE_GLOBAL)
                    : memoryRepository.searchByScope(SCOPE_GLOBAL, keyword));
        }
        return result.size() > cap ? new ArrayList<>(result.subList(0, cap)) : result;
    }

    /** 检索：向量与关键词双路融合，命中后累加访问次数。 */
    public List<AgentXMemoryEntity> search(String userId, String query, String rawScope, int topK) {
        String keyword = query == null ? "" : query.trim();
        if (keyword.isEmpty()) {
            return List.of();
        }
        String scope = normalizeScope(rawScope, SCOPE_ALL);
        String owner = SCOPE_PERSONAL.equals(scope) || SCOPE_ALL.equals(scope) ? requireUser(userId) : null;
        List<AgentXMemoryEntity> hits = searchInternal(keyword, scope, owner, embeddingService.tryEmbed(keyword));
        List<AgentXMemoryEntity> results = hits.size() > topK ? new ArrayList<>(hits.subList(0, topK)) : hits;
        touch(results);
        return results;
    }

    /**
     * 注入选择：个人记忆优先、全局补充，个人同 key 覆盖全局，总长度受预算约束。
     * 返回顺序即注入顺序。
     */
    public List<AgentXMemoryEntity> forInjection(String userId, String query, int topK, int budgetChars) {
        String keyword = query == null ? "" : query.trim();
        if (keyword.isEmpty() || topK <= 0) {
            return List.of();
        }
        String owner = requireUser(userId);
        float[] vector = embeddingService.tryEmbed(keyword);
        List<AgentXMemoryEntity> personal = searchInternal(keyword, SCOPE_PERSONAL, owner, vector);
        List<AgentXMemoryEntity> global = searchInternal(keyword, SCOPE_GLOBAL, null, vector);

        Map<Long, AgentXMemoryEntity> selected = new LinkedHashMap<>();
        int used = 0;
        for (List<AgentXMemoryEntity> layer : List.of(personal, global)) {
            for (AgentXMemoryEntity memory : layer) {
                if (selected.size() >= topK) {
                    break;
                }
                boolean shadowed = selected.values().stream()
                        .anyMatch(picked -> Objects.equals(picked.getKey(), memory.getKey()));
                if (shadowed) {
                    continue;
                }
                int cost = memory.getKey().length() + memory.getContent().length() + 12;
                if (!selected.isEmpty() && used + cost > budgetChars) {
                    continue;
                }
                selected.put(memory.getId(), memory);
                used += cost;
            }
        }
        List<AgentXMemoryEntity> results = new ArrayList<>(selected.values());
        touch(results);
        log.info("AgentX 记忆注入选择: userId={}, 个人命中 {} 条, 全局命中 {} 条, 注入 {} 条, 预算占用 {} 字",
                owner, personal.size(), global.size(), results.size(), used);
        return results;
    }

    /** 保存：同作用域同 key 覆盖更新；全局写入需要管理员。 */
    public AgentXMemoryEntity save(String userId, boolean admin, String rawScope, String rawKey,
                                   String rawContent, String rawCategory, String rawImportance) {
        String scope = normalizeScope(rawScope, SCOPE_PERSONAL);
        requireWritable(scope, admin);
        String ownerId = SCOPE_PERSONAL.equals(scope) ? requireUser(userId) : null;
        String key = requireKey(rawKey);
        String content = requireContent(rawContent);
        String category = normalizeCategory(rawCategory);
        String importance = normalizeImportance(rawImportance);

        // 推理在事务外：事务内跑 ONNX 等于持有数据库连接做 CPU 密集计算
        byte[] embedding = null;
        Integer embeddingDim = null;
        float[] vector = embeddingService.tryEmbed(key + "\n" + content);
        if (vector != null) {
            embedding = EmbeddingService.floatsToBytes(vector);
            embeddingDim = vector.length;
        }
        byte[] finalEmbedding = embedding;
        Integer finalDim = embeddingDim;
        return transactionTemplate.execute(status ->
                persist(scope, ownerId, key, content, category, importance, finalEmbedding, finalDim));
    }

    /** 删除：个人记忆只能删自己的，全局记忆需要管理员。 */
    public void delete(String userId, boolean admin, Long id) {
        if (id == null) {
            throw new IllegalArgumentException("id 不能为空");
        }
        AgentXMemoryEntity entity = memoryRepository.findById(id)
                .orElseThrow(() -> new IllegalArgumentException("记忆不存在: " + id));
        if (SCOPE_GLOBAL.equals(entity.getScope())) {
            if (!admin) {
                throw new AgentXException(AgentXException.CODE_FORBIDDEN, "全局记忆仅管理员可删除");
            }
        } else if (!Objects.equals(entity.getOwnerId(), requireUser(userId))) {
            throw new AgentXException(AgentXException.CODE_FORBIDDEN, "无权删除他人的个人记忆");
        }
        memoryRepository.delete(entity);
        log.info("AgentX 记忆删除: id={}, scope={}, owner={}", id, entity.getScope(), entity.getOwnerId());
    }

    private AgentXMemoryEntity persist(String scope, String ownerId, String key, String content,
                                       String category, String importance, byte[] embedding, Integer embeddingDim) {
        Optional<AgentXMemoryEntity> existing = SCOPE_PERSONAL.equals(scope)
                ? memoryRepository.findByScopeAndOwnerIdAndKey(scope, ownerId, key)
                : memoryRepository.findFirstByScopeAndKeyOrderByUpdateTimeDesc(scope, key);
        LocalDateTime now = LocalDateTime.now();
        if (existing.isPresent()) {
            AgentXMemoryEntity entity = existing.get();
            entity.setKey(key);
            entity.setContent(content);
            entity.setCategory(category);
            entity.setImportance(importance);
            entity.setEmbedding(embedding);
            entity.setEmbeddingDim(embeddingDim);
            entity.setUpdateTime(now);
            memoryRepository.save(entity);
            log.info("AgentX 记忆更新: scope={}, owner={}, key={}, id={}", scope, ownerId, key, entity.getId());
            return entity;
        }

        if (SCOPE_PERSONAL.equals(scope)) {
            evictIfFull(scope, ownerId);
        }

        AgentXMemoryEntity entity = new AgentXMemoryEntity();
        entity.setScope(scope);
        entity.setOwnerId(ownerId);
        entity.setKey(key);
        entity.setContent(content);
        entity.setCategory(category);
        entity.setImportance(importance);
        entity.setEmbedding(embedding);
        entity.setEmbeddingDim(embeddingDim);
        entity.setAccessCount(0);
        entity.setCreateTime(now);
        entity.setUpdateTime(now);
        memoryRepository.save(entity);
        log.info("AgentX 记忆新增: scope={}, owner={}, key={}, id={}, importance={}, 向量={}",
                scope, ownerId, key, entity.getId(), importance, embedding != null ? "已编码" : "空(降级)");
        return entity;
    }

    private void evictIfFull(String scope, String ownerId) {
        int max = properties.getMemoryMaxPerUser();
        if (max <= 0 || memoryRepository.countByScopeAndOwnerId(scope, ownerId) < max) {
            return;
        }
        memoryRepository.findFirstByScopeAndOwnerIdAndImportanceNotOrderByAccessCountAscUpdateTimeAsc(
                        scope, ownerId, "high")
                .ifPresent(victim -> {
                    memoryRepository.delete(victim);
                    log.info("AgentX 记忆淘汰: scope={}, owner={}, id={}, key={}",
                            scope, ownerId, victim.getId(), victim.getKey());
                });
    }

    private List<AgentXMemoryEntity> searchInternal(String keyword, String scope, String ownerId, float[] queryVector) {
        List<AgentXMemoryEntity> keywordHits = keywordHits(keyword, scope, ownerId);
        List<AgentXMemoryEntity> semanticHits = List.of();
        if (queryVector != null) {
            semanticHits = rankByCosine(pool(scope, ownerId), queryVector);
        }
        return semanticHits.isEmpty() ? keywordHits : rrfFuse(List.of(semanticHits, keywordHits));
    }

    private List<AgentXMemoryEntity> keywordHits(String keyword, String scope, String ownerId) {
        List<AgentXMemoryEntity> hits = new ArrayList<>();
        if (SCOPE_PERSONAL.equals(scope) || SCOPE_ALL.equals(scope)) {
            hits.addAll(memoryRepository.searchByOwner(SCOPE_PERSONAL, ownerId, keyword));
        }
        if (SCOPE_GLOBAL.equals(scope) || SCOPE_ALL.equals(scope)) {
            hits.addAll(memoryRepository.searchByScope(SCOPE_GLOBAL, keyword));
        }
        return hits;
    }

    private List<AgentXMemoryEntity> pool(String scope, String ownerId) {
        List<AgentXMemoryEntity> pool = new ArrayList<>();
        if (SCOPE_PERSONAL.equals(scope) || SCOPE_ALL.equals(scope)) {
            pool.addAll(memoryRepository.findByScopeAndOwnerId(SCOPE_PERSONAL, ownerId));
        }
        if (SCOPE_GLOBAL.equals(scope) || SCOPE_ALL.equals(scope)) {
            pool.addAll(memoryRepository.findByScope(SCOPE_GLOBAL));
        }
        return pool;
    }

    private List<AgentXMemoryEntity> rankByCosine(List<AgentXMemoryEntity> pool, float[] queryVector) {
        List<ScoredMemory> scored = new ArrayList<>();
        for (AgentXMemoryEntity memory : pool) {
            if (memory.getEmbedding() == null || memory.getEmbedding().length == 0) {
                continue;
            }
            try {
                float[] vector = EmbeddingService.bytesToFloats(memory.getEmbedding());
                if (vector.length != queryVector.length) {
                    continue;
                }
                scored.add(new ScoredMemory(memory, EmbeddingService.cosineSimilarity(queryVector, vector)));
            } catch (Exception e) {
                log.debug("AgentX 记忆向量解析失败，已跳过: id={}, reason={}", memory.getId(), e.getMessage());
            }
        }
        scored.sort(Comparator.comparingDouble(ScoredMemory::score).reversed());
        return scored.stream().map(ScoredMemory::memory).toList();
    }

    private List<AgentXMemoryEntity> rrfFuse(List<List<AgentXMemoryEntity>> lists) {
        Map<Long, Double> scores = new LinkedHashMap<>();
        Map<Long, AgentXMemoryEntity> byId = new LinkedHashMap<>();
        for (List<AgentXMemoryEntity> list : lists) {
            for (int i = 0; i < list.size(); i++) {
                AgentXMemoryEntity memory = list.get(i);
                byId.putIfAbsent(memory.getId(), memory);
                scores.merge(memory.getId(), 1.0 / (RRF_K + i + 1), Double::sum);
            }
        }
        return scores.entrySet().stream()
                .sorted(Map.Entry.<Long, Double>comparingByValue().reversed())
                .map(entry -> byId.get(entry.getKey()))
                .toList();
    }

    private void touch(List<AgentXMemoryEntity> memories) {
        if (memories.isEmpty()) {
            return;
        }
        List<Long> ids = memories.stream().map(AgentXMemoryEntity::getId).toList();
        transactionTemplate.executeWithoutResult(status -> memoryRepository.batchIncrementAccessCount(ids));
    }

    private void requireWritable(String scope, boolean admin) {
        if (SCOPE_GLOBAL.equals(scope) && !admin) {
            throw new AgentXException(AgentXException.CODE_FORBIDDEN, "全局记忆仅管理员可维护");
        }
    }

    private String requireUser(String userId) {
        if (userId == null || userId.isBlank()) {
            throw new AgentXException(AgentXException.CODE_FORBIDDEN, Messages.NOT_LOGGED_IN);
        }
        return userId;
    }

    private String requireKey(String rawKey) {
        if (rawKey == null || rawKey.isBlank()) {
            throw new IllegalArgumentException("key 不能为空");
        }
        String key = rawKey.trim();
        if (key.length() > MAX_KEY_LENGTH) {
            throw new IllegalArgumentException("key 长度不能超过 " + MAX_KEY_LENGTH);
        }
        return key;
    }

    private String requireContent(String rawContent) {
        if (rawContent == null || rawContent.isBlank()) {
            throw new IllegalArgumentException("content 不能为空");
        }
        String content = rawContent.trim();
        return content.length() > MAX_CONTENT_LENGTH ? content.substring(0, MAX_CONTENT_LENGTH) : content;
    }

    private String normalizeCategory(String rawCategory) {
        String category = rawCategory == null || rawCategory.isBlank() ? "general" : rawCategory.trim();
        return category.length() > MAX_CATEGORY_LENGTH ? category.substring(0, MAX_CATEGORY_LENGTH) : category;
    }

    private String normalizeImportance(String rawImportance) {
        if (rawImportance == null || rawImportance.isBlank()) {
            return "medium";
        }
        String importance = rawImportance.trim().toLowerCase(Locale.ROOT);
        return switch (importance) {
            case "high", "medium", "low" -> importance;
            default -> "medium";
        };
    }

    private String normalizeScope(String rawScope, String defaultValue) {
        if (rawScope == null || rawScope.isBlank()) {
            return defaultValue;
        }
        return switch (rawScope.trim().toLowerCase(Locale.ROOT)) {
            case "personal", "personal_memory" -> SCOPE_PERSONAL;
            case "global", "global_memory" -> SCOPE_GLOBAL;
            case "all" -> SCOPE_ALL;
            default -> throw new IllegalArgumentException("未知作用域: " + rawScope + "（可选 personal/global/all）");
        };
    }

    private int clampLimit(int limit, int defaultLimit, int maxLimit) {
        if (limit <= 0) {
            return defaultLimit;
        }
        return Math.min(limit, maxLimit);
    }

    private record ScoredMemory(AgentXMemoryEntity memory, double score) {
    }
}
