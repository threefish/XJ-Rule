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

package cn.xjbpm.rule.repository;

import cn.xjbpm.rule.dto.RuleFlowStatus;
import cn.xjbpm.rule.repository.entity.ExcuteLogEntity;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

/**
 * @author 黄川 huchuc@vip.qq.com
 */
@Repository
public interface ExcuteLogRepository extends JpaRepository<ExcuteLogEntity, Long> {

    /**
     * 分页查询
     *
     * @param requestId 规则规则流的唯一标识 (精确匹配)
     * @param pageable  分页信息
     * @return 分页结果
     */
    Page<ExcuteLogEntity> findAllByRequestId(String requestId, Pageable pageable);


    Page<ExcuteLogEntity> findAllByRuleFlowKey(String ruleFlowKey, Pageable pageable);


    Optional<ExcuteLogEntity> findByRequestId(String requestId);

    /**
     * 同一 requestId 可能对应多个规则流（重试或复用），授权必须覆盖全部
     */
    @Query("SELECT DISTINCT e.ruleFlowKey FROM ExcuteLogEntity e WHERE e.requestId = :requestId")
    List<String> findDistinctRuleFlowKeysByRequestId(@Param("requestId") String requestId);


    Integer deleteByRuleFlowKey(String ruleFlowKey);

    /**
     * 统计指定时间范围内的执行总数
     */
    @Query("SELECT COUNT(e) FROM ExcuteLogEntity e WHERE e.createTime >= :startTime AND e.createTime < :endTime")
    Long countByTimeRange(@Param("startTime") LocalDateTime startTime, @Param("endTime") LocalDateTime endTime);

    /**
     * 统计指定时间范围内的成功数
     */
    @Query("SELECT COUNT(e) FROM ExcuteLogEntity e WHERE e.createTime >= :startTime AND e.createTime < :endTime AND e.status = :status")
    Long countByTimeRangeAndStatus(@Param("startTime") LocalDateTime startTime, @Param("endTime") LocalDateTime endTime, @Param("status") RuleFlowStatus status);

    /**
     * 按天分组统计每日执行总数
     * 返回: [日期字符串, 总数]
     */
    @Query("SELECT FUNCTION('DATE', e.createTime), COUNT(e) " +
            "FROM ExcuteLogEntity e " +
            "WHERE e.createTime >= :startTime AND e.createTime < :endTime " +
            "GROUP BY FUNCTION('DATE', e.createTime)")
    List<Object[]> countDailyTotal(@Param("startTime") LocalDateTime startTime, @Param("endTime") LocalDateTime endTime);

    /**
     * 按天分组统计每日指定状态的数量
     * 返回: [日期字符串, 数量]
     */
    @Query("SELECT FUNCTION('DATE', e.createTime), COUNT(e) " +
            "FROM ExcuteLogEntity e " +
            "WHERE e.createTime >= :startTime AND e.createTime < :endTime AND e.status = :status " +
            "GROUP BY FUNCTION('DATE', e.createTime)")
    List<Object[]> countDailyByStatus(@Param("startTime") LocalDateTime startTime, @Param("endTime") LocalDateTime endTime, @Param("status") RuleFlowStatus status);

    /**
     * 获取最近的执行日志
     */
    @Query("SELECT e FROM ExcuteLogEntity e ORDER BY e.createTime DESC")
    List<ExcuteLogEntity> findRecentLogs(Pageable pageable);

    /**
     * 按状态获取最近的执行日志
     */
    @Query("SELECT e FROM ExcuteLogEntity e WHERE e.status = :status ORDER BY e.createTime DESC")
    List<ExcuteLogEntity> findRecentLogsByStatus(@Param("status") RuleFlowStatus status, Pageable pageable);

    /**
     * 按规则编码分组统计执行次数和失败次数（今日）
     * 返回: [ruleFlowKey, count, avgTime, failCount]
     */
    @Query("SELECT e.ruleFlowKey, COUNT(e) as count, AVG(e.timeConsuming) as avgTime, " +
            "SUM(CASE WHEN e.status = cn.xjbpm.rule.dto.RuleFlowStatus.FAILED THEN 1 ELSE 0 END) as failCount " +
            "FROM ExcuteLogEntity e " +
            "WHERE e.createTime >= :startTime AND e.createTime < :endTime " +
            "GROUP BY e.ruleFlowKey " +
            "ORDER BY count DESC")
    List<Object[]> countExecutionsByRuleKey(@Param("startTime") LocalDateTime startTime, @Param("endTime") LocalDateTime endTime);

    /**
     * 统计指定时间范围内的执行总数和平均耗时
     * 返回: [count, avgTimeConsuming]
     */
    @Query("SELECT COUNT(e), AVG(CAST(e.timeConsuming AS double)) " +
            "FROM ExcuteLogEntity e " +
            "WHERE e.createTime >= :startTime AND e.createTime < :endTime")
    List<Object[]> countAndAvgTimeByTimeRange(@Param("startTime") LocalDateTime startTime, @Param("endTime") LocalDateTime endTime);

    /**
     * 按规则编码分组统计失败次数（指定时间范围）
     */
    @Query("SELECT e.ruleFlowKey, COUNT(e), AVG(e.timeConsuming) " +
            "FROM ExcuteLogEntity e " +
            "WHERE e.createTime >= :startTime AND e.createTime < :endTime AND e.status = :status " +
            "GROUP BY e.ruleFlowKey " +
            "ORDER BY COUNT(e) DESC")
    List<Object[]> countFailedByRuleKey(@Param("startTime") LocalDateTime startTime, @Param("endTime") LocalDateTime endTime, @Param("status") RuleFlowStatus status);

}