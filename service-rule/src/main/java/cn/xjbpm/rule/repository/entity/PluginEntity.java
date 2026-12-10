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
package cn.xjbpm.rule.repository.entity;

import cn.xjbpm.rule.converter.EncryptedStringConverter;
import cn.xjbpm.rule.constant.TimeFormats;
import com.fasterxml.jackson.annotation.JsonFormat;
import jakarta.persistence.*;
import lombok.Data;
import lombok.NoArgsConstructor;
import org.springframework.data.annotation.CreatedDate;
import org.springframework.data.annotation.LastModifiedDate;
import org.springframework.data.jpa.domain.support.AuditingEntityListener;

import java.time.LocalDateTime;

/**
 * 插件实体
 *
 * @author 黄川 huchuc@vip.qq.com
 */
@Entity
@Table(name = "rule_flow_plugin")
@Data
@NoArgsConstructor
@EntityListeners(AuditingEntityListener.class)
public class PluginEntity {

    /** 插件清单未声明版本时的默认版本号 */
    public static final String DEFAULT_VERSION = "1.0.0";

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "id")
    private Long id;

    @Column(name = "plugin_key", nullable = false, unique = true, length = 64)
    private String pluginKey;

    @Column(name = "name", nullable = false, length = 128)
    private String name;

    @Column(name = "version", nullable = false, length = 32)
    private String version = DEFAULT_VERSION;

    @Column(name = "author", length = 64)
    private String author;

    @Column(name = "description", length = 512)
    private String description;

    /** JSON 数组，所有工具定义 [{name, description, properties, required}] */
    @Column(name = "tool_definitions", columnDefinition = "LONGTEXT", nullable = false)
    private String toolDefinitions;

    /** JSON Map，toolName → Java 源码内容 */
    @Column(name = "tool_sources", columnDefinition = "LONGTEXT", nullable = false)
    private String toolSources;

    /** JSON Map，toolName → 测试用例 JSON 内容 */
    @Column(name = "test_cases", columnDefinition = "LONGTEXT")
    private String testCases;

    /** JSON 对象，插件配置声明（仅字段定义，不含配置值） */
    @Column(name = "config_schema", columnDefinition = "LONGTEXT")
    private String configSchema;

    /** 加密 JSON，插件配置值 {"v":1,"values":{...}} */
    @Convert(converter = EncryptedStringConverter.class)
    @Column(name = "config_data", columnDefinition = "LONGTEXT")
    private String configData;

    @Column(name = "enabled", nullable = false)
    private Boolean enabled = true;

    @Column(name = "status", nullable = false, length = 32)
    private String status = "ACTIVE";

    @Column(name = "last_error", length = 1024)
    private String lastError;

    @Column(name = "source_type", nullable = false, length = 16)
    private String sourceType = "UPLOAD";

    @Column(name = "sort_order", nullable = false)
    private Integer sortOrder = 0;

    @Column(name = "create_time", nullable = false, updatable = false)
    @CreatedDate
    @JsonFormat(pattern = TimeFormats.DATE_TIME_PATTERN, timezone = TimeFormats.ZONE_GMT8)
    private LocalDateTime createTime;

    @Column(name = "update_time", nullable = false)
    @LastModifiedDate
    @JsonFormat(pattern = TimeFormats.DATE_TIME_PATTERN, timezone = TimeFormats.ZONE_GMT8)
    private LocalDateTime updateTime;
}
