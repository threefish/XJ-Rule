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

import cn.xjbpm.rule.repository.entity.AgentXJobEntity;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

/**
 * 等待/定时作业数据访问。
 * <p>
 * 抢占一律用条件更新：多实例下同一作业只会被一个扫描线程拿到，拿不到的直接跳过。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
@Repository
public interface AgentXJobRepository extends JpaRepository<AgentXJobEntity, String> {

    Optional<AgentXJobEntity> findFirstBySessionIdAndKindAndStatusOrderByCreateTimeDesc(
            String sessionId, String kind, String status);

    Optional<AgentXJobEntity> findFirstByToolCallIdOrderByCreateTimeDesc(String toolCallId);

    Optional<AgentXJobEntity> findFirstBySessionIdAndTurnIdAndKindAndStatus(
            String sessionId, String turnId, String kind, String status);

    List<AgentXJobEntity> findBySessionIdOrderByCreateTimeDesc(String sessionId);

    List<AgentXJobEntity> findBySessionIdAndKindAndStatusOrderByNextCheckAtAsc(
            String sessionId, String kind, String status);

    long countBySessionIdAndKindAndStatus(String sessionId, String kind, String status);

    /**
     * 到期且租约已过期的作业，避免上一个执行者仍在运行时被重复扫描。
     */
    @Query("select j.jobId from AgentXJobEntity j where j.kind = :kind and j.status = :status " +
            "and j.nextCheckAt <= :now and (j.leaseUntil is null or j.leaseUntil < :now) " +
            "order by j.nextCheckAt asc")
    List<String> findDueIds(@Param("kind") String kind, @Param("status") String status,
                            @Param("now") LocalDateTime now, Pageable pageable);

    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("update AgentXJobEntity j set j.status = :targetStatus, j.leaseOwner = :leaseOwner, " +
            "j.leaseUntil = :leaseUntil, j.attempts = j.attempts + 1, j.updateTime = :now " +
            "where j.jobId = :jobId and j.status = :expectedStatus and j.nextCheckAt <= :now " +
            "and (j.leaseUntil is null or j.leaseUntil < :now)")
    int claim(@Param("jobId") String jobId,
              @Param("expectedStatus") String expectedStatus,
              @Param("targetStatus") String targetStatus,
              @Param("leaseOwner") String leaseOwner,
              @Param("leaseUntil") LocalDateTime leaseUntil,
              @Param("now") LocalDateTime now);

    /**
     * 探测完毕但条件未满足：回到等待态并安排下一次探测。
     */
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("update AgentXJobEntity j set j.status = :targetStatus, j.leaseOwner = null, j.leaseUntil = null, " +
            "j.nextCheckAt = :nextCheckAt, j.lastProbeResult = :probeResult, j.lastError = :error, " +
            "j.probeErrorCount = :errorCount, j.updateTime = :now " +
            "where j.jobId = :jobId and j.status = :expectedStatus")
    int reschedule(@Param("jobId") String jobId,
                   @Param("expectedStatus") String expectedStatus,
                   @Param("targetStatus") String targetStatus,
                   @Param("nextCheckAt") LocalDateTime nextCheckAt,
                   @Param("probeResult") String probeResult,
                   @Param("error") String error,
                   @Param("errorCount") int errorCount,
                   @Param("now") LocalDateTime now);

    /**
     * 定时任务到点但会话被占用：回到待触发并顺延。
     */
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("update AgentXJobEntity j set j.status = :targetStatus, j.leaseOwner = null, j.leaseUntil = null, " +
            "j.nextCheckAt = :nextCheckAt, j.lastError = :error, j.updateTime = :now " +
            "where j.jobId = :jobId and j.status = :expectedStatus")
    int defer(@Param("jobId") String jobId,
              @Param("expectedStatus") String expectedStatus,
              @Param("targetStatus") String targetStatus,
              @Param("nextCheckAt") LocalDateTime nextCheckAt,
              @Param("error") String error,
              @Param("now") LocalDateTime now);

    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("update AgentXJobEntity j set j.status = :targetStatus, j.leaseOwner = null, j.leaseUntil = null, " +
            "j.lastProbeResult = :probeResult, j.lastError = :error, j.finishedAt = :now, j.updateTime = :now " +
            "where j.jobId = :jobId and j.status in :statuses")
    int finish(@Param("jobId") String jobId,
               @Param("statuses") List<String> statuses,
               @Param("targetStatus") String targetStatus,
               @Param("probeResult") String probeResult,
               @Param("error") String error,
               @Param("now") LocalDateTime now);

    /**
     * 用户取消：只允许取消仍处于活动状态的作业。
     */
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("update AgentXJobEntity j set j.status = :targetStatus, j.leaseOwner = null, j.leaseUntil = null, " +
            "j.lastError = :reason, j.finishedAt = :now, j.updateTime = :now " +
            "where j.jobId = :jobId and j.sessionId = :sessionId and j.status in :statuses")
    int cancel(@Param("jobId") String jobId,
               @Param("sessionId") String sessionId,
               @Param("statuses") List<String> statuses,
               @Param("targetStatus") String targetStatus,
               @Param("reason") String reason,
               @Param("now") LocalDateTime now);

    /**
     * 进程崩溃恢复：租约已过期但仍停留在 RESUMING 的作业放回原队列，避免永久卡住。
     */
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("update AgentXJobEntity j set j.status = :targetStatus, j.leaseOwner = null, j.leaseUntil = null, " +
            "j.nextCheckAt = :now, j.updateTime = :now " +
            "where j.kind = :kind and j.status = :expectedStatus and j.leaseUntil is not null and j.leaseUntil < :now")
    int requeueStale(@Param("kind") String kind,
                     @Param("expectedStatus") String expectedStatus,
                     @Param("targetStatus") String targetStatus,
                     @Param("now") LocalDateTime now);

    long deleteByFinishedAtBefore(LocalDateTime before);
}
