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

import cn.xjbpm.rule.repository.entity.LlmUsageEntity;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.time.LocalDateTime;
import java.util.List;

/**
 * LLM 用量明细数据访问层。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
@Repository
public interface LlmUsageRepository extends JpaRepository<LlmUsageEntity, Long> {

    List<LlmUsageEntity> findByUserIdOrderByIdAsc(String userId);

    long deleteByCreateTimeBefore(LocalDateTime threshold);

    long deleteByUserId(String userId);

}
