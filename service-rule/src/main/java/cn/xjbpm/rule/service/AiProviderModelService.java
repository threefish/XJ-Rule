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

import cn.xjbpm.rule.repository.AiProviderModelRepository;
import cn.xjbpm.rule.repository.entity.AiProviderEntity;
import cn.xjbpm.rule.repository.entity.AiProviderModelEntity;
import cn.xjbpm.rule.vo.AiProviderModelVO;
import cn.xjbpm.rule.vo.AiProviderVO;
import lombok.AllArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * AI 提供方模型管理服务
 *
 * @author 黄川 huchuc@vip.qq.com
 */
@Slf4j
@Service
@AllArgsConstructor
public class AiProviderModelService {

    private final AiProviderModelRepository aiProviderModelRepository;
    private final AiModelService aiModelService;
    private final AiProviderService aiProviderService;

    public List<AiProviderModelVO.Response> listByProviderId(Long providerId) {
        return aiProviderModelRepository.findByProviderIdOrderByIdAsc(providerId)
                .stream()
                .map(AiProviderModelVO.Response::of)
                .collect(Collectors.toList());
    }

    public List<AiProviderModelVO.Response> listEnabledByProviderId(Long providerId) {
        return aiProviderModelRepository.findByProviderIdAndEnabledTrueOrderByIdAsc(providerId)
                .stream()
                .map(AiProviderModelVO.Response::of)
                .collect(Collectors.toList());
    }

    @Transactional
    public List<AiProviderModelVO.Response> syncModels(Long providerId) {
        AiProviderVO.Details details = aiProviderService.details(providerId);
        if (details == null) {
            throw new IllegalArgumentException("AI 提供方不存在: " + providerId);
        }
        List<AiProviderVO.ModelInfo> remoteModels = aiModelService.fetchModels(providerId);
        Set<String> remoteModelIds = remoteModels.stream()
                .map(AiProviderVO.ModelInfo::getId)
                .collect(Collectors.toSet());

        List<AiProviderModelEntity> existingModels = aiProviderModelRepository.findByProviderIdOrderByIdAsc(providerId);
        Set<String> existingModelIds = existingModels.stream()
                .map(AiProviderModelEntity::getModelId)
                .collect(Collectors.toSet());

        for (AiProviderVO.ModelInfo remoteModel : remoteModels) {
            if (!existingModelIds.contains(remoteModel.getId())) {
                AiProviderModelEntity entity = new AiProviderModelEntity();
                entity.setProviderId(providerId);
                entity.setModelId(remoteModel.getId());
                entity.setEnabled(true);
                aiProviderModelRepository.save(entity);
            }
        }

        for (AiProviderModelEntity existing : existingModels) {
            if (!remoteModelIds.contains(existing.getModelId())) {
                aiProviderModelRepository.delete(existing);
            }
        }

        return listByProviderId(providerId);
    }

    public Long save(AiProviderModelVO.Save request) {
        AiProviderModelEntity entity;
        if (request.getId() != null) {
            entity = aiProviderModelRepository.findById(request.getId()).orElse(new AiProviderModelEntity());
        } else {
            entity = aiProviderModelRepository.findByProviderIdAndModelId(request.getProviderId(), request.getModelId())
                    .orElse(new AiProviderModelEntity());
        }
        entity.setProviderId(request.getProviderId());
        entity.setModelId(request.getModelId());
        entity.setAlias(request.getAlias());
        entity.setEnabled(request.getEnabled());
        entity.setSupportsVision(Boolean.TRUE.equals(request.getSupportsVision()));
        entity.setCapabilityDesc(request.getCapabilityDesc());
        boolean windowChanged = !Objects.equals(entity.getContextWindow(), request.getContextWindow());
        entity.setContextWindow(request.getContextWindow());
        // 值被人工改动即视为人工确认；只改别名等字段时保留原来源，避免推算值被"顺手"转正
        if (request.getContextWindow() == null) {
            entity.setContextWindowSource(null);
        } else if (windowChanged || !AiProviderModelEntity.WINDOW_SOURCE_AUTO_USAGE.equals(entity.getContextWindowSource())) {
            entity.setContextWindowSource(AiProviderModelEntity.WINDOW_SOURCE_MANUAL);
        }
        aiProviderModelRepository.save(entity);
        return entity.getId();
    }

    public void delete(Long id) {
        aiProviderModelRepository.deleteById(id);
    }

