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

import cn.xjbpm.rule.repository.entity.McpServerEntity;
import cn.xjbpm.rule.constant.TimeFormats;
import com.fasterxml.jackson.annotation.JsonFormat;
import jakarta.validation.constraints.NotBlank;
import lombok.Data;

import java.time.LocalDateTime;
import java.util.List;

/**
 * 外部 MCP 服务器视图对象
 *
 * @author 黄川 huchuc@vip.qq.com
 */
public class McpServerVO {

    @Data
    public static class Save {
        @JsonFormat(shape = JsonFormat.Shape.STRING)
        private Long id;

        @NotBlank
        private String name;

        @NotBlank
        private String serverKey;

        private String description;

        @NotBlank
        private String url;

        private String transportType = "STREAMABLE_HTTP";

        private String authType = "NONE";

        private String authConfig;

        private String headers;

        private Boolean enabled = true;

        private String toolFilter;

        private Integer timeoutSeconds = 30;

        private Integer sortOrder = 0;
    }

    @Data
    public static class ListItem {
        @JsonFormat(shape = JsonFormat.Shape.STRING)
        private Long id;

        private String serverKey;

        private String name;

        private String description;

        private String url;

        private String transportType;

        private String authType;

        private Boolean enabled;

        private String status;

        private String lastError;

        private Integer toolCount;

        @JsonFormat(pattern = TimeFormats.DATE_TIME_PATTERN, timezone = TimeFormats.ZONE_GMT8)
        private LocalDateTime lastSyncTime;

        @JsonFormat(pattern = TimeFormats.DATE_TIME_PATTERN, timezone = TimeFormats.ZONE_GMT8)
        private LocalDateTime createTime;

        @JsonFormat(pattern = TimeFormats.DATE_TIME_PATTERN, timezone = TimeFormats.ZONE_GMT8)
        private LocalDateTime updateTime;

        public static ListItem fromEntity(McpServerEntity entity) {
            if (entity == null) return null;
            ListItem item = new ListItem();
            item.setId(entity.getId());
            item.setServerKey(entity.getServerKey());
            item.setName(entity.getName());
            item.setDescription(entity.getDescription());
            item.setUrl(entity.getUrl());
            item.setTransportType(entity.getTransportType());
            item.setAuthType(entity.getAuthType());
            item.setEnabled(entity.getEnabled());
            item.setStatus(entity.getStatus());
            item.setLastError(entity.getLastError());
            item.setLastSyncTime(entity.getLastSyncTime());
            item.setCreateTime(entity.getCreateTime());
            item.setUpdateTime(entity.getUpdateTime());
            return item;
        }
    }

    @Data
    public static class Detail {
        @JsonFormat(shape = JsonFormat.Shape.STRING)
        private Long id;

        private String serverKey;

        private String name;

        private String description;

        private String url;

        private String transportType;

        private String authType;

        private String authConfig;

        private String headers;

        private Boolean enabled;

        private String toolFilter;

        private String status;

        private String lastError;

        private Integer timeoutSeconds;

        private Integer sortOrder;

        @JsonFormat(pattern = TimeFormats.DATE_TIME_PATTERN, timezone = TimeFormats.ZONE_GMT8)
        private LocalDateTime lastSyncTime;

        @JsonFormat(pattern = TimeFormats.DATE_TIME_PATTERN, timezone = TimeFormats.ZONE_GMT8)
        private LocalDateTime createTime;

        @JsonFormat(pattern = TimeFormats.DATE_TIME_PATTERN, timezone = TimeFormats.ZONE_GMT8)
        private LocalDateTime updateTime;

        public static Detail fromEntity(McpServerEntity entity) {
            if (entity == null) return null;
            Detail detail = new Detail();
            detail.setId(entity.getId());
            detail.setServerKey(entity.getServerKey());
            detail.setName(entity.getName());
            detail.setDescription(entity.getDescription());
            detail.setUrl(entity.getUrl());
            detail.setTransportType(entity.getTransportType());
            detail.setAuthType(entity.getAuthType());
            detail.setAuthConfig(entity.getAuthConfig());
            detail.setHeaders(entity.getHeaders());
            detail.setEnabled(entity.getEnabled());
            detail.setToolFilter(entity.getToolFilter());
            detail.setStatus(entity.getStatus());
            detail.setLastError(entity.getLastError());
            detail.setTimeoutSeconds(entity.getTimeoutSeconds());
            detail.setSortOrder(entity.getSortOrder());
            detail.setLastSyncTime(entity.getLastSyncTime());
            detail.setCreateTime(entity.getCreateTime());
            detail.setUpdateTime(entity.getUpdateTime());
            return detail;
        }
    }

    @Data
    public static class ToggleRequest {
        @JsonFormat(shape = JsonFormat.Shape.STRING)
        private Long id;
        private Boolean enabled;
    }

    @Data
    public static class TestResult {
        private boolean success;
        private String message;
        private int toolCount;
        private List<ToolInfo> tools;

        @Data
        public static class ToolInfo {
            private String name;
            private String description;
        }
    }
}
