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
package cn.xjbpm.rule.agentx.config;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/**
 * 智能助手（AgentScope）配置。
 * <p>
 * 目录默认落在附件根目录下，随现有备份策略一起迁移；所有字段可在 application.yml
 * 通过 {@code rule.agentx.*} 覆盖。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
@Data
@Component
@ConfigurationProperties(prefix = "rule.agentx")
public class AgentXProperties {

    /** 功能总开关；关闭后 /api/agentx/** 一律拒绝 */
    private boolean enabled = true;

    /** 框架 workspace 根目录（相对附件根目录） */
    private String workspacePath = "agentx/workspace";

    /** 全局技能目录（相对附件根目录），作为最低优先级技能层 */
    private String globalSkillsPath = "agentx/skills/global";

    /** 文件产出目录（相对附件根目录） */
    private String artifactPath = "agentx/artifacts";

    /** 单个产出文件大小上限（字节） */
    private long maxArtifactBytes = 20L * 1024 * 1024;

    /** 单实例全局并发运行数 */
    private int maxConcurrentRuns = 30;

    /** 单轮最大模型迭代次数 */
    private int maxIters = 24;

    /** 单次模型调用最大尝试次数（含首次）；1 表示不重试 */
    private int modelMaxAttempts = 3;

    /** 模型调用首次重试退避（毫秒） */
    private long modelRetryInitialBackoffMs = 2000;

    /** 模型调用重试退避上限（毫秒） */
    private long modelRetryMaxBackoffMs = 30000;

    /** SSE 连接超时（毫秒），超时后由前端重连 */
    private long sseTimeoutMs = 30L * 60 * 1000;

    /** 重连时单次最多重放的事件条数 */
    private int replayLimit = 800;

    /** 快照返回的历史消息条数 */
    private int snapshotMessages = 60;

    /** 正文增量落 checkpoint 的时间间隔（毫秒） */
    private long checkpointIntervalMs = 200;

    /** 正文增量落 checkpoint 的字节阈值 */
    private int checkpointBytes = 2048;

    /** 事件流里单个工具结果的最大落库长度，超出截断 */
    private int toolResultPersistLimit = 20000;

    /** 启动时把遗留 RUNNING 轮次标记为 INTERRUPTED 的开关 */
    private boolean markInterruptedOnStartup = true;

    /** 单次等待的最长时长（秒），超过按截止处理 */
    private int jobMaxWaitSeconds = 3600;

    /** 模型未指定探测间隔时的默认值（秒） */
    private int jobDefaultIntervalSeconds = 10;

    /** 单会话待触发定时任务的个数上限 */
    private int jobMaxSchedulesPerSession = 10;

    /** 定时任务到点后允许恢复的窗口（分钟），超过窗口未恢复按失败收尾 */
    private int jobScheduleResumeWindowMinutes = 30;

    /** 定时任务允许设定的最远未来（分钟），默认 14 天 */
    private int jobScheduleHorizonMinutes = 20160;

    /** 等待探测的次数上限 */
    private int jobMaxProbes = 240;

    /** 等待探测连续失败次数上限，达到后按探测失败收尾 */
    private int jobMaxProbeErrors = 3;

    /** 单次探测的超时（秒） */
    private int jobProbeTimeoutSeconds = 60;

    /** 探测租约时长（秒），多实例下防止重复探测 */
    private int jobProbeLeaseSeconds = 90;

    /** 作业扫描间隔（毫秒） */
    private long jobScanIntervalMs = 5000;

    /** 作业扫描首次延迟（毫秒） */
    private long jobScanInitialDelayMs = 20000;

    /** 已结束作业的保留天数 */
    private int jobRetentionDays = 7;

    /** 每用户记忆条数上限；0 表示不淘汰也不限制 */
    private int memoryMaxPerUser = 200;

    /** 技能管理里描述字段的长度上限 */
    private int skillDescriptionMax = 500;

    /** 同步到技能目录时索引描述的最大长度，超出截断 */
    private int skillIndexDescriptionMax = 300;

    /** 上下文压缩配置 */
    private Compaction compaction = new Compaction();

    /** 重复调用（repeat_tool）配置 */
    private Repeat repeat = new Repeat();

    /** 子智能体配置 */
    private Subagent subagent = new Subagent();

    /** 使用分析（工具调用事实表）配置 */
    private Analytics analytics = new Analytics();

    @Data
    public static class Analytics {

        /** 埋点总开关；关闭后不采集，统计页面无新数据，对话不受影响 */
        private boolean enabled = true;

        /** 事实表保留天数；0 表示永久保留 */
        private int retentionDays = 0;
    }

    @Data
    public static class Subagent {

        /** 子智能体总开关；关闭后不生成任何可调度声明，提示词改为禁止调用 */
        private boolean enabled = true;

        /** 强制同步超时（秒）：子代理超时即中断，不升级为异步任务 */
        private int forceSyncTimeoutSeconds = 180;

        /** 子智能体卡片摘要的最大长度（字符），超出截断 */
        private int maxSummaryChars = 1500;
    }

    @Data
    public static class Compaction {

        /** 自动压缩总开关 */
        private boolean enabled = true;

        /** 触发比例：估算历史 token / 模型窗口达到该比例即压缩（仅模型配置了窗口时生效） */
        private double ratio = 0.72;

        /** 模型未配置上下文窗口时，每 N 轮用户对话自动压缩一次（建议 20~30） */
        private int turnThreshold = 25;

        /** 自动压缩保留的尾部消息条数 */
        private int keepMessages = 12;

        /** 手动压缩保留的尾部消息条数 */
        private int manualKeepMessages = 6;

        /** 少于该条数不做压缩 */
        private int minMessages = 6;

        /** 距上次压缩至少新增的 token 估算，避免反复压 */
        private int minNewTokens = 10000;

        /** 拿不到模型窗口时的兜底窗口 */
        private int fallbackWindow = 128000;

        /** 摘要专用模型（providerId:model）；留空复用会话模型 */
        private String summaryModel = "";
    }

    @Data
    public static class Repeat {

        /** 单次最多执行次数 */
        private int maxTimes = 60;

        /** 两次调用的最小间隔（秒） */
        private int minIntervalSeconds = 1;

        /** 两次调用的最大间隔（秒） */
        private int maxIntervalSeconds = 3600;

        /** 模型未指定间隔时的默认值（秒） */
        private int defaultIntervalSeconds = 5;

        /** 单次调用的总时长上限（秒），超时提前停止并返回已完成轮次 */
        private int maxTotalSeconds = 900;

        /** 目标工具单次执行超时（秒） */
        private int callTimeoutSeconds = 120;

        /** 连续失败达到该次数提前停止，已完成的轮次仍返回 */
        private int maxConsecutiveErrors = 3;

        /** 每轮结果写入模型上下文的最大字符数，超出截断 */
        private int resultMaxChars = 1500;
    }
}
