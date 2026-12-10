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

import cn.xjbpm.rule.repository.entity.AgentXTurnEntity;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

/**
 * @author 黄川 huchuc@vip.qq.com
 */
public interface AgentXTurnRepository extends JpaRepository<AgentXTurnEntity, String> {

    List<AgentXTurnEntity> findBySessionIdOrderByCreateTimeAsc(String sessionId);

    Optional<AgentXTurnEntity> findFirstBySessionIdAndStatusOrderByCreateTimeDesc(String sessionId, String status);

    List<AgentXTurnEntity> findByStatus(String status);

    /** 只取主键，避免启动恢复时加载 permission_json 等大字段。 */
    @Query("select t.turnId from AgentXTurnEntity t where t.status = :status")
    List<String> findTurnIdsByStatus(@Param("status") String status);

    @Modifying
    @Query("update AgentXTurnEntity t set t.status = :to, t.errorCode = :code, t.updateTime = :now, t.finishedAt = :now "
            + "where t.status = :from")
    int markStatus(@Param("from") String from, @Param("to") String to,
                   @Param("code") String code, @Param("now") LocalDateTime now);

    @Modifying
    @Query("update AgentXTurnEntity t set t.tokenSplitComplete = true, t.updateTime = :now where t.turnId = :turnId")
    int markTokenSplitComplete(@Param("turnId") String turnId, @Param("now") LocalDateTime now);

    /** 调度统计：写入本轮实际生效的主智能体快照，首个写入为准，恢复轮次不覆盖。 */
    @Modifying
    @Query("update AgentXTurnEntity t set t.resolvedMainAgentId = :mainAgentId, "
            + "t.resolvedMainAgentName = :mainAgentName, t.updateTime = :now "
            + "where t.turnId = :turnId and t.resolvedMainAgentName is null")
    int snapshotMainAgent(@Param("turnId") String turnId, @Param("mainAgentId") Long mainAgentId,
                          @Param("mainAgentName") String mainAgentName, @Param("now") LocalDateTime now);

    /** 调度统计：按事件 seq 幂等累加主智能体用量。 */
    @Modifying
    @Query("update AgentXTurnEntity t set t.mainTokensIn = coalesce(t.mainTokensIn, 0) + :tokensIn, "
            + "t.mainTokensOut = coalesce(t.mainTokensOut, 0) + :tokensOut, "
            + "t.mainUsageLastSeq = :seq, t.updateTime = :now "
            + "where t.turnId = :turnId and (t.mainUsageLastSeq is null or t.mainUsageLastSeq < :seq)")
    int addMainUsage(@Param("turnId") String turnId, @Param("tokensIn") long tokensIn,
                     @Param("tokensOut") long tokensOut, @Param("seq") Long seq,
                     @Param("now") LocalDateTime now);

    /** 指标窗口内的轮次投影；不加载 errorMessage 等大字段。 */
    @Query("select t.status as status, t.tokensIn as tokensIn, t.tokensOut as tokensOut, "
            + "t.createTime as createTime, t.finishedAt as finishedAt "
            + "from AgentXTurnEntity t where t.createTime >= :since order by t.createTime asc")
    List<MetricsRow> findMetricsSince(@Param("since") LocalDateTime since, Pageable pageable);

    /** 使用分析：窗口内轮次与 token 汇总。 */
    @Query("select count(t) as turns, sum(t.tokensIn) as tokensIn, sum(t.tokensOut) as tokensOut, "
            + "sum(case when t.status = 'DONE' then 1 else 0 end) as doneTurns, "
            + "sum(case when t.status in ('DONE','ERROR','CANCELLED','INTERRUPTED') then 1 else 0 end) as terminalTurns "
            + "from AgentXTurnEntity t where t.createTime >= :since and t.createTime < :until")
    TurnTotals totals(@Param("since") LocalDateTime since, @Param("until") LocalDateTime until);

    /** 使用分析：按天汇总轮次与 token（原生查询避免 HQL 日期函数与投影类型歧义）。 */
    @Query(value = "SELECT DATE(create_time) AS day, COUNT(*) AS turns, "
            + "SUM(tokens_in) AS tokensIn, SUM(tokens_out) AS tokensOut "
            + "FROM agentx_turn WHERE create_time >= :since AND create_time < :until "
            + "GROUP BY DATE(create_time) ORDER BY day", nativeQuery = true)
    List<TurnDayRow> dailyTurns(@Param("since") LocalDateTime since, @Param("until") LocalDateTime until);

    /** 调度分析：主运行量、主 Token 与拆分覆盖率。 */
    @Query("select count(t) as turns, sum(t.tokensIn) as tokensIn, sum(t.tokensOut) as tokensOut, "
            + "sum(case when t.status = 'DONE' then 1 else 0 end) as doneTurns, "
            + "sum(case when t.status in ('DONE','ERROR','CANCELLED','INTERRUPTED') then 1 else 0 end) as terminalTurns, "
            + "sum(t.mainTokensIn) as mainTokensIn, sum(t.mainTokensOut) as mainTokensOut, "
            + "sum(case when t.tokenSplitComplete = true then 1 else 0 end) as splitTurns, "
            + "sum(case when t.resolvedMainAgentId is not null then 1 else 0 end) as identityTurns "
            + "from AgentXTurnEntity t where t.createTime >= :since and t.createTime < :until")
    DispatchTurnTotals dispatchTotals(@Param("since") LocalDateTime since, @Param("until") LocalDateTime until);

    /** 调度分析：主回合端到端时延最近秩分位数，样本为已有 finished_at 的回合。 */
    @Query(value = "SELECT COUNT(*) AS samples, AVG(ms) AS avgMs, "
            + "MIN(CASE WHEN cd >= 0.50 THEN ms END) AS p50, "
            + "MIN(CASE WHEN cd >= 0.95 THEN ms END) AS p95, "
            + "MIN(CASE WHEN cd >= 0.99 THEN ms END) AS p99 "
            + "FROM (SELECT TIMESTAMPDIFF(MICROSECOND, create_time, finished_at) / 1000.0 AS ms, "
            + "CUME_DIST() OVER (ORDER BY TIMESTAMPDIFF(MICROSECOND, create_time, finished_at)) AS cd "
            + "FROM agentx_turn WHERE create_time >= :since AND create_time < :until "
            + "AND finished_at IS NOT NULL) x", nativeQuery = true)
    DispatchLatencyRow latency(@Param("since") LocalDateTime since, @Param("until") LocalDateTime until);

    interface TurnTotals {

        long getTurns();

        Long getTokensIn();

        Long getTokensOut();

        Long getDoneTurns();

        Long getTerminalTurns();
    }

    interface TurnDayRow {

        Object getDay();

        long getTurns();

        Long getTokensIn();

        Long getTokensOut();
    }

    interface DispatchTurnTotals {

        long getTurns();

        Long getTokensIn();

        Long getTokensOut();

        Long getDoneTurns();

        Long getTerminalTurns();

        Long getMainTokensIn();

        Long getMainTokensOut();

        Long getSplitTurns();

        Long getIdentityTurns();
    }

    interface DispatchLatencyRow {

        Long getSamples();

        Double getAvgMs();

        Long getP50();

        Long getP95();

        Long getP99();
    }

    interface MetricsRow {

        String getStatus();

        Long getTokensIn();

        Long getTokensOut();

        LocalDateTime getCreateTime();

        LocalDateTime getFinishedAt();
    }
}
