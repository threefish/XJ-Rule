/**
 * Copyright 2025 threefish.
 * <p>
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 * <p>
 * http://www.apache.org/licenses/LICENSE-2.0
 */
package cn.xjbpm.rule.vo;

import cn.xjbpm.rule.constant.TimeFormats;

import com.fasterxml.jackson.annotation.JsonFormat;
import lombok.Builder;
import lombok.Data;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;

/**
 * LLM 用量日汇总视图（管理端表格与个人今日用量共用）。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
@Data
public class LlmUsageVO {

    private List<Item> items = List.of();

    private long total;

    private int page;

    private int pageSize;

    /**
     * 统计口径所属日（按 service.llm.usage-timezone 计算）
     */
    private LocalDate usageDay;

    private String timezone;

    private Long dailyTokenBudget;

    private Long dailyRequestBudget;

    /**
     * 仅单用户查询时返回；预算为 0（不限制）时为 null
     */
    private Long remainingTokens;

    private Long remainingRequests;

    /**
     * 数据来源为进程内计数、按 flush 周期落库，最多滞后一个周期
     */
    private Long usageStaleMs;

    @Data
    @Builder
    public static class Item {

        private String userId;

        private LocalDate usageDay;

        private long requestCount;

        private long promptTokens;

        private long completionTokens;

        private long totalTokens;

        @JsonFormat(pattern = TimeFormats.DATE_TIME_PATTERN, timezone = TimeFormats.ZONE_GMT8)
        private LocalDateTime updatedAt;
    }
}
