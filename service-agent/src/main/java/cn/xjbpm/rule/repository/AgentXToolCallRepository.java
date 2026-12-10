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

import cn.xjbpm.rule.repository.entity.AgentXToolCallEntity;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.LocalDateTime;
import java.util.List;

/**
 * 工具调用事实表：只做窗口聚合与分页查询，不做更新。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
public interface AgentXToolCallRepository extends JpaRepository<AgentXToolCallEntity, Long> {

    @Query("select count(t) as calls, "
            + "sum(case when t.state = 'SUCCESS' then 1 else 0 end) as success, "
            + "sum(case when t.state = 'ERROR' then 1 else 0 end) as errors, "
            + "sum(case when t.state = 'DENIED' then 1 else 0 end) as denied, "
            + "avg(t.execMs) as avgExecMs, max(t.execMs) as maxExecMs, "
            + "sum(t.resultChars) as resultChars, "
            + "count(distinct t.ownerId) as activeUsers, "
            + "count(distinct t.sessionId) as activeSessions "
            + "from AgentXToolCallEntity t "
            + "where t.startedAt >= :since and t.startedAt < :until")
    WindowStats windowStats(@Param("since") LocalDateTime since, @Param("until") LocalDateTime until);

    @Query("select t.toolName as toolName, count(t) as calls, "
            + "sum(case when t.state = 'SUCCESS' then 1 else 0 end) as success, "
            + "sum(case when t.state = 'ERROR' then 1 else 0 end) as errors, "
            + "sum(case when t.state = 'DENIED' then 1 else 0 end) as denied, "
            + "avg(t.execMs) as avgExecMs, max(t.execMs) as maxExecMs "
            + "from AgentXToolCallEntity t "
            + "where t.startedAt >= :since and t.startedAt < :until "
            + "group by t.toolName order by count(t) desc")
    List<ToolRow> topTools(@Param("since") LocalDateTime since, @Param("until") LocalDateTime until,
                           Pageable pageable);

    /** 失败调用最多的工具：错误 + 拒绝，按失败次数排序 */
    @Query("select t.toolName as toolName, count(t) as calls, "
            + "sum(case when t.state = 'SUCCESS' then 1 else 0 end) as success, "
            + "sum(case when t.state = 'ERROR' then 1 else 0 end) as errors, "
            + "sum(case when t.state = 'DENIED' then 1 else 0 end) as denied, "
            + "avg(t.execMs) as avgExecMs, max(t.execMs) as maxExecMs "
            + "from AgentXToolCallEntity t "
            + "where t.startedAt >= :since and t.startedAt < :until and t.state <> 'SUCCESS' "
            + "group by t.toolName order by count(t) desc")
    List<ToolRow> failedTools(@Param("since") LocalDateTime since, @Param("until") LocalDateTime until,
                              Pageable pageable);

    /** 失败原因分布；老数据没有 error_code 时归入 UNKNOWN */
    @Query(value = "SELECT COALESCE(error_code, 'UNKNOWN') AS code, COUNT(*) AS cnt, "
            + "MIN(error_message) AS sample "
            + "FROM agentx_tool_call "
            + "WHERE started_at >= :since AND started_at < :until AND state <> 'SUCCESS' "
            + "GROUP BY COALESCE(error_code, 'UNKNOWN') ORDER BY cnt DESC LIMIT :limit", nativeQuery = true)
    List<FailureReasonRow> failureReasons(@Param("since") LocalDateTime since,
                                          @Param("until") LocalDateTime until,
                                          @Param("limit") int limit);

    @Query("select t.source as source, count(t) as calls, "
            + "sum(case when t.state = 'ERROR' then 1 else 0 end) as errors, "
            + "sum(case when t.state = 'DENIED' then 1 else 0 end) as denied, "
            + "avg(t.execMs) as avgExecMs "
            + "from AgentXToolCallEntity t "
            + "where t.startedAt >= :since and t.startedAt < :until "
            + "group by t.source order by count(t) desc")
    List<AgentRow> byAgent(@Param("since") LocalDateTime since, @Param("until") LocalDateTime until,
                           Pageable pageable);

    @Query("select t.sessionId as sessionId, max(t.ownerId) as ownerId, count(t) as calls, "
            + "sum(case when t.state = 'ERROR' then 1 else 0 end) as errors, "
            + "sum(case when t.state = 'DENIED' then 1 else 0 end) as denied, "
            + "avg(t.execMs) as avgExecMs, max(t.startedAt) as lastAt "
            + "from AgentXToolCallEntity t "
            + "where t.startedAt >= :since and t.startedAt < :until "
            + "group by t.sessionId order by count(t) desc")
    List<SessionRow> topSessions(@Param("since") LocalDateTime since, @Param("until") LocalDateTime until,
                                 Pageable pageable);

    @Query("select t.ownerId as ownerId, count(t) as calls, "
            + "sum(case when t.state = 'ERROR' then 1 else 0 end) as errors, "
            + "sum(case when t.state = 'DENIED' then 1 else 0 end) as denied, "
            + "avg(t.execMs) as avgExecMs "
            + "from AgentXToolCallEntity t "
            + "where t.startedAt >= :since and t.startedAt < :until "
            + "group by t.ownerId order by count(t) desc")
    List<OwnerRow> topOwners(@Param("since") LocalDateTime since, @Param("until") LocalDateTime until,
                             Pageable pageable);

    @Query(value = "SELECT DATE(started_at) AS day, COUNT(*) AS calls, "
            + "SUM(CASE WHEN state = 'SUCCESS' THEN 1 ELSE 0 END) AS success, "
            + "SUM(CASE WHEN state = 'ERROR' THEN 1 ELSE 0 END) AS errors, "
            + "SUM(CASE WHEN state = 'DENIED' THEN 1 ELSE 0 END) AS denied, "
            + "AVG(exec_ms) AS avgExecMs, COUNT(DISTINCT owner_id) AS activeUsers "
            + "FROM agentx_tool_call "
            + "WHERE started_at >= :since AND started_at < :until "
            + "GROUP BY DATE(started_at) ORDER BY day", nativeQuery = true)
    List<DayStatRow> dailyStats(@Param("since") LocalDateTime since, @Param("until") LocalDateTime until);

    /** DAYOFWEEK：1=周日；服务层转换为周一为 0 */
    @Query(value = "SELECT DAYOFWEEK(started_at) AS dow, HOUR(started_at) AS hr, COUNT(*) AS cnt "
            + "FROM agentx_tool_call "
            + "WHERE started_at >= :since AND started_at < :until "
            + "GROUP BY DAYOFWEEK(started_at), HOUR(started_at)", nativeQuery = true)
    List<HeatRow> heatMatrix(@Param("since") LocalDateTime since, @Param("until") LocalDateTime until);

    @Query(value = "SELECT CASE "
            + "WHEN exec_ms IS NULL THEN -1 "
            + "WHEN exec_ms < 100 THEN 0 "
            + "WHEN exec_ms < 500 THEN 1 "
            + "WHEN exec_ms < 1000 THEN 2 "
            + "WHEN exec_ms < 2000 THEN 3 "
            + "WHEN exec_ms < 5000 THEN 4 "
            + "WHEN exec_ms < 10000 THEN 5 "
            + "WHEN exec_ms < 30000 THEN 6 "
            + "WHEN exec_ms < 60000 THEN 7 "
            + "WHEN exec_ms < 300000 THEN 8 "
            + "ELSE 9 END AS bucket, COUNT(*) AS cnt "
            + "FROM agentx_tool_call "
            + "WHERE started_at >= :since AND started_at < :until "
            + "GROUP BY bucket", nativeQuery = true)
    List<BucketRow> execBuckets(@Param("since") LocalDateTime since, @Param("until") LocalDateTime until);

    @Query("select t from AgentXToolCallEntity t "
            + "where t.startedAt >= :since and t.startedAt < :until "
            + "and (:toolName is null or t.toolName = :toolName) "
            + "and (:state is null or t.state = :state) "
            + "and (:source is null or t.source = :source) "
            + "and (:sessionId is null or t.sessionId = :sessionId) "
            + "and (:failedOnly = false or t.state <> 'SUCCESS') "
            + "order by t.startedAt desc")
    Page<AgentXToolCallEntity> search(@Param("since") LocalDateTime since, @Param("until") LocalDateTime until,
                                      @Param("toolName") String toolName, @Param("state") String state,
                                      @Param("source") String source, @Param("sessionId") String sessionId,
                                      @Param("failedOnly") boolean failedOnly, Pageable pageable);

    interface WindowStats {

        long getCalls();

        Long getSuccess();

        Long getErrors();

        Long getDenied();

        Double getAvgExecMs();

        Integer getMaxExecMs();

        Long getResultChars();

        long getActiveUsers();

        long getActiveSessions();
    }

    interface ToolRow {

        String getToolName();

        long getCalls();

        Long getSuccess();

        Long getErrors();

        Long getDenied();

        Double getAvgExecMs();

        Integer getMaxExecMs();
    }

    interface AgentRow {

        String getSource();

        long getCalls();

        Long getErrors();

        Long getDenied();

        Double getAvgExecMs();
    }

    interface SessionRow {

        String getSessionId();

        String getOwnerId();

        long getCalls();

        Long getErrors();

        Long getDenied();

        Double getAvgExecMs();

        LocalDateTime getLastAt();
    }

    interface OwnerRow {

        String getOwnerId();

        long getCalls();

        Long getErrors();

        Long getDenied();

        Double getAvgExecMs();
    }

    interface DayStatRow {

        Object getDay();

        long getCalls();

        Long getSuccess();

        Long getErrors();

        Long getDenied();

        Double getAvgExecMs();

        long getActiveUsers();
    }

    interface HeatRow {

        int getDow();

        int getHr();

        long getCnt();
    }

    interface BucketRow {

        int getBucket();

        long getCnt();
    }

    interface FailureReasonRow {

        String getCode();

        long getCnt();

        String getSample();
    }
}
