/**
 * Copyright 2025 threefish.
 * <p>
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 * <p>
 * http://www.apache.org/licenses/LICENSE-2.0
 */
package cn.xjbpm.rule.repository.entity;

import cn.xjbpm.rule.constant.TimeFormats;

import com.fasterxml.jackson.annotation.JsonFormat;
import jakarta.persistence.*;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.LocalDate;
import java.time.LocalDateTime;

/**
 * LLM 用量明细（append-only，一次调用一行）。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
@Entity
@Table(name = "rule_flow_llm_usage", indexes = {
        @Index(name = "idx_llm_usage_user_day", columnList = "user_id, usage_day"),
        @Index(name = "idx_llm_usage_source_day", columnList = "source, usage_day"),
        @Index(name = "idx_llm_usage_create", columnList = "create_time")
})
@Data
@NoArgsConstructor
public class LlmUsageEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "id")
    private Long id;

    @Column(name = "user_id", nullable = false, length = 64)
    private String userId;

    @Column(name = "source", nullable = false, length = 20)
    private String source;

    @Column(name = "provider_id")
    private Long providerId;

    @Column(name = "provider_name", length = 128)
    private String providerName;

    @Column(name = "model", length = 200)
    private String model;

    @Column(name = "prompt_tokens", nullable = false)
    private Integer promptTokens = 0;

    @Column(name = "completion_tokens", nullable = false)
    private Integer completionTokens = 0;

    @Column(name = "total_tokens", nullable = false)
    private Integer totalTokens = 0;

    /**
     * 上游未返回 usage 时为 true，token 数为估算值
     */
    @Column(name = "estimated", nullable = false)
    private Boolean estimated = false;

    @Column(name = "session_id", length = 100)
    private String sessionId;

    @Column(name = "automation_id")
    private Long automationId;

    @Column(name = "request_id", length = 128)
    private String requestId;

    @Column(name = "usage_day", nullable = false)
    private LocalDate usageDay;

    @Column(name = "create_time", nullable = false, updatable = false)
    @JsonFormat(pattern = TimeFormats.DATE_TIME_PATTERN, timezone = TimeFormats.ZONE_GMT8)
    private LocalDateTime createTime;

}
