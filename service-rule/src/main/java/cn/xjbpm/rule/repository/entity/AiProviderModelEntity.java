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
 * AI 提供方模型实体
 *
 * @author 黄川 huchuc@vip.qq.com
 */
@Entity
@Table(name = "rule_flow_ai_provider_model", uniqueConstraints = {
        @UniqueConstraint(columnNames = {"provider_id", "model_id"})
})
@Data
@NoArgsConstructor
@EntityListeners(AuditingEntityListener.class)
public class AiProviderModelEntity {

    /** 上下文窗口来源：人工配置 */
    public static final String WINDOW_SOURCE_MANUAL = "MANUAL";

    /** 上下文窗口来源：按实测用量自动推算，不是模型真实上限 */
    public static final String WINDOW_SOURCE_AUTO_USAGE = "AUTO_USAGE";

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "id")
    private Long id;

    @Column(name = "provider_id", nullable = false)
    private Long providerId;

    @Column(name = "model_id", nullable = false, length = 200)
    private String modelId;

    @Column(name = "alias", length = 200)
    private String alias;

    @Column(name = "enabled", nullable = false)
    private Boolean enabled = true;

    @Column(name = "supports_vision")
    private Boolean supportsVision = false;

    /**
     * 模型用途: CHAT(默认), EMBEDDING
     */
    @Column(name = "purpose", length = 20)
    private String purpose = "CHAT";

    @Column(name = "capability_desc", length = 500)
    private String capabilityDesc;

    /**
     * 上下文窗口上限（token）。为空表示未配置，调用方需按未配置处理，不可假定默认值。
     */
    @Column(name = "context_window")
    private Integer contextWindow;

    /**
     * 上下文窗口来源: MANUAL 人工配置 / AUTO_USAGE 按实测用量自动推算。为空按 MANUAL 处理。
     */
    @Column(name = "context_window_source", length = 20)
    private String contextWindowSource;

    @Column(name = "create_time", nullable = false, updatable = false)
    @CreatedDate
    @JsonFormat(pattern = TimeFormats.DATE_TIME_PATTERN, timezone = TimeFormats.ZONE_GMT8)
    private LocalDateTime createTime;

    @Column(name = "update_time", nullable = false)
    @LastModifiedDate
    @JsonFormat(pattern = TimeFormats.DATE_TIME_PATTERN, timezone = TimeFormats.ZONE_GMT8)
    private LocalDateTime updateTime;

    /** 窗口来源，历史数据（空）按人工配置处理 */
    public String resolveWindowSource() {
        return WINDOW_SOURCE_AUTO_USAGE.equals(contextWindowSource) ? WINDOW_SOURCE_AUTO_USAGE : WINDOW_SOURCE_MANUAL;
    }
}
