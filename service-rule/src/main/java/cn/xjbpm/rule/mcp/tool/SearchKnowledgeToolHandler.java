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

package cn.xjbpm.rule.mcp.tool;

import cn.xjbpm.rule.constant.SearchReasons;
import cn.xjbpm.rule.constant.ToolNames;
import cn.xjbpm.rule.constant.TimeFormats;
import cn.xjbpm.rule.mcp.converter.McpResponseConverter;
import cn.xjbpm.rule.mcp.config.McpAuthorizer;
import cn.xjbpm.rule.properties.KnowledgeProperties;
import cn.xjbpm.rule.repository.entity.KnowledgeBaseEntity;
import cn.xjbpm.rule.service.knowledge.KnowledgeBaseService;
import cn.xjbpm.rule.service.knowledge.VectorSearchService;
import io.modelcontextprotocol.server.McpSyncServerExchange;
import io.modelcontextprotocol.spec.McpSchema;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.*;
import java.util.stream.Collectors;

/**
 * 知识库搜索 Tool 处理器
 */
@Slf4j
@RequiredArgsConstructor
public class SearchKnowledgeToolHandler {

    private final KnowledgeBaseService knowledgeBaseService;
    private final KnowledgeProperties knowledgeProperties;
    private final McpAuthorizer mcpAuthorizer;

    /**
     * 搜索知识库。结果必须是机器可读的对称契约：命中与未命中都带 matched / threshold，
     * 否则模型只在查不到时收到约束，弱相关内容仍会被当成依据。
     */
    public McpSchema.CallToolResult searchKnowledge(McpSyncServerExchange exchange, Map<String, Object> args) {
        try {
            mcpAuthorizer.requireFullAccess(exchange, ToolNames.SEARCH_KNOWLEDGE);
            String query = McpResponseConverter.getStringParam(args, "query");
            if (query == null || query.isBlank()) {
                return McpResponseConverter.success(Map.of(
                        "matched", false,
                        "reason", "invalid_query",
                        "instruction", "检索词为空，本次未执行知识库检索。请明确告知用户当前无法查证知识库，不得基于推测作答。"));
            }

            int topK = McpResponseConverter.getIntParam(args, "topK", 5);
            Double requestedMin = parseDouble(args.get("minScore"));
            double scoreFloor = knowledgeProperties.getSearch().getScoreFloor();
            double threshold = requestedMin != null
                    ? Math.max(requestedMin, scoreFloor)
                    : knowledgeProperties.getSearch().getMinVectorScore();

            // 解析知识库 ID 列表（可选）
            List<Long> knowledgeBaseIds = null;
            Object kbIdsObj = args.get("knowledgeBaseIds");
            if (kbIdsObj instanceof List<?> list) {
                knowledgeBaseIds = list.stream()
                        .filter(Objects::nonNull)
                        .map(item -> {
                            if (item instanceof Number num) return num.longValue();
                            try { return Long.parseLong(item.toString()); } catch (Exception e) { return null; }
                        })
                        .filter(Objects::nonNull)
                        .collect(Collectors.toList());
            }

            log.info("知识库搜索: query='{}', topK={}, threshold={}, knowledgeBaseIds={}",
                    query, topK, threshold, knowledgeBaseIds);

            VectorSearchService.SearchOutcome outcome =
                    knowledgeBaseService.search(knowledgeBaseIds, query, topK, threshold);

            if (!SearchReasons.OK.equals(outcome.reason())) {
                return McpResponseConverter.success(buildNoMatch(outcome, query, threshold));
            }

            List<Map<String, Object>> items = knowledgeBaseService.describeResults(outcome.results()).stream()
                    .map(r -> {
                        Map<String, Object> item = new LinkedHashMap<>();
                        item.put("chunkId", r.chunkId());
                        item.put("knowledgeBaseId", r.knowledgeBaseId());
                        item.put("knowledgeBaseName", r.knowledgeBaseName());
                        item.put("documentId", r.documentId());
                        item.put("documentName", r.documentName());
                        item.put("fileType", r.fileType());
                        item.put("fileSize", r.fileSize());
                        item.put("uploadedAt", formatTime(r.createTime()));
                        item.put("updatedAt", formatTime(r.updateTime()));
                        item.put("ageDays", ageDays(r.updateTime() != null ? r.updateTime() : r.createTime()));
                        item.put("content", r.content());
                        item.put("score", Math.round(r.score() * 1000.0) / 1000.0);
                        return item;
                    })
                    .collect(Collectors.toList());

            Map<String, Object> matched = new LinkedHashMap<>();
            matched.put("matched", true);
            matched.put("threshold", threshold);
            matched.put("bestScore", round(outcome.bestScore()));
            matched.put("query", query);
            matched.put("resultCount", items.size());
            matched.put("results", items);
            return McpResponseConverter.success(matched);

        } catch (Exception e) {
            return McpResponseConverter.error(e);
        }
    }

