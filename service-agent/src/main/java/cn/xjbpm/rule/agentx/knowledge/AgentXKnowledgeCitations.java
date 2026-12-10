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
package cn.xjbpm.rule.agentx.knowledge;

import com.fasterxml.jackson.databind.JsonNode;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 单轮知识库引用注册器。
 * <p>
 * 同一文档的多个命中片段归并为一条引用，编号在轮次内稳定：模型在正文里写的
 * {@code [n]} 与前端的引用列表必须指向同一份文档。父代理和子代理共用同一实例，
 * 因此多次检索不会重新从 1 开始编号。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
public final class AgentXKnowledgeCitations {

    private static final int MAX_DOCUMENTS = 20;
    private static final int MAX_SNIPPETS_PER_DOCUMENT = 8;

    private final Map<Long, Map<String, Object>> byDocument = new LinkedHashMap<>();
    private int nextIndex = 1;

    /**
     * 把 search_knowledge 的 results 按文档聚合，返回可直接交给模型阅读的 documents 数组。
     * 片段按原检索顺序（相似度降序）保留，前 8 条进入上下文。
     */
    public synchronized List<Map<String, Object>> register(JsonNode results) {
        if (results == null || !results.isArray()) {
            return List.of();
        }
        for (JsonNode node : results) {
            long documentId = node.path("documentId").asLong(0L);
            long chunkId = node.path("chunkId").asLong(0L);
            String content = node.path("content").asText("");
            if (documentId <= 0 || chunkId <= 0 || content.isBlank()) {
                continue;
            }
            Map<String, Object> document = byDocument.get(documentId);
            if (document == null) {
                if (byDocument.size() >= MAX_DOCUMENTS) {
                    continue;
                }
                document = newDocument(node);
                byDocument.put(documentId, document);
            }
            addSnippet(document, node, chunkId, content);
        }
        List<Map<String, Object>> snapshot = new ArrayList<>(byDocument.size());
        for (Map<String, Object> document : byDocument.values()) {
            snapshot.add(copy(document));
        }
        return snapshot;
    }

    private Map<String, Object> newDocument(JsonNode node) {
        Map<String, Object> document = new LinkedHashMap<>();
        document.put("citationIndex", nextIndex++);
        document.put("knowledgeBaseId", node.path("knowledgeBaseId").asLong(0L));
        document.put("knowledgeBaseName", node.path("knowledgeBaseName").asText(""));
        document.put("documentId", node.path("documentId").asLong(0L));
        document.put("documentName", node.path("documentName").asText(""));
        document.put("fileType", node.path("fileType").asText(""));
        document.put("fileSize", node.path("fileSize").asLong(0L));
        document.put("uploadedAt", node.path("uploadedAt").asText(""));
        document.put("updatedAt", node.path("updatedAt").asText(""));
        document.put("ageDays", node.path("ageDays").asLong(-1L));
        document.put("score", 0D);
        document.put("snippets", new ArrayList<Map<String, Object>>());
        return document;
    }

    @SuppressWarnings("unchecked")
    private void addSnippet(Map<String, Object> document, JsonNode node, long chunkId, String content) {
        List<Map<String, Object>> snippets = (List<Map<String, Object>>) document.get("snippets");
        for (Map<String, Object> snippet : snippets) {
            if (((Number) snippet.get("chunkId")).longValue() == chunkId) {
                return;
            }
        }
        double score = node.path("score").asDouble(0D);
        if (snippets.size() < MAX_SNIPPETS_PER_DOCUMENT) {
            Map<String, Object> snippet = new LinkedHashMap<>();
            snippet.put("chunkId", chunkId);
            snippet.put("content", content);
            snippet.put("score", score);
            snippets.add(snippet);
        }
        if (score > ((Number) document.get("score")).doubleValue()) {
            document.put("score", score);
        }
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> copy(Map<String, Object> document) {
        Map<String, Object> copy = new LinkedHashMap<>(document);
        List<Map<String, Object>> snippets = (List<Map<String, Object>>) document.get("snippets");
        List<Map<String, Object>> snippetCopies = new ArrayList<>(snippets.size());
        for (Map<String, Object> snippet : snippets) {
            snippetCopies.add(new LinkedHashMap<>(snippet));
        }
        copy.put("snippets", snippetCopies);
        return copy;
    }
}
