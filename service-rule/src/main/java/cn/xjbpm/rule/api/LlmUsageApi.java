/**
 * Copyright 2025 threefish.
 * <p>
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 * <p>
 * http://www.apache.org/licenses/LICENSE-2.0
 */
package cn.xjbpm.rule.api;

import cn.xjbpm.rule.properties.LlmProperties;
import cn.xjbpm.rule.repository.LlmUsageDailyRepository;
import cn.xjbpm.rule.repository.entity.LlmUsageDailyEntity;
import cn.xjbpm.rule.security.RequireRole;
import cn.xjbpm.rule.service.llm.LlmUsageCache;
import cn.xjbpm.rule.service.llm.LlmUsageFlusher;
import cn.xjbpm.rule.vo.LlmUsageVO;
import cn.xjbpm.rule.vo.common.ResultVO;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.util.StringUtils;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

/**
 * LLM 用量查询（管理端）。
 * <p>
 * 数据源是日汇总表，按 flush 周期批量落库，因此最多滞后一个落盘周期；
 * 预算与剩余额度来自进程内计数，代表当前实例的实时视图。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
@RequireRole(RequireRole.Role.ADMIN)
@RestController
@RequestMapping("/manage/ruleflow/system/llm-usage")
@RequiredArgsConstructor
public class LlmUsageApi {

    private final LlmUsageDailyRepository dailyRepository;

    private final LlmUsageCache usageCache;

    private final LlmUsageFlusher flusher;

    private final LlmProperties llmProperties;

    @GetMapping
    public ResultVO<LlmUsageVO> query(
            @RequestParam(required = false) String userId,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int pageSize) {

        LocalDate today = usageCache.currentDay();
        LocalDate end = to == null ? today : to;
        LocalDate start = from == null ? end.minusDays(6) : from;
        if (start.isAfter(end)) {
            throw new IllegalArgumentException("开始日期不能晚于结束日期");
        }
        int pageIndex = Math.max(0, page - 1);
        int size = Math.min(200, Math.max(1, pageSize));
        Pageable pageable = PageRequest.of(pageIndex, size);

        String userFilter = StringUtils.hasText(userId) ? userId.trim() : null;
        Page<LlmUsageDailyEntity> result = userFilter == null
                ? dailyRepository.findByUsageDayBetweenOrderByUsageDayDescTotalTokensDesc(start, end, pageable)
                : dailyRepository.findByUserIdAndUsageDayBetweenOrderByUsageDayDescTotalTokensDesc(
                        userFilter, start, end, pageable);

        List<LlmUsageVO.Item> items = new ArrayList<>();
        for (LlmUsageDailyEntity row : result.getContent()) {
            items.add(LlmUsageVO.Item.builder()
                    .userId(row.getUserId())
                    .usageDay(row.getUsageDay())
                    .requestCount(safe(row.getRequestCount()))
                    .promptTokens(safe(row.getPromptTokens()))
                    .completionTokens(safe(row.getCompletionTokens()))
                    .totalTokens(safe(row.getTotalTokens()))
                    .updatedAt(row.getUpdatedAt())
                    .build());
        }

        LlmUsageVO vo = new LlmUsageVO();
        vo.setItems(items);
        vo.setTotal(result.getTotalElements());
        vo.setPage(pageIndex + 1);
        vo.setPageSize(size);
        vo.setUsageDay(today);
        vo.setTimezone(llmProperties.getUsageTimezone());
        vo.setDailyTokenBudget(llmProperties.getDailyTokenBudget());
        vo.setDailyRequestBudget(llmProperties.getDailyRequestBudget());
        vo.setUsageStaleMs(flusher.millisSinceLastFlush());
        if (userFilter != null) {
            LlmUsageCache.BudgetView view = usageCache.view(userFilter);
            vo.setRemainingTokens(view.dailyTokenBudget() > 0 ? view.remainingTokens() : null);
            vo.setRemainingRequests(view.dailyRequestBudget() > 0 ? view.remainingRequests() : null);
        }
        return ResultVO.success(vo);
    }

    private static long safe(Long value) {
        return value == null ? 0L : value;
    }
}
