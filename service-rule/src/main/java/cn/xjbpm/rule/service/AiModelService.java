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

package cn.xjbpm.rule.service;

import cn.xjbpm.rule.common.utils.LogMaskUtils;
import cn.xjbpm.rule.repository.AiProviderModelRepository;
import cn.xjbpm.rule.repository.entity.AiProviderEntity;
import cn.xjbpm.rule.repository.entity.AiProviderModelEntity;
import cn.xjbpm.rule.security.EgressPolicy;
import cn.xjbpm.rule.vo.AiProviderVO;
import cn.xjbpm.rule.constant.HttpHeaders;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.AllArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * AI 模型服务，负责从提供商获取可用模型列表并缓存
 *
 * @author 黄川 huchuc@vip.qq.com
 */
@Slf4j
@Service
@AllArgsConstructor
public class AiModelService {

    private final AiProviderService aiProviderService;
    private final AiProviderModelRepository aiProviderModelRepository;
    private final ObjectMapper objectMapper;
    private final EgressPolicy egressPolicy;

    private final Map<Long, CacheEntry> modelCache = new ConcurrentHashMap<>();
    private static final Duration CACHE_TTL = Duration.ofMinutes(5);

    public List<AiProviderVO.ModelInfo> fetchModels(Long providerId) {
        AiProviderVO.Details details = aiProviderService.details(providerId);
        if (details == null) {
            return List.of();
        }
        return doFetchModels(details.getId(), details.getName(), details.getBaseUrl(), details.getApiKey());
    }

    public List<AiProviderVO.ModelInfo> fetchAllModels() {
        List<AiProviderEntity> providers = aiProviderService.listEnabled();
        List<AiProviderVO.ModelInfo> allModels = new ArrayList<>();
        for (AiProviderEntity provider : providers) {
            try {
                List<AiProviderModelEntity> enabledModels = aiProviderModelRepository.findByProviderIdAndEnabledTrueOrderByIdAsc(provider.getId());
                for (AiProviderModelEntity model : enabledModels) {
                    String displayAlias = resolveDisplayAlias(model);
                    boolean supportsVision = Boolean.TRUE.equals(model.getSupportsVision());
                    String capabilityDesc = model.getCapabilityDesc();
                    AiProviderVO.ModelInfo info = AiProviderVO.ModelInfo.of(
                            model.getModelId(), provider.getName(), provider.getId(), displayAlias, supportsVision, capabilityDesc);
                    info.setContextWindow(model.getContextWindow());
                    allModels.add(info);
                }
            } catch (Exception e) {
                log.warn("Failed to fetch models from provider '{}': {}", provider.getName(), e.getMessage());
            }
        }
        return allModels;
    }

    private String resolveDisplayAlias(AiProviderModelEntity model) {
        String alias = model.getAlias();
        if (alias != null && !alias.isBlank()) {
            return alias;
        }
        String modelId = model.getModelId();
        if ("auto".equalsIgnoreCase(modelId)) {
            return "自动";
        }
        return modelId;
    }

    private List<AiProviderVO.ModelInfo> getOrFetch(AiProviderEntity provider) {
        CacheEntry cached = modelCache.get(provider.getId());
        if (cached != null && !cached.isExpired()) {
            return cached.models;
        }
        List<AiProviderVO.ModelInfo> models = doFetchModels(
                provider.getId(), provider.getName(), provider.getBaseUrl(), provider.getApiKey()
        );
        modelCache.put(provider.getId(), new CacheEntry(models));
        return models;
    }

    private List<AiProviderVO.ModelInfo> doFetchModels(Long providerId, String providerName, String baseUrl, String apiKey) {
        egressPolicy.checkLlm(baseUrl);
        try {
            String base = baseUrl.replaceAll("/+$", "");
            String url = base.endsWith("/v1") ? base + "/models" : base + "/v1/models";
            HttpClient client = HttpClient.newBuilder()
                    .connectTimeout(Duration.ofSeconds(10))
                    .build();
            HttpRequest request = HttpRequest.newBuilder()
                    .uri(URI.create(url))
                    .header(HttpHeaders.AUTHORIZATION, HttpHeaders.BEARER_PREFIX + apiKey)
                    .timeout(Duration.ofSeconds(15))
                    .GET()
                    .build();
            HttpResponse<String> response = client.send(request, HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() != 200) {
                log.warn("Provider '{}' returned status {}: {}", providerName, response.statusCode(),
                        LogMaskUtils.maskAndAbbreviate(response.body(), 500));
                return List.of();
            }
            JsonNode root = objectMapper.readTree(response.body());
            JsonNode data = root.get("data");
            if (data == null || !data.isArray()) {
                return List.of();
            }
            List<AiProviderVO.ModelInfo> models = new ArrayList<>();
            for (JsonNode node : data) {
                String modelId = node.has("id") ? node.get("id").asText() : null;
                if (modelId != null && !modelId.isBlank()) {
                    models.add(AiProviderVO.ModelInfo.of(modelId, providerName, providerId));
                }
            }
            return models;
        } catch (Exception e) {
            log.error("Error fetching models from provider '{}': {}", providerName, e.getMessage(), e);
            return List.of();
        }
    }

    public void invalidateCache() {
        modelCache.clear();
    }

    public void invalidateCache(Long providerId) {
        modelCache.remove(providerId);
    }

    private static class CacheEntry {
        final List<AiProviderVO.ModelInfo> models;
        final long createdAt;

        CacheEntry(List<AiProviderVO.ModelInfo> models) {
            this.models = models;
            this.createdAt = System.currentTimeMillis();
        }

        boolean isExpired() {
            return System.currentTimeMillis() - createdAt > CACHE_TTL.toMillis();
        }
    }
}
