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

import cn.xjbpm.rule.repository.entity.PluginEntity;
import cn.xjbpm.rule.constant.TimeFormats;
import com.fasterxml.jackson.annotation.JsonFormat;
import jakarta.validation.constraints.NotBlank;
import lombok.Data;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

/**
 * 插件视图对象
 *
 * @author 黄川 huchuc@vip.qq.com
 */
public class PluginVO {

    @Data
    public static class Save {
        @JsonFormat(shape = JsonFormat.Shape.STRING)
        private Long id;

        @NotBlank
        private String pluginKey;

        @NotBlank
        private String name;

        private String version = PluginEntity.DEFAULT_VERSION;

        private String author;

        private String description;

        /** JSON 字符串：工具定义数组 */
        @NotBlank
        private String toolDefinitions;

        /** JSON 字符串：toolName → Java 源码 */
        @NotBlank
        private String toolSources;

        /** JSON 字符串：toolName → 测试用例 */
        private String testCases;

        /** JSON 字符串：插件配置声明 */
        private String configSchema;

        private Boolean enabled = true;

        private Integer sortOrder = 0;
    }

    @Data
    public static class ListItem {
        @JsonFormat(shape = JsonFormat.Shape.STRING)
        private Long id;

        private String pluginKey;

        private String name;

        private String version;

        private String author;

        private String description;

        private Boolean enabled;

        private String status;

        private String lastError;

        private Integer toolCount;

        private Boolean configReady;

        private List<String> configMissing;

        private String sourceType;

        @JsonFormat(pattern = TimeFormats.DATE_TIME_PATTERN, timezone = TimeFormats.ZONE_GMT8)
        private LocalDateTime createTime;

        @JsonFormat(pattern = TimeFormats.DATE_TIME_PATTERN, timezone = TimeFormats.ZONE_GMT8)
        private LocalDateTime updateTime;

        public static ListItem fromEntity(PluginEntity entity) {
            if (entity == null) return null;
            ListItem item = new ListItem();
            item.setId(entity.getId());
            item.setPluginKey(entity.getPluginKey());
            item.setName(entity.getName());
            item.setVersion(entity.getVersion());
            item.setAuthor(entity.getAuthor());
            item.setDescription(entity.getDescription());
            item.setEnabled(entity.getEnabled());
            item.setStatus(entity.getStatus());
            item.setLastError(entity.getLastError());
            item.setSourceType(entity.getSourceType());
            item.setCreateTime(entity.getCreateTime());
            item.setUpdateTime(entity.getUpdateTime());
            return item;
        }
    }

    @Data
    public static class Detail {
        @JsonFormat(shape = JsonFormat.Shape.STRING)
        private Long id;

        private String pluginKey;

        private String name;

        private String version;

        private String author;

        private String description;

        /** 解析后的工具定义列表 */
        private List<ToolDefinition> toolDefinitions;

        /** toolName → Java 源码 */
        private Map<String, String> toolSources;

        /** toolName → 测试用例 */
        private Map<String, List<TestCase>> testCases;

        /** 插件配置声明（不含配置值） */
        private Map<String, Object> configSchema;

        private Boolean configReady;

        private List<String> configMissing;

        private Boolean enabled;

        private String status;

        private String lastError;

        private String sourceType;

        private Integer sortOrder;

        @JsonFormat(pattern = TimeFormats.DATE_TIME_PATTERN, timezone = TimeFormats.ZONE_GMT8)
        private LocalDateTime createTime;

        @JsonFormat(pattern = TimeFormats.DATE_TIME_PATTERN, timezone = TimeFormats.ZONE_GMT8)
        private LocalDateTime updateTime;

        public static Detail fromEntity(PluginEntity entity) {
            if (entity == null) return null;
            Detail detail = new Detail();
            detail.setId(entity.getId());
            detail.setPluginKey(entity.getPluginKey());
            detail.setName(entity.getName());
            detail.setVersion(entity.getVersion());
            detail.setAuthor(entity.getAuthor());
            detail.setDescription(entity.getDescription());
            detail.setEnabled(entity.getEnabled());
            detail.setStatus(entity.getStatus());
            detail.setLastError(entity.getLastError());
            detail.setSourceType(entity.getSourceType());
            detail.setSortOrder(entity.getSortOrder());
            detail.setCreateTime(entity.getCreateTime());
            detail.setUpdateTime(entity.getUpdateTime());
            return detail;
        }
    }

    @Data
    public static class ConfigDetail {
        private String pluginKey;

        /** 配置声明，schema.properties 描述可填字段 */
        private Map<String, Object> schema;

        /** 非 secret 配置值（secret 值只通过 configuredKeys 表示是否已配置） */
        private Map<String, Object> values;

        /** 已有值的配置项（包含 secret） */
        private List<String> configuredKeys;

        /** 数组行内已配置的 secret 路径（配置项/行id/列） */
        private List<String> secretPaths;

        private List<String> missingRequired;

        private boolean ready;
    }

    @Data
    public static class ConfigSaveRequest {
        @JsonFormat(shape = JsonFormat.Shape.STRING)
        private Long pluginId;

        /** 本次修改的配置项；secret 留空表示不修改 */
        private Map<String, Object> values;

        /** 需要显式清除的配置项 */
        private List<String> clearKeys;
    }

    @Data
    public static class ToggleRequest {
        @JsonFormat(shape = JsonFormat.Shape.STRING)
        private Long id;
        private Boolean enabled;
    }

    @Data
    public static class TestRequest {
        @JsonFormat(shape = JsonFormat.Shape.STRING)
        private Long pluginId;
        private String toolName;
        private Map<String, Object> arguments;
    }

    @Data
    public static class TestAllRequest {
        @JsonFormat(shape = JsonFormat.Shape.STRING)
        private Long pluginId;
    }

    @Data
    public static class ToolDefinition {
        private String name;
        private String className;  // 完整的类名，如 cn.xjbpm.rule.plugin.search360.Search360Tool
        private String description;
        private Map<String, Object> properties;
        private List<String> required;
        /** 可选，声明工具只读无副作用；缺省按写工具处理，重复调用与免审批只认 true */
        private Boolean readOnly;
    }

    @Data
    public static class TestCase {
        private String name;
        private Map<String, Object> input;
        private Map<String, Object> expect;
    }

    @Data
    public static class TestResult {
        private boolean success;
        private String toolName;
        private String caseName;
        private Object result;
        private String error;
        private long durationMs;
    }

    @Data
    public static class TestAllResult {
        private String pluginKey;
        private int total;
        private int passed;
        private int failed;
        private List<TestResult> results;
    }

    @Data
    public static class CompileCheckResult {
        private boolean success;
        private List<String> compiledClasses;
        private List<String> errors;
        private List<String> warnings;
        private long durationMs;
    }
}
