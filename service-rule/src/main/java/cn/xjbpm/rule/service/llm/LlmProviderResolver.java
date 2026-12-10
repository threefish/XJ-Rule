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

package cn.xjbpm.rule.service.llm;

import cn.xjbpm.rule.properties.LlmProperties;
import cn.xjbpm.rule.repository.AiProviderModelRepository;
import cn.xjbpm.rule.repository.entity.AiProviderEntity;
import cn.xjbpm.rule.service.AiModelService;
import cn.xjbpm.rule.service.AiProviderService;
import cn.xjbpm.rule.vo.AiProviderVO;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.List;

/**
 * 模型 → 提供方解析与输出上限夹取。
 * <p>
 * 聊天主流程与内部生成类调用共用同一套白名单/启用状态策略，避免各处分叉。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class LlmProviderResolver {

    private final AiProviderService aiProviderService;
    private final AiModelService aiModelService;
    private final AiProviderModelRepository aiProviderModelRepository;
    private final LlmProperties llmProperties;

    /**
     * 输出上限夹取：请求值优先，缺省用服务端默认；配置了硬上限时再与硬上限取小。
     * 全部为 0/空时返回 null，交给提供方默认。
     */
    public Integer resolveEffectiveMaxTokens(Integer requested) {
        int cap = llmProperties.getMaxTokensCap() == null ? 0 : llmProperties.getMaxTokensCap();
        int fallback = llmProperties.getDefaultMaxTokens() == null ? 0 : llmProperties.getDefaultMaxTokens();
        Integer value = requested != null && requested > 0 ? requested : (fallback > 0 ? fallback : null);
        if (value == null) {
            return null;
        }
        return cap > 0 ? Math.min(value, cap) : value;
    }

    /**
     * 模型是否在 {@code service.llm.allowed-models} 白名单内。
     * 支持 {@code model} 或 {@code providerId/model}，空列表表示不限制。
     */
    public boolean isModelAllowed(AiProviderEntity provider, String model) {
        List<String> allowed = llmProperties.getAllowedModels();
        if (allowed == null || allowed.isEmpty()) {
            return true;
        }
        for (String rule : allowed) {
            if (rule == null || rule.isBlank()) {
                continue;
            }
            String trimmed = rule.trim();
            if (trimmed.equalsIgnoreCase(model)) {
                return true;
            }
            int slash = trimmed.indexOf('/');
            if (slash > 0) {
                String providerPart = trimmed.substring(0, slash).trim();
                String modelPart = trimmed.substring(slash + 1).trim();
                if (providerPart.equals(String.valueOf(provider.getId())) && modelPart.equalsIgnoreCase(model)) {
                    return true;
                }
            }
        }
        return false;
    }

    /**
     * 解析模型对应的启用提供方；未找到或不允许时返回 null。
     */
    public AiProviderEntity resolveProvider(String model, Long providerId) {
        log.debug("解析 AI 提供方: model={}, providerId={}", model, providerId);
        if (providerId != null) {
            AiProviderEntity provider = aiProviderService.listEnabled().stream()
                    .filter(p -> p.getId().equals(providerId))
                    .findFirst()
                    .orElse(null);
            if (provider == null) {
                return null;
            }
            if (!isModelAllowed(provider, model)) {
                log.warn("模型 {} 不在允许列表内（providerId={}）", model, providerId);
                return null;
            }
            boolean enabled = aiProviderModelRepository.findByProviderIdAndModelId(providerId, model)
                    .map(entity -> Boolean.TRUE.equals(entity.getEnabled()))
                    .orElse(false);
            if (!enabled) {
                log.warn("模型 {} 未在提供方 {} 下启用或不存在", model, providerId);
                return null;
            }
            log.debug("通过 providerId 找到提供方: {}", provider.getName());
            return provider;
        }
        for (AiProviderEntity provider : aiProviderService.listEnabled()) {
            try {
                List<AiProviderVO.ModelInfo> models = aiModelService.fetchModels(provider.getId());
                if (models.stream().anyMatch(m -> m.getId().equals(model))) {
                    if (!isModelAllowed(provider, model)) {
                        log.warn("模型 {} 不在允许列表内，跳过提供方 {}", model, provider.getName());
                        continue;
                    }
                    // 本地已登记但被停用的模型不参与路由；未登记的上游模型保持兼容
                    boolean disabledLocally = aiProviderModelRepository.findByProviderIdAndModelId(provider.getId(), model)
                            .map(entity -> !Boolean.TRUE.equals(entity.getEnabled()))
                            .orElse(false);
                    if (disabledLocally) {
                        log.warn("模型 {} 在提供方 {} 下已停用，跳过", model, provider.getName());
                        continue;
                    }
                    log.debug("通过模型名在提供方 {} 中找到匹配", provider.getName());
                    return provider;
                }
            } catch (Exception e) {
                log.warn("获取提供方 {} 模型列表失败", provider.getName(), e);
            }
        }
        log.warn("未找到支持模型 {} 的 AI 提供方", model);
        return null;
    }
}
