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
 * 自动化任务实体
 *
 * @author 黄川 huchuc@vip.qq.com
 */
@Entity
@Table(name = "rule_flow_automation", indexes = {
        @Index(name = "idx_automation_owner", columnList = "owner_id")
})
@Data
@NoArgsConstructor
@EntityListeners(AuditingEntityListener.class)
public class AutomationEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "id")
    private Long id;

    @Column(name = "name", nullable = false, length = 200)
    private String name;

    /**
     * 自动化归属用户（创建者），执行时以该用户身份运行
     */
    @Column(name = "owner_id", length = 64)
    private String ownerId;

    @Lob
    @Column(name = "prompt_text", nullable = false, columnDefinition = "LONGTEXT")
    private String promptText;

    @Column(name = "model", nullable = false, length = 100)
    private String model;

    @Column(name = "provider_id")
    private Long providerId;

    @Column(name = "attachment_ids", length = 500)
    private String attachmentIds;

    /**
     * 本轮启用的技能标识（AgentX skillKey），逗号分隔；空表示不额外收窄
     */
    @Column(name = "skill_keys", length = 2000)
    private String skillKeys;

    @Column(name = "schedule_type", nullable = false, length = 20)
    private String scheduleType;

    @Column(name = "schedule_time", nullable = false, length = 5)
    private String scheduleTime;

    @Column(name = "week_days", length = 20)
    private String weekDays;

    @Column(name = "day_of_month")
    private Integer dayOfMonth;

    @Column(name = "cron_expression", nullable = false, length = 100)
    private String cronExpression;

    @Column(name = "time_zone", nullable = false, length = 50)
    private String timeZone = TimeFormats.ZONE_ASIA_SHANGHAI;

    @Column(name = "expiry_enabled", nullable = false)
    private Boolean expiryEnabled = false;

    @Column(name = "expires_at")
    @JsonFormat(pattern = TimeFormats.DATE_TIME_PATTERN, timezone = TimeFormats.ZONE_GMT8)
    private LocalDateTime expiresAt;

    @Column(name = "output_mode", nullable = false, length = 20)
    private String outputMode;

    @Column(name = "session_id", length = 100)
    private String sessionId;

    @Column(name = "unattended", nullable = false)
    private Boolean unattended = true;

    @Column(name = "enabled", nullable = false)
    private Boolean enabled = true;

    @Version
    @Column(name = "version", nullable = false)
    private Integer version = 0;

    @Column(name = "last_run_at")
    @JsonFormat(pattern = TimeFormats.DATE_TIME_PATTERN, timezone = TimeFormats.ZONE_GMT8)
    private LocalDateTime lastRunAt;

    @Column(name = "last_run_status", length = 20)
    private String lastRunStatus;

    @Column(name = "created_at", nullable = false, updatable = false)
    @CreatedDate
    @JsonFormat(pattern = TimeFormats.DATE_TIME_PATTERN, timezone = TimeFormats.ZONE_GMT8)
    private LocalDateTime createdAt;

    @Column(name = "updated_at", nullable = false)
    @LastModifiedDate
    @JsonFormat(pattern = TimeFormats.DATE_TIME_PATTERN, timezone = TimeFormats.ZONE_GMT8)
    private LocalDateTime updatedAt;
}
