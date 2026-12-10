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
 * 外部 MCP 服务器配置实体
 *
 * @author 黄川 huchuc@vip.qq.com
 */
@Entity
@Table(name = "rule_flow_mcp_server")
@Data
@NoArgsConstructor
@EntityListeners(AuditingEntityListener.class)
public class McpServerEntity {

    public static final String STATUS_UNKNOWN = "UNKNOWN";
    public static final String STATUS_CONNECTED = "CONNECTED";
    public static final String STATUS_ERROR = "ERROR";

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "id")
    private Long id;

    @Column(name = "name", nullable = false, length = 128)
    private String name;

    @Column(name = "server_key", nullable = false, unique = true, length = 64)
    private String serverKey;

    @Column(name = "description", length = 512)
    private String description;

    @Column(name = "url", nullable = false, length = 512)
    private String url;

    @Column(name = "transport_type", nullable = false, length = 32)
    private String transportType = "STREAMABLE_HTTP";

    @Column(name = "auth_type", nullable = false, length = 32)
    private String authType = "NONE";

    @Column(name = "auth_config", columnDefinition = "TEXT")
    @Convert(converter = EncryptedStringConverter.class)
    private String authConfig;

    @Column(name = "headers", columnDefinition = "TEXT")
    private String headers;

    @Column(name = "enabled", nullable = false)
    private Boolean enabled = true;

    @Column(name = "tool_filter", columnDefinition = "TEXT")
    private String toolFilter;

    @Column(name = "status", nullable = false, length = 32)
    private String status = STATUS_UNKNOWN;

    @Column(name = "last_error", length = 1024)
    private String lastError;

    @Column(name = "last_sync_time")
    @JsonFormat(pattern = TimeFormats.DATE_TIME_PATTERN, timezone = TimeFormats.ZONE_GMT8)
    private LocalDateTime lastSyncTime;

    @Column(name = "timeout_seconds", nullable = false)
    private Integer timeoutSeconds = 30;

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
