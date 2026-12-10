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

import cn.xjbpm.rule.repository.entity.AgentXDispatchEntity;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.time.LocalDateTime;
import java.util.Collection;
import java.util.List;
import java.util.Optional;

/**
 * 子智能体调度事实仓库：写入侧幂等查找、回合收敛与调度分析只读查询。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
@Repository
public interface AgentXDispatchRepository extends JpaRepository<AgentXDispatchEntity, String> {

    Optional<AgentXDispatchEntity> findByTurnIdAndParentSpawnToolCallId(String turnId, String parentSpawnToolCallId);

    Optional<AgentXDispatchEntity> findByTurnIdAndFrameworkRunId(String turnId, String frameworkRunId);

    /**
     * 尚未绑定子运行、且父结果未到达的调度请求；多个候选时禁止推断。
     */
    @Query("select d from AgentXDispatchEntity d "
            + "where d.turnId = :turnId and d.agentKey = :agentKey "
            + "and d.frameworkRunId is null and d.terminalAt is null "
            + "and d.linkStatus = :linkStatus "
            + "order by d.requestedAt asc, d.createTime asc")
    List<AgentXDispatchEntity> findPendingRequests(@Param("turnId") String turnId,
                                                   @Param("agentKey") String agentKey,
                                                   @Param("linkStatus") String linkStatus);

    List<AgentXDispatchEntity> findByTurnIdAndTerminalAtIsNull(String turnId);

    List<AgentXDispatchEntity> findByTurnIdInAndTerminalAtIsNull(Collection<String> turnIds);

    @Query("select min(d.cohortAt) from AgentXDispatchEntity d")
    LocalDateTime minCohortAt();

    @Query("select count(d) as total, "
            + "sum(case when d.parentSpawnToolCallId is not null then 1 else 0 end) as attempts, "
            + "sum(case when d.startedAt is not null then 1 else 0 end) as runs, "
            + "sum(case when d.parentSpawnToolCallId is not null and d.terminalOutcome = 'DONE' "
            + "then 1 else 0 end) as dispatchDone, "
            + "sum(case when d.parentSpawnToolCallId is not null and d.terminalOutcome in "
            + "('DONE','EMPTY','ERROR','TIMEOUT','CANCELLED','INTERRUPTED','REJECTED','NO_START') "
            + "then 1 else 0 end) as dispatchKnown, "
            + "sum(case when d.startedAt is not null and d.terminalOutcome = 'DONE' "
            + "then 1 else 0 end) as runDone, "
            + "sum(case when d.startedAt is not null and d.terminalOutcome in "
            + "('DONE','EMPTY','ERROR','TIMEOUT','CANCELLED','INTERRUPTED') then 1 else 0 end) as runKnown, "
            + "sum(case when d.terminalAt is null then 1 else 0 end) as open, "
            + "sum(case when d.linkStatus = 'INFERRED' then 1 else 0 end) as inferred, "
            + "sum(case when d.linkStatus = 'AMBIGUOUS' then 1 else 0 end) as ambiguous, "
            + "sum(case when d.startedAt is not null and d.linkStatus = 'UNLINKED' then 1 else 0 end) as unlinkedRuns, "
            + "sum(case when d.terminalOutcome is null or d.terminalOutcome = 'UNKNOWN' then 1 else 0 end) as unknownOutcomes, "
            + "sum(case when d.conflictFlag = true then 1 else 0 end) as conflicts, "
            + "sum(d.tokensIn) as tokensIn, sum(d.tokensOut) as tokensOut, "
            + "sum(case when d.startedAt is not null and d.tokensIn is not null then 1 else 0 end) as runTokenSamples "
            + "from AgentXDispatchEntity d where d.cohortAt >= :since and d.cohortAt < :until")
    DispatchTotals totals(@Param("since") LocalDateTime since, @Param("until") LocalDateTime until);

    @Query("select d.terminalOutcome as outcome, count(d) as count from AgentXDispatchEntity d "
            + "where d.cohortAt >= :since and d.cohortAt < :until group by d.terminalOutcome")
    List<OutcomeRow> outcomeCounts(@Param("since") LocalDateTime since, @Param("until") LocalDateTime until);

    @Query(value = "SELECT DATE(cohort_at) AS day, COUNT(*) AS total, "
            + "SUM(CASE WHEN parent_spawn_tool_call_id IS NOT NULL THEN 1 ELSE 0 END) AS attempts, "
            + "SUM(CASE WHEN started_at IS NOT NULL THEN 1 ELSE 0 END) AS runs, "
            + "SUM(CASE WHEN terminal_outcome = 'DONE' THEN 1 ELSE 0 END) AS done, "
            + "SUM(CASE WHEN terminal_outcome IN ('ERROR','TIMEOUT','CANCELLED','INTERRUPTED','REJECTED','NO_START') "
            + "THEN 1 ELSE 0 END) AS failed "
            + "FROM agentx_dispatch WHERE cohort_at >= :since AND cohort_at < :until "
            + "GROUP BY DATE(cohort_at) ORDER BY day", nativeQuery = true)
    List<DayRow> dailyDispatch(@Param("since") LocalDateTime since, @Param("until") LocalDateTime until);

    @Query("select d.resolvedMainAgentId as mainAgentId, d.agentKey as agentKey, count(d) as attempts, "
            + "sum(case when d.parentSpawnToolCallId is not null then 1 else 0 end) as dispatchAttempts, "
            + "sum(case when d.startedAt is not null then 1 else 0 end) as actualRuns, "
            + "sum(case when d.parentSpawnToolCallId is not null and d.terminalOutcome in "
            + "('DONE','EMPTY','ERROR','TIMEOUT','CANCELLED','INTERRUPTED','REJECTED','NO_START') "
            + "then 1 else 0 end) as dispatchKnown, "
            + "sum(case when d.terminalOutcome = 'DONE' then 1 else 0 end) as done, "
            + "sum(case when d.terminalOutcome in "
            + "('ERROR','TIMEOUT','CANCELLED','INTERRUPTED','REJECTED','NO_START') then 1 else 0 end) as failed, "
            + "sum(coalesce(d.tokensIn, 0)) as tokensIn, sum(coalesce(d.tokensOut, 0)) as tokensOut "
            + "from AgentXDispatchEntity d where d.cohortAt >= :since and d.cohortAt < :until "
            + "group by d.resolvedMainAgentId, d.agentKey order by count(d) desc")
    List<RouteRow> routes(@Param("since") LocalDateTime since, @Param("until") LocalDateTime until,
                          Pageable pageable);

    @Query(value = "SELECT resolved_main_agent_id AS mainAgentId, agent_key AS agentKey, "
            + "MIN(CASE WHEN cd >= 0.95 THEN duration_ms END) AS p95 "
            + "FROM (SELECT resolved_main_agent_id, agent_key, duration_ms, "
            + "CUME_DIST() OVER (PARTITION BY resolved_main_agent_id, agent_key ORDER BY duration_ms) AS cd "
            + "FROM agentx_dispatch WHERE cohort_at >= :since AND cohort_at < :until "
            + "AND started_at IS NOT NULL AND duration_ms IS NOT NULL) x "
            + "GROUP BY resolved_main_agent_id, agent_key", nativeQuery = true)
    List<RouteP95Row> routeP95(@Param("since") LocalDateTime since, @Param("until") LocalDateTime until);

    @Query(value = "SELECT COUNT(*) AS samples, AVG(ms) AS avgMs, "
            + "MIN(CASE WHEN cd >= 0.50 THEN ms END) AS p50, "
            + "MIN(CASE WHEN cd >= 0.95 THEN ms END) AS p95, "
            + "MIN(CASE WHEN cd >= 0.99 THEN ms END) AS p99 "
            + "FROM (SELECT duration_ms AS ms, CUME_DIST() OVER (ORDER BY duration_ms) AS cd "
            + "FROM agentx_dispatch WHERE cohort_at >= :since AND cohort_at < :until "
            + "AND duration_ms IS NOT NULL) x", nativeQuery = true)
    LatencyRow subLatency(@Param("since") LocalDateTime since, @Param("until") LocalDateTime until);

    @Query("select d.turnId as turnId, count(d) as total, "
            + "sum(case when d.startedAt is not null then 1 else 0 end) as runs "
            + "from AgentXDispatchEntity d where d.cohortAt >= :since and d.cohortAt < :until "
            + "group by d.turnId")
    List<FanOutRow> fanOut(@Param("since") LocalDateTime since, @Param("until") LocalDateTime until);

    /** 开放运行截至统计截止时间；同一时刻先结束后开始由服务层排序保证。 */
    @Query("select d.startedAt as startedAt, d.endedAt as endedAt from AgentXDispatchEntity d "
            + "where d.startedAt is not null and d.startedAt < :until "
            + "and (d.endedAt is null or d.endedAt > :since) order by d.startedAt asc")
    List<IntervalRow> concurrencyIntervals(@Param("since") LocalDateTime since,
                                           @Param("until") LocalDateTime until, Pageable pageable);

    @Query(value = "SELECT COALESCE(error_code, 'UNKNOWN') AS code, COUNT(*) AS cnt, "
            + "MIN(error_message) AS sample FROM agentx_dispatch "
            + "WHERE cohort_at >= :since AND cohort_at < :until "
            + "AND terminal_outcome IN ('ERROR','TIMEOUT','CANCELLED','INTERRUPTED','REJECTED','NO_START') "
            + "GROUP BY COALESCE(error_code, 'UNKNOWN') ORDER BY cnt DESC LIMIT :limit", nativeQuery = true)
    List<FailureRow> failureReasons(@Param("since") LocalDateTime since,
                                    @Param("until") LocalDateTime until, @Param("limit") int limit);

    @Query("select d from AgentXDispatchEntity d where d.cohortAt >= :since and d.cohortAt < :until "
            + "and (:mainAgentId is null or d.resolvedMainAgentId = :mainAgentId) "
            + "and (:agentKey is null or d.agentKey = :agentKey) "
            + "and (:outcome is null or d.terminalOutcome = :outcome) "
            + "and (:sessionId is null or d.sessionId = :sessionId) "
            + "and (:linkStatus is null or d.linkStatus = :linkStatus) "
            + "order by d.cohortAt desc, d.dispatchId desc")
    Page<AgentXDispatchEntity> search(@Param("since") LocalDateTime since,
                                      @Param("until") LocalDateTime until,
                                      @Param("mainAgentId") Long mainAgentId,
                                      @Param("agentKey") String agentKey,
                                      @Param("outcome") String outcome,
                                      @Param("sessionId") String sessionId,
                                      @Param("linkStatus") String linkStatus,
                                      Pageable pageable);

    interface DispatchTotals {

        long getTotal();

        Long getAttempts();

        Long getRuns();

        Long getDispatchDone();

        Long getDispatchKnown();

        Long getRunDone();

        Long getRunKnown();

        Long getOpen();

        Long getInferred();

        Long getAmbiguous();

        Long getUnlinkedRuns();

        Long getUnknownOutcomes();

        Long getConflicts();

        Long getTokensIn();

        Long getTokensOut();

        Long getRunTokenSamples();
    }

    interface OutcomeRow {

        String getOutcome();

        long getCount();
    }

    interface DayRow {

        Object getDay();

        long getTotal();

        Long getAttempts();

        Long getRuns();

        Long getDone();

        Long getFailed();
    }

    interface RouteRow {

        Long getMainAgentId();

        String getAgentKey();

        long getAttempts();

        Long getDispatchAttempts();

        Long getActualRuns();

        Long getDispatchKnown();

        Long getDone();

        Long getFailed();

        Long getTokensIn();

        Long getTokensOut();
    }

    interface RouteP95Row {

        Long getMainAgentId();

        String getAgentKey();

        Long getP95();
    }

    interface LatencyRow {

        Long getSamples();

        Double getAvgMs();

        Long getP50();

        Long getP95();

        Long getP99();
    }

    interface FanOutRow {

        String getTurnId();

        long getTotal();

        Long getRuns();
    }

    interface IntervalRow {

        LocalDateTime getStartedAt();

        LocalDateTime getEndedAt();
    }

    interface FailureRow {

        String getCode();

        long getCnt();

        String getSample();
    }
}