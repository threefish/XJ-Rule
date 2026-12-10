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
package cn.xjbpm.rule.agentx.kernel;

import cn.xjbpm.rule.agentx.AgentXException;
import cn.xjbpm.rule.repository.entity.AgentXSessionEntity;
import cn.xjbpm.rule.repository.entity.AiProviderEntity;
import cn.xjbpm.rule.service.AiProviderModelService;
import cn.xjbpm.rule.service.AiProviderService;
import cn.xjbpm.rule.service.llm.LlmProviderResolver;
import io.agentscope.core.model.Model;
import io.agentscope.extensions.model.openai.OpenAIChatModel;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

/**
 * 会话模型 → AgentScope Model。
 * <p>
 * 提供方解析沿用平台白名单与启用状态；测试可注入假模型替换本 Bean，验证事件桥与恢复链路
 * 而不触达真实 LLM。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class AgentXModelFactory {

    private final LlmProviderResolver llmProviderResolver;
    private final AiProviderModelService aiProviderModelService;
    private final AiProviderService aiProviderService;

    /** 用量账本需要的模型身份：提供方名称在解析后被丢弃，这里单独取一次。 */
    public record ModelIdentity(Long providerId, String providerName, String modelId) {
    }

    public ModelIdentity identity(AgentXSessionEntity session) {
        return identity(session.getProviderId(), session.getModel());
    }

    public ModelIdentity identity(Long providerId, String modelId) {
        String providerName = null;
        if (providerId != null) {
            try {
                providerName = aiProviderService.listEnabled().stream()
                        .filter(provider -> provider.getId().equals(providerId))
                        .map(AiProviderEntity::getName)
                        .findFirst()
                        .orElse(null);
            } catch (Exception e) {
                // 提供方名称只用于账本展示，读取失败不能阻断对话
                log.debug("AgentX 提供方名称读取失败，账本按未命名提供方记录: providerId={}, reason={}",
                        providerId, e.getMessage());
            }
        }
        return new ModelIdentity(providerId, providerName, modelId);
    }

    public Model create(AgentXSessionEntity session) {
        return create(session.getProviderId(), session.getModel());
    }

    public Model create(Long providerId, String modelId) {
        AiProviderEntity provider = llmProviderResolver.resolveProvider(modelId, providerId);
        if (provider == null) {
            throw new AgentXException(AgentXException.CODE_MODEL_UNAVAILABLE,
                    "模型不可用或未启用: " + modelId);
        }
        log.debug("AgentX 解析模型: model={}, provider={}", modelId, provider.getName());
        OpenAIChatModel.Builder builder = OpenAIChatModel.builder()
                .modelName(modelId)
                .apiKey(provider.getApiKey())
                .baseUrl(provider.getBaseUrl())
                .stream(true);
        Integer window = contextWindow(providerId, modelId);
        if (window != null && window > 0) {
            builder.contextWindowSize(window);
        }
        return builder.build();
    }

    /** 模型配置的上下文窗口；未配置返回 0，此时不启用比例压缩、改按轮次触发。 */
    public int contextWindow(AgentXSessionEntity session) {
        Integer window = contextWindow(session.getProviderId(), session.getModel());
        return window == null ? 0 : window;
    }

    private Integer contextWindow(Long providerId, String modelId) {
        if (modelId == null || modelId.isBlank()) {
            return null;
        }
        try {
            return aiProviderModelService.findContextWindow(providerId, modelId);
        } catch (Exception e) {
            log.debug("AgentX 模型窗口读取失败，按未配置处理: model={}, reason={}", modelId, e.getMessage());
            return null;
        }
    }
}
