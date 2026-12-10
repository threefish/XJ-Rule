/**
 * Copyright 2025 threefish.
 * <p>
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 * <p>
 * http://www.apache.org/licenses/LICENSE-2.0
 */
package cn.xjbpm.rule.repository;

import cn.xjbpm.rule.repository.entity.LlmUsageDailyEntity;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.Optional;

/**
 * LLM 用量日汇总数据访问层。
 * <p>
 * 累加使用增量 upsert，避免“读-改-写”在多实例下丢计数。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
@Repository
public interface LlmUsageDailyRepository extends JpaRepository<LlmUsageDailyEntity, Long> {

    Optional<LlmUsageDailyEntity> findByUserIdAndUsageDay(String userId, LocalDate usageDay);

    Page<LlmUsageDailyEntity> findByUsageDayBetweenOrderByUsageDayDescTotalTokensDesc(
            LocalDate from, LocalDate to, Pageable pageable);

    Page<LlmUsageDailyEntity> findByUserIdAndUsageDayBetweenOrderByUsageDayDescTotalTokensDesc(
            String userId, LocalDate from, LocalDate to, Pageable pageable);

    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query(value = """
            insert into rule_flow_llm_usage_daily
                (user_id, usage_day, request_count, prompt_tokens, completion_tokens, total_tokens, updated_at)
            values (:userId, :usageDay, :requests, :promptTokens, :completionTokens, :totalTokens, :updatedAt)
            on duplicate key update
                request_count = request_count + values(request_count),
                prompt_tokens = prompt_tokens + values(prompt_tokens),
                completion_tokens = completion_tokens + values(completion_tokens),
                total_tokens = total_tokens + values(total_tokens),
                updated_at = values(updated_at)
            """, nativeQuery = true)
    void upsertIncrement(@Param("userId") String userId,
                         @Param("usageDay") LocalDate usageDay,
                         @Param("requests") long requests,
                         @Param("promptTokens") long promptTokens,
                         @Param("completionTokens") long completionTokens,
                         @Param("totalTokens") long totalTokens,
                         @Param("updatedAt") LocalDateTime updatedAt);

    long deleteByUsageDayBefore(LocalDate threshold);

}
