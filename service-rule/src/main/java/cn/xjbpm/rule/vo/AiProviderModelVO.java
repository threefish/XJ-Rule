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

import cn.xjbpm.rule.repository.entity.AiProviderModelEntity;
import cn.xjbpm.rule.constant.TimeFormats;
import com.fasterxml.jackson.annotation.JsonFormat;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * AI 提供方模型视图对象
 *
 * @author 黄川 huchuc@vip.qq.com
 */
public class AiProviderModelVO {

    @Data
    public static class Save {
        @JsonFormat(shape = JsonFormat.Shape.STRING)
        private Long id;

        @NotNull
        @JsonFormat(shape = JsonFormat.Shape.STRING)
        private Long providerId;

        @NotBlank
        private String modelId;

        private String alias;

        private Boolean enabled = true;

        private Boolean supportsVision = false;

        private String capabilityDesc;

        private Integer contextWindow;
    }

    @Data
    public static class SyncRequest {
        @NotNull
        @JsonFormat(shape = JsonFormat.Shape.STRING)
        private Long providerId;
    }

    @Data
    public static class ListRequest {
        @NotNull
        @JsonFormat(shape = JsonFormat.Shape.STRING)
        private Long providerId;
    }

    @Data
    public static class Response {
        @JsonFormat(shape = JsonFormat.Shape.STRING)
        private Long id;

        @JsonFormat(shape = JsonFormat.Shape.STRING)
        private Long providerId;

        private String providerName;

        private String modelId;

        private String alias;

        private String displayAlias;

        private Boolean enabled;

        private Boolean supportsVision;

        private String capabilityDesc;

        private Integer contextWindow;

        /** 上下文窗口来源: MANUAL 人工配置 / AUTO_USAGE 按实测用量推算 */
        private String contextWindowSource;

        @JsonFormat(pattern = TimeFormats.DATE_TIME_PATTERN, timezone = TimeFormats.ZONE_GMT8)
        private LocalDateTime createTime;

        @JsonFormat(pattern = TimeFormats.DATE_TIME_PATTERN, timezone = TimeFormats.ZONE_GMT8)
        private LocalDateTime updateTime;

        public static Response of(AiProviderModelEntity entity) {
            if (entity == null) {
                return null;
            }
            Response response = new Response();
            response.setId(entity.getId());
            response.setProviderId(entity.getProviderId());
            response.setModelId(entity.getModelId());
            response.setAlias(entity.getAlias());
            response.setDisplayAlias(resolveDisplayAlias(entity));
            response.setEnabled(entity.getEnabled());
            response.setSupportsVision(entity.getSupportsVision());
            response.setCapabilityDesc(entity.getCapabilityDesc());
            response.setContextWindow(entity.getContextWindow());
            response.setContextWindowSource(entity.getContextWindow() == null ? null : entity.resolveWindowSource());
            response.setCreateTime(entity.getCreateTime());
            response.setUpdateTime(entity.getUpdateTime());
            return response;
        }

        private static String resolveDisplayAlias(AiProviderModelEntity entity) {
            String alias = entity.getAlias();
            if (alias != null && !alias.isBlank()) {
                return alias;
            }
            String modelId = entity.getModelId();
            if ("auto".equalsIgnoreCase(modelId)) {
                return "自动";
            }
            return modelId;
        }
    }
}
