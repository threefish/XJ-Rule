/**
 * Copyright 2025 threefish.
 * <p>
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 * <p>
 * http://www.apache.org/licenses/LICENSE-2.0
 */
package cn.xjbpm.rule.agentx.config;

import cn.xjbpm.rule.service.config.SysConfigContributor;
import cn.xjbpm.rule.service.config.SysConfigKey;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;

import static cn.xjbpm.rule.service.config.SysConfigKeys.*;

/**
 * 智能助手侧的可热改配置键，插入到 LLM 运行时配置之后、认证配置之前。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
@Component
public class AgentXSysConfigContributor implements SysConfigContributor {

    private final AgentXProperties agentx;

    public AgentXSysConfigContributor(AgentXProperties agentx) {
        this.agentx = agentx;
    }

    @Override
    public String anchorKey() {
        return "service.llm.internal-request-timeout-seconds";
    }

    @Override
    public List<SysConfigKey> contribute() {
        List<SysConfigKey> list = new ArrayList<>();

        // ---------- 智能助手（AgentX） ----------

        // 运行内核
        list.add(intKey("rule.agentx.max-concurrent-runs", "agentx",
                "全局并发运行数",
                "单实例同时运行的智能助手轮次；修改后立即调整运行槽位与线程池",
                1, 64,
                agentx::getMaxConcurrentRuns,
                value -> agentx.setMaxConcurrentRuns((Integer) value)));
        list.add(intKey("rule.agentx.max-iters", "agentx",
                "单轮最大模型迭代次数",
                "每轮对话中模型与工具循环的硬上限；下一轮对话生效",
                1, 200,
                agentx::getMaxIters,
                value -> agentx.setMaxIters((Integer) value)));
        list.add(intKey("rule.agentx.model-max-attempts", "agentx",
                "模型调用最大尝试次数",
                "含首次调用；1 表示不重试；下一轮对话生效",
                1, 10,
                agentx::getModelMaxAttempts,
                value -> agentx.setModelMaxAttempts((Integer) value)));
        list.add(longKey("rule.agentx.model-retry-initial-backoff-ms", "agentx",
                "模型重试初始退避（毫秒）",
                "首次重试前的等待时间，后续按指数增长并叠加 20% 抖动；下一轮对话生效",
                1L, 60_000L,
                agentx::getModelRetryInitialBackoffMs,
                value -> agentx.setModelRetryInitialBackoffMs((Long) value)));
        list.add(longKey("rule.agentx.model-retry-max-backoff-ms", "agentx",
                "模型重试退避上限（毫秒）",
                "指数退避不会超过该值；小于初始退避时按初始退避处理",
                1L, 300_000L,
                agentx::getModelRetryMaxBackoffMs,
                value -> agentx.setModelRetryMaxBackoffMs((Long) value)));

        // 事件流与产出
        list.add(longKey("rule.agentx.sse-timeout-ms", "agentx",
                "事件流硬超时（毫秒）",
                "同时作为 SSE 连接存活时间与单轮模型流等待上限；超时本轮中断，SSE 由前端重连补放事件",
                60_000L, 7_200_000L,
                agentx::getSseTimeoutMs,
                value -> agentx.setSseTimeoutMs((Long) value)));
        list.add(intKey("rule.agentx.replay-limit", "agentx",
                "断线重放事件条数",
                "重连与快照单次最多返回的事件数，超出只返回最新部分",
                1, 10_000,
                agentx::getReplayLimit,
                value -> agentx.setReplayLimit((Integer) value)));
        list.add(intKey("rule.agentx.snapshot-messages", "agentx",
                "快照历史消息条数",
                "打开会话时返回的最近消息数",
                1, 1_000,
                agentx::getSnapshotMessages,
                value -> agentx.setSnapshotMessages((Integer) value)));
        list.add(longKey("rule.agentx.checkpoint-interval-ms", "agentx",
                "正文增量落盘间隔（毫秒）",
                "流式正文写入 checkpoint 的最大滞后；下一轮对话生效",
                50L, 10_000L,
                agentx::getCheckpointIntervalMs,
                value -> agentx.setCheckpointIntervalMs((Long) value)));
        list.add(intKey("rule.agentx.checkpoint-bytes", "agentx",
                "正文增量落盘字节阈值",
                "累计增量达到该字节数立即落 checkpoint；下一轮对话生效",
                256, 1_000_000,
                agentx::getCheckpointBytes,
                value -> agentx.setCheckpointBytes((Integer) value)));
        list.add(longKey("rule.agentx.max-artifact-bytes", "agentx",
                "单个产出文件大小上限（字节）",
                "AI 生成附件与下载工具的写入上限，超过直接拒绝",
                1_024L, 1_073_741_824L,
                agentx::getMaxArtifactBytes,
                value -> agentx.setMaxArtifactBytes((Long) value)));
        list.add(intKey("rule.agentx.tool-result-persist-limit", "agentx",
                "工具结果落库长度上限",
                "事件流中单个工具结果的最大字符数，超出截断",
                1_000, 1_000_000,
                agentx::getToolResultPersistLimit,
                value -> agentx.setToolResultPersistLimit((Integer) value)));

        // 等待与定时任务
        list.add(intKey("rule.agentx.job-max-wait-seconds", "agentx",
                "单次等待最长时长（秒）",
                "wait_for 的截止上限，超过按截止处理",
                60, 86_400,
                agentx::getJobMaxWaitSeconds,
                value -> agentx.setJobMaxWaitSeconds((Integer) value)));
        list.add(intKey("rule.agentx.job-default-interval-seconds", "agentx",
                "等待探测默认间隔（秒）",
                "模型未指定 intervalSeconds 时使用；实际取值会在 5~60 秒之间夹取",
                5, 60,
                agentx::getJobDefaultIntervalSeconds,
                value -> agentx.setJobDefaultIntervalSeconds((Integer) value)));
        list.add(intKey("rule.agentx.job-max-probes", "agentx",
                "单作业探测次数上限",
                "达到上限后强制恢复，让模型汇报任务现状",
                1, 10_000,
                agentx::getJobMaxProbes,
                value -> agentx.setJobMaxProbes((Integer) value)));
        list.add(intKey("rule.agentx.job-max-probe-errors", "agentx",
                "探测连续失败上限",
                "连续失败达到该次数后按探测失败收尾",
                1, 100,
                agentx::getJobMaxProbeErrors,
                value -> agentx.setJobMaxProbeErrors((Integer) value)));
        list.add(intKey("rule.agentx.job-probe-timeout-seconds", "agentx",
                "单次探测超时（秒）",
                "单次探测调用的执行上限",
                5, 600,
                agentx::getJobProbeTimeoutSeconds,
                value -> agentx.setJobProbeTimeoutSeconds((Integer) value)));
        list.add(intKey("rule.agentx.job-probe-lease-seconds", "agentx",
                "探测租约时长（秒）",
                "多实例下防止同一作业被重复探测",
                30, 3_600,
                agentx::getJobProbeLeaseSeconds,
                value -> agentx.setJobProbeLeaseSeconds((Integer) value)));
        list.add(intKey("rule.agentx.job-max-schedules-per-session", "agentx",
                "单会话定时任务上限",
                "同一会话待触发的定时任务个数上限",
                1, 1_000,
                agentx::getJobMaxSchedulesPerSession,
                value -> agentx.setJobMaxSchedulesPerSession((Integer) value)));
        list.add(intKey("rule.agentx.job-schedule-resume-window-minutes", "agentx",
                "定时任务恢复窗口（分钟）",
                "到点后未恢复的允许时长，超出按失败收尾",
                5, 1_440,
                agentx::getJobScheduleResumeWindowMinutes,
                value -> agentx.setJobScheduleResumeWindowMinutes((Integer) value)));
        list.add(intKey("rule.agentx.job-schedule-horizon-minutes", "agentx",
                "定时任务最远提前（分钟）",
                "允许设定的最远触发时间，默认 14 天",
                60, 525_600,
                agentx::getJobScheduleHorizonMinutes,
                value -> agentx.setJobScheduleHorizonMinutes((Integer) value)));
        list.add(intKey("rule.agentx.job-retention-days", "agentx",
                "已结束作业保留天数",
                "超过该天数的终态作业由每日清理任务删除",
                1, 365,
                agentx::getJobRetentionDays,
                value -> agentx.setJobRetentionDays((Integer) value)));

        // 上下文压缩
        list.add(booleanKey("rule.agentx.compaction.enabled", "agentx",
                "上下文压缩开关",
                "关闭后既不做自动压缩，也不允许手动压缩",
                () -> agentx.getCompaction().isEnabled(),
                value -> agentx.getCompaction().setEnabled((Boolean) value)));
        list.add(decimalKey("rule.agentx.compaction.ratio", "agentx",
                "压缩触发比例",
                "估算历史 token / 模型上下文窗口达到该比例即压缩；仅模型配置了窗口时生效",
                new BigDecimal("0.3"), new BigDecimal("0.95"),
                () -> agentx.getCompaction().getRatio(),
                value -> agentx.getCompaction().setRatio(((BigDecimal) value).doubleValue())));
        list.add(intKey("rule.agentx.compaction.turn-threshold", "agentx",
                "无窗口时压缩间隔（轮）",
                "模型未配置上下文窗口时，每 N 轮用户对话自动压缩一次",
                5, 200,
                () -> agentx.getCompaction().getTurnThreshold(),
                value -> agentx.getCompaction().setTurnThreshold((Integer) value)));
        list.add(intKey("rule.agentx.compaction.keep-messages", "agentx",
                "自动压缩保留消息数",
                "压缩后保留的尾部消息条数",
                2, 100,
                () -> agentx.getCompaction().getKeepMessages(),
                value -> agentx.getCompaction().setKeepMessages((Integer) value)));
        list.add(intKey("rule.agentx.compaction.manual-keep-messages", "agentx",
                "手动压缩保留消息数",
                "用户手动触发压缩时保留的尾部消息条数",
                2, 100,
                () -> agentx.getCompaction().getManualKeepMessages(),
                value -> agentx.getCompaction().setManualKeepMessages((Integer) value)));
        list.add(intKey("rule.agentx.compaction.min-messages", "agentx",
                "压缩最少消息数",
                "少于该条数不做压缩",
                2, 100,
                () -> agentx.getCompaction().getMinMessages(),
                value -> agentx.getCompaction().setMinMessages((Integer) value)));
        list.add(intKey("rule.agentx.compaction.min-new-tokens", "agentx",
                "压缩最小新增 token",
                "距上次压缩至少新增的 token 估算，避免反复压缩",
                1_000, 1_000_000,
                () -> agentx.getCompaction().getMinNewTokens(),
                value -> agentx.getCompaction().setMinNewTokens((Integer) value)));
        list.add(intKey("rule.agentx.compaction.fallback-window", "agentx",
                "无窗口时兜底窗口（tokens）",
                "模型未配置上下文窗口时用于估算的窗口大小",
                8_000, 2_000_000,
                () -> agentx.getCompaction().getFallbackWindow(),
                value -> agentx.getCompaction().setFallbackWindow((Integer) value)));

        // 记忆与技能
        list.add(intKey("rule.agentx.memory-max-per-user", "agentx",
                "每用户记忆条数上限",
                "超过后先淘汰一条低价值记忆再新增；0 表示不淘汰也不限制",
                0, 5_000,
                agentx::getMemoryMaxPerUser,
                value -> agentx.setMemoryMaxPerUser((Integer) value)));
        list.add(intKey("rule.agentx.skill-description-max", "agentx",
                "技能描述长度上限",
                "新建/编辑技能时描述超过该长度会被截断",
                1, 2_000,
                agentx::getSkillDescriptionMax,
                value -> agentx.setSkillDescriptionMax((Integer) value)));
        list.add(intKey("rule.agentx.skill-index-description-max", "agentx",
                "技能索引描述截断长度",
                "同步到 AgentX 技能目录时描述的最大字符数，超出截断；下次技能同步时生效",
                1, 2_000,
                agentx::getSkillIndexDescriptionMax,
                value -> agentx.setSkillIndexDescriptionMax((Integer) value)));

        // 子智能体
        list.add(booleanKey("rule.agentx.subagent.enabled", "agentx",
                "子智能体开关",
                "关闭后不生成可调度声明，提示词改为禁止调用",
                () -> agentx.getSubagent().isEnabled(),
                value -> agentx.getSubagent().setEnabled((Boolean) value)));
        list.add(intKey("rule.agentx.subagent.force-sync-timeout-seconds", "agentx",
                "子智能体同步超时（秒）",
                "超时即中断子智能体，不升级为异步任务",
                10, 3_600,
                () -> agentx.getSubagent().getForceSyncTimeoutSeconds(),
                value -> agentx.getSubagent().setForceSyncTimeoutSeconds((Integer) value)));
        list.add(intKey("rule.agentx.subagent.max-summary-chars", "agentx",
                "子智能体卡片摘要上限",
                "子智能体事件卡片摘要的最大字符数，超出截断",
                100, 10_000,
                () -> agentx.getSubagent().getMaxSummaryChars(),
                value -> agentx.getSubagent().setMaxSummaryChars((Integer) value)));

        return list;
    }
}
