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
 * LLM 用量日汇总，预算判断与管理端查询使用。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
@Entity
@Table(name = "rule_flow_llm_usage_daily", uniqueConstraints = {
        @UniqueConstraint(name = "uk_llm_daily_user_day", columnNames = {"user_id", "usage_day"})
})
@Data
@NoArgsConstructor
public class LlmUsageDailyEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "id")
    private Long id;

    @Column(name = "user_id", nullable = false, length = 64)
    private String userId;

    @Column(name = "usage_day", nullable = false)
    private LocalDate usageDay;

    @Column(name = "request_count", nullable = false)
    private Long requestCount = 0L;

    @Column(name = "prompt_tokens", nullable = false)
    private Long promptTokens = 0L;

    @Column(name = "completion_tokens", nullable = false)
    private Long completionTokens = 0L;

    @Column(name = "total_tokens", nullable = false)
    private Long totalTokens = 0L;

    @Column(name = "updated_at", nullable = false)
    @JsonFormat(pattern = TimeFormats.DATE_TIME_PATTERN, timezone = TimeFormats.ZONE_GMT8)
    private LocalDateTime updatedAt;

}
