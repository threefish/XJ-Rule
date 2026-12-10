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

import cn.xjbpm.rule.repository.entity.UsedRefreshTokenEntity;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.time.LocalDateTime;

/**
 * Refresh Token 重放登记。插入冲突即视为重放，不依赖进程内状态。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
@Repository
public interface UsedRefreshTokenRepository extends JpaRepository<UsedRefreshTokenEntity, Long> {

    /**
     * 返回 1 表示首次使用，0 表示该 jti 已存在（重放）
     */
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query(value = """
            insert into rule_flow_used_refresh_jti (jti, expires_at, created_at)
            values (:jti, :expiresAt, :createdAt)
            on duplicate key update jti = jti
            """, nativeQuery = true)
    int insertIfAbsent(@Param("jti") String jti,
                       @Param("expiresAt") LocalDateTime expiresAt,
                       @Param("createdAt") LocalDateTime createdAt);

    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("delete from UsedRefreshTokenEntity e where e.expiresAt < :threshold")
    long deleteExpired(@Param("threshold") LocalDateTime threshold);

}