    /** 未命中的三种情形各自给不同指令，其中 model_not_ready 不能归因于用户的问题 */
    private Map<String, Object> buildNoMatch(VectorSearchService.SearchOutcome outcome, String query, double threshold) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("matched", false);
        body.put("query", query);
        body.put("threshold", threshold);
        switch (outcome.reason()) {
            case "model_not_ready" -> {
                body.put("reason", "model_not_ready");
                body.put("bestScore", -1);
                body.put("instruction", "本地 Embedding 模型尚未就绪，知识库检索暂不可用。"
                        + "请明确告知用户当前无法查证知识库，不得基于推测作答，也不要归因于用户的问题。");
            }
            case SearchReasons.KB_EMPTY -> {
                body.put("reason", SearchReasons.KB_EMPTY);
                body.put("bestScore", -1);
                body.put("instruction", "没有可检索的知识库内容，请明确告知用户未找到依据。");
            }
            default -> {
                body.put("reason", SearchReasons.NO_MATCH);
                body.put("bestScore", round(outcome.bestScore()));
                body.put("instruction", "知识库中无达标内容，请明确告知用户未找到依据，不得基于推测作答。");
            }
        }
        body.put("results", List.of());
        return body;
    }

    private double round(double value) {
        return Math.round(value * 1000.0) / 1000.0;
    }

    /** 时间缺省时给空串，避免模型把 null 当成有效日期 */
    private String formatTime(LocalDateTime time) {
        return time == null ? "" : TimeFormats.DATE_TIME_FORMATTER.format(time);
    }

    /** 距今多少天，用于让模型判断内容是否老旧；无时间返回 -1 */
    private long ageDays(LocalDateTime time) {
        if (time == null) {
            return -1L;
        }
        return Math.max(0L, ChronoUnit.DAYS.between(time, LocalDateTime.now()));
    }

    /** 解析可选的 minScore，非数字或越界返回 null 由调用方回落配置值 */
    private Double parseDouble(Object value) {
        if (value instanceof Number num) {
            return num.doubleValue();
        }
        if (value instanceof String str && !str.isBlank()) {
            try {
                return Double.parseDouble(str.trim());
            } catch (NumberFormatException e) {
                log.warn("minScore 参数无法解析，忽略该值: {}", str);
            }
        }
        return null;
    }

    /**
     * 列出所有知识库（供 Agent 了解有哪些知识库可用）
     */
    public McpSchema.CallToolResult listKnowledgeBases(McpSyncServerExchange exchange, Map<String, Object> args) {
        try {
            mcpAuthorizer.requireFullAccess(exchange, ToolNames.LIST_KNOWLEDGE_BASES);
            // 只列出启用中的知识库，禁用库不暴露给模型
            List<KnowledgeBaseEntity> active = knowledgeBaseService.findAllActive();
            List<Map<String, Object>> items = active.stream()
                    .map(kb -> {
                        Map<String, Object> item = new LinkedHashMap<>();
                        item.put("id", kb.getId());
                        item.put("name", kb.getName());
                        item.put("description", kb.getDescription() != null ? kb.getDescription() : "");
                        item.put("documentCount", kb.getDocumentCount());
                        item.put("chunkCount", kb.getChunkCount());
                        return item;
                    })
                    .collect(Collectors.toList());

            return McpResponseConverter.success(Map.of(
                    "total", items.size(),
                    "items", items
            ));
        } catch (Exception e) {
            return McpResponseConverter.error(e);
        }
    }
}
