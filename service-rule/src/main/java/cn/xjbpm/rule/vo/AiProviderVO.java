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

package cn.xjbpm.rule.vo;

import cn.xjbpm.rule.repository.entity.AiProviderEntity;
import cn.xjbpm.rule.constant.TimeFormats;
import com.fasterxml.jackson.annotation.JsonFormat;
import jakarta.validation.constraints.NotBlank;
import lombok.Data;

import java.time.LocalDateTime;
import java.util.List;

/**
 * AI 模型提供商视图对象
 *
 * @author 黄川 huchuc@vip.qq.com
 */
public class AiProviderVO {

    @Data
    public static class PageQuery {
        private String name;
        private Boolean enabled;
    }

    @Data
    public static class Save {
        @JsonFormat(shape = JsonFormat.Shape.STRING)
        private Long id;

        @NotBlank
        private String name;

        @NotBlank
        private String baseUrl;

        private String apiKey;

        private String defaultModel;

        private Boolean enabled = true;

        private String config;
    }

    @Data
    public static class PageResponse {
        @JsonFormat(shape = JsonFormat.Shape.STRING)
        private Long id;

        private String name;

        private String baseUrl;

        private String defaultModel;

        private Boolean enabled;

        private String config;

        @JsonFormat(pattern = TimeFormats.DATE_TIME_PATTERN, timezone = TimeFormats.ZONE_GMT8)
        private LocalDateTime createTime;

        @JsonFormat(pattern = TimeFormats.DATE_TIME_PATTERN, timezone = TimeFormats.ZONE_GMT8)
        private LocalDateTime updateTime;

        public static PageResponse createPageView(AiProviderEntity entity) {
            if (entity == null) {
                return null;
            }
            PageResponse response = new PageResponse();
            response.setId(entity.getId());
            response.setName(entity.getName());
            response.setBaseUrl(entity.getBaseUrl());
            response.setDefaultModel(entity.getDefaultModel());
            response.setEnabled(entity.getEnabled());
            response.setConfig(entity.getConfig());
            response.setCreateTime(entity.getCreateTime());
            response.setUpdateTime(entity.getUpdateTime());
            return response;
        }
    }

    @Data
    public static class Details {
        @JsonFormat(shape = JsonFormat.Shape.STRING)
        private Long id;

        private String name;

        private String baseUrl;

        private String apiKey;

        private String defaultModel;

        private Boolean enabled;

        private String config;

        @JsonFormat(pattern = TimeFormats.DATE_TIME_PATTERN, timezone = TimeFormats.ZONE_GMT8)
        private LocalDateTime createTime;

        @JsonFormat(pattern = TimeFormats.DATE_TIME_PATTERN, timezone = TimeFormats.ZONE_GMT8)
        private LocalDateTime updateTime;

        public static Details createDetailsView(AiProviderEntity entity) {
            if (entity == null) {
                return null;
            }
            Details details = new Details();
            details.setId(entity.getId());
            details.setName(entity.getName());
            details.setBaseUrl(entity.getBaseUrl());
            details.setApiKey(entity.getApiKey());
            details.setDefaultModel(entity.getDefaultModel());
            details.setEnabled(entity.getEnabled());
            details.setConfig(entity.getConfig());
            details.setCreateTime(entity.getCreateTime());
            details.setUpdateTime(entity.getUpdateTime());
            return details;
        }
    }

    @Data
    public static class BalanceLine {
        private String currency;
        private String total;
        private String granted;
        private String toppedUp;
    }

    /**
     * 提供方余额。status: OK 查询成功 / UNSUPPORTED 该提供方没有可识别接口 / ERROR 查询失败。
     */
    @Data
    public static class BalanceItem {
        @JsonFormat(shape = JsonFormat.Shape.STRING)
        private Long providerId;
        private String status;
        private Boolean available;
        private List<BalanceLine> balances;
        private String message;
        private Long queriedAt;
    }

    @Data
    public static class ModelInfo {
        private String id;
        private String providerName;
        @JsonFormat(shape = JsonFormat.Shape.STRING)
        private Long providerId;
        private String label;
        private Boolean supportsVision;
        private String capabilityDesc;
        private Integer contextWindow;

        public static ModelInfo of(String modelId, String providerName, Long providerId) {
            return of(modelId, providerName, providerId, modelId, false, null);
        }

        public static ModelInfo of(String modelId, String providerName, Long providerId, String displayAlias) {
            return of(modelId, providerName, providerId, displayAlias, false, null);
        }

        public static ModelInfo of(String modelId, String providerName, Long providerId, String displayAlias, boolean supportsVision) {
            return of(modelId, providerName, providerId, displayAlias, supportsVision, null);
        }

        public static ModelInfo of(String modelId, String providerName, Long providerId, String displayAlias, boolean supportsVision, String capabilityDesc) {
            ModelInfo info = new ModelInfo();
            info.setId(modelId);
            info.setProviderName(providerName);
            info.setProviderId(providerId);
            info.setLabel(providerName + " / " + displayAlias);
            info.setSupportsVision(supportsVision);
            info.setCapabilityDesc(capabilityDesc);
            return info;
        }
    }
}