    @Transactional
    public void deleteByProviderId(Long providerId) {
        aiProviderModelRepository.deleteByProviderId(providerId);
    }

    public boolean checkSupportsVision(Long providerId, String modelId) {
        return aiProviderModelRepository.findByProviderIdAndModelId(providerId, modelId)
                .map(entity -> Boolean.TRUE.equals(entity.getSupportsVision()))
                .orElse(false);
    }

    /**
     * 模型的上下文窗口上限，null 表示未配置
     */
    public Integer findContextWindow(Long providerId, String modelId) {
        ContextWindowInfo info = findContextWindowInfo(providerId, modelId);
        return info == null ? null : info.window();
    }

    /**
     * 上下文窗口及其来源。window 为 null 表示未配置；source 为 MANUAL(人工配置) 或 AUTO_USAGE(按实测用量推算)。
     */
    public ContextWindowInfo findContextWindowInfo(Long providerId, String modelId) {
        return aiProviderModelRepository.findByProviderIdAndModelId(providerId, modelId)
                .filter(entity -> entity.getContextWindow() != null)
                .map(entity -> new ContextWindowInfo(entity.getContextWindow(), entity.resolveWindowSource()))
                .orElse(null);
    }

    /**
     * 按真实用量校准上下文窗口：请求成功且 prompt_tokens 已超过配置值时，说明配置偏小，
     * 抬到实测值上浮 20%（向上取整到千位）并落库，避免计量长期卡在 100%。
     * 推算值不是模型的真实上限，来源标记为 AUTO_USAGE，前端据此提示"预测窗口"。
     * <p>
     * 未配置窗口（null）时不校准：留空表示用户只关心绝对用量，不显示占比。
     *
     * @param configured 本轮开始时的窗口；null 表示模型未配置窗口
     * @return 校准后的窗口与来源；未触发校准时原样返回
     */
    public ContextWindowInfo calibrateContextWindow(Long providerId, String modelId,
                                                    ContextWindowInfo configured, int observedPromptTokens) {
        if (configured == null || configured.window() == null || observedPromptTokens <= configured.window()) {
            return configured;
        }
        int raised = raisedWindow(observedPromptTokens);
        return aiProviderModelRepository.findByProviderIdAndModelId(providerId, modelId)
                .map(entity -> {
                    Integer stored = entity.getContextWindow();
                    // 并发会话可能已抬过：只升不降
                    int merged = stored == null ? raised : Math.max(stored, raised);
                    if (stored == null || merged > stored) {
                        entity.setContextWindow(merged);
                        entity.setContextWindowSource(AiProviderModelEntity.WINDOW_SOURCE_AUTO_USAGE);
                        aiProviderModelRepository.save(entity);
                        log.info("上下文窗口自动校准: providerId={}, model={}, 配置={}, 实测prompt_tokens={}, 更新为={}",
                                providerId, modelId, stored, observedPromptTokens, merged);
                    }
                    return new ContextWindowInfo(merged, entity.resolveWindowSource());
                })
                .orElse(new ContextWindowInfo(raised, AiProviderModelEntity.WINDOW_SOURCE_AUTO_USAGE));
    }

    static int raisedWindow(int observedPromptTokens) {
        long target = (long) Math.ceil(observedPromptTokens * 1.2);
        return (int) ((target + 999) / 1000 * 1000);
    }

    /** 上下文窗口及其来源，source 取值见 {@link AiProviderModelEntity#WINDOW_SOURCE_MANUAL} / AUTO_USAGE */
    public record ContextWindowInfo(Integer window, String source) {

        /** 是否为实测推算值（非用户配置的真实窗口） */
        public boolean predicted() {
            return AiProviderModelEntity.WINDOW_SOURCE_AUTO_USAGE.equals(source);
        }
    }

    public List<AiProviderModelVO.Response> listAllWithProviderName() {
        List<AiProviderEntity> providers = aiProviderService.findAll();
        Map<Long, String> providerNameMap = providers.stream()
                .collect(Collectors.toMap(AiProviderEntity::getId, AiProviderEntity::getName));
        List<AiProviderModelEntity> allModels = aiProviderModelRepository.findAllByOrderByIdAsc();
        return allModels.stream()
                .map(entity -> {
                    AiProviderModelVO.Response resp = AiProviderModelVO.Response.of(entity);
                    resp.setProviderName(providerNameMap.getOrDefault(entity.getProviderId(), "未知"));
                    return resp;
                })
                .collect(Collectors.toList());
    }
}
