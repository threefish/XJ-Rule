/**
 * Copyright 2025 threefish.
 * <p>
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 * <p>
 * http://www.apache.org/licenses/LICENSE-2.0
 */
package cn.xjbpm.rule.service.config;

import cn.xjbpm.rule.mcp.config.McpServerProperties;
import cn.xjbpm.rule.properties.AuthProperties;
import cn.xjbpm.rule.properties.ChannelProperties;
import cn.xjbpm.rule.properties.DynamicUrlProperties;
import cn.xjbpm.rule.properties.ExecutionProperties;
import cn.xjbpm.rule.properties.KnowledgeProperties;
import cn.xjbpm.rule.properties.LlmProperties;
import cn.xjbpm.rule.properties.PluginProperties;
import cn.xjbpm.rule.properties.RuleDatasourceProperties;
import cn.xjbpm.rule.properties.RuleProperties;
import cn.xjbpm.rule.properties.RuleServiceProperties;
import cn.xjbpm.rule.properties.SiteProperties;
import cn.xjbpm.rule.properties.WeComAiBotProperties;
import cn.xjbpm.rule.repository.AiProviderModelRepository;
import cn.xjbpm.rule.repository.AiProviderRepository;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;
import java.util.stream.Collectors;

import static cn.xjbpm.rule.service.config.SysConfigKeys.*;

/**
 * 可热改配置键的静态注册表。
 * <p>
 * 只注册“每次调用时读取”的字段；启动期冻结项（CORS、站点根目录、知识库总开关、MCP 注册开关、
 * 密钥类配置等）不得出现在这里，否则页面会出现“保存成功但不生效”的假象。
 * 默认值不在此声明，启动时从属性 bean 采集 baseline。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
@Component
public class SysConfigRegistry {

    private final List<SysConfigKey> keys;

    private final Map<String, SysConfigKey> keyIndex;

    public SysConfigRegistry(RuleServiceProperties service,
                             AuthProperties auth,
                             SiteProperties site,
                             KnowledgeProperties knowledge,
                             McpServerProperties mcp,
                             DynamicUrlProperties dynamicUrl,
                             LlmProperties llm,
                             RuleDatasourceProperties datasource,
                             RuleProperties rule,
                             ChannelProperties channel,
                             WeComAiBotProperties wecomAiBot,
                             PluginProperties plugin,
                             ExecutionProperties execution,
                             AiProviderRepository aiProviderRepository,
                             AiProviderModelRepository aiProviderModelRepository,
                             ObjectProvider<SysConfigContributor> contributors) {
        List<SysConfigKey> list = new ArrayList<>();

        // ---------- LLM 模型与配额 ----------
        list.add(intKey("service.llm.max-tokens-cap", "llm-quota",
                "单次输出上限（tokens）",
                "仅 AI 生成接口使用：客户端请求的 maxTokens 会被夹到该值；0 表示不限制。AgentX 聊天不读取",
                0, 1_000_000,
                llm::getMaxTokensCap,
                value -> llm.setMaxTokensCap((Integer) value)));
        list.add(intKey("service.llm.default-max-tokens", "llm-quota",
                "默认输出上限（tokens）",
                "仅 AI 生成接口使用：客户端未传 maxTokens 时使用；0 表示不传，交给提供方默认。AgentX 聊天不读取",
                0, 1_000_000,
                llm::getDefaultMaxTokens,
                value -> llm.setDefaultMaxTokens((Integer) value)));
        list.add(intKey("service.llm.vision-max-tokens", "llm-quota",
                "视觉理解输出上限（tokens）",
                "仅 vision_understand 工具读取；推理模型的思考内容也会占用该预算",
                1, 1_000_000,
                llm::getVisionMaxTokens,
                value -> llm.setVisionMaxTokens((Integer) value)));
        list.add(csvKey("service.llm.allowed-models", "llm-quota",
                "允许调用的模型白名单",
                "留空表示所有已启用模型；下拉只列出已启用模型，也可直接输入 model 或 providerId/model",
                modelOptions(aiProviderRepository, aiProviderModelRepository),
                llm::getAllowedModels,
                csvApplier(llm::setAllowedModels)));
        list.add(intKey("service.llm.per-user-concurrent-chats", "llm-quota",
                "每用户并发聊天数",
                "同一用户同时进行的聊天流；0 表示不限制，建议 3",
                0, 100,
                llm::getPerUserConcurrentChats,
                value -> llm.setPerUserConcurrentChats((Integer) value)));
        list.add(intKey("service.llm.per-user-concurrent-automations", "llm-quota",
                "每用户并发自动化数",
                "同一用户同时运行的自动化；0 表示不限制，建议 1",
                0, 100,
                llm::getPerUserConcurrentAutomations,
                value -> llm.setPerUserConcurrentAutomations((Integer) value)));
        list.add(longKey("service.llm.daily-token-budget", "llm-quota",
                "每用户每日 token 预算",
                "按 usage-timezone 切日；0 表示不限制",
                0L, 1_000_000_000_000L,
                llm::getDailyTokenBudget,
                value -> llm.setDailyTokenBudget((Long) value)));
        list.add(longKey("service.llm.daily-request-budget", "llm-quota",
                "每用户每日请求数预算",
                "每次 LLM 调用计一次；0 表示不限制",
                0L, 1_000_000_000L,
                llm::getDailyRequestBudget,
                value -> llm.setDailyRequestBudget((Long) value)));
        list.add(stringKey("service.llm.usage-timezone", "llm-quota",
                "用量日切时区",
                "高风险：修改后“当天”按新时区重新切分，可能出现额度跳变",
                SysConfigRegistry::timezoneOptions,
                llm::getUsageTimezone,
                value -> llm.setUsageTimezone((String) value)));
        list.add(intKey("service.llm.usage-ledger-retention-days", "llm-quota",
                "用量明细保留天数",
                "超过后由每日清理任务删除",
                1, 3_650,
                llm::getUsageLedgerRetentionDays,
                value -> llm.setUsageLedgerRetentionDays((Integer) value)));
        list.add(intKey("service.llm.usage-daily-retention-days", "llm-quota",
                "用量日汇总保留天数",
                "超过后由每日清理任务删除",
                1, 3_650,
                llm::getUsageDailyRetentionDays,
                value -> llm.setUsageDailyRetentionDays((Integer) value)));
        list.add(intKey("service.llm.usage-flush-interval-ms", "llm-quota",
                "用量落盘间隔（毫秒）",
                "write-behind 的最大滞后；1 秒 tick 内按该间隔触发",
                200, 10_000,
                llm::getUsageFlushIntervalMs,
                value -> llm.setUsageFlushIntervalMs((Integer) value)));
        list.add(intKey("service.llm.usage-flush-batch-size", "llm-quota",
                "用量单批落盘条数",
                "累计到该条数时立即触发一次落盘",
                1, 2_000,
                llm::getUsageFlushBatchSize,
                value -> llm.setUsageFlushBatchSize((Integer) value)));
        list.add(intKey("service.llm.usage-queue-capacity", "llm-quota",
                "用量待落盘队列上限",
                "队列满时同步落盘一次；超过后丢弃最旧记录并记 ERROR",
                100, 100_000,
                llm::getUsageQueueCapacity,
                value -> llm.setUsageQueueCapacity((Integer) value)));

        // ---------- LLM 超时 ----------
        list.add(intKey("service.llm.connect-timeout-seconds", "llm-runtime",
                "连接建立超时（秒）",
                "仅 AI 生成与 vision_understand 使用的旧客户端：修改后重建 HttpClient 生效，已建立的请求不受影响",
                1, 120,
                llm::getConnectTimeoutSeconds,
                value -> llm.setConnectTimeoutSeconds((Integer) value)));
        list.add(intKey("service.llm.request-timeout-seconds", "llm-runtime",
                "请求超时（秒）",
                "AI 生成 SSE 存活时间按该值 +30 秒；同时是旧客户端非流式调用的默认超时",
                5, 900,
                llm::getRequestTimeoutSeconds,
                value -> llm.setRequestTimeoutSeconds((Integer) value)));
        list.add(intKey("service.llm.internal-request-timeout-seconds", "llm-runtime",
                "内部调用超时（秒）",
                "仅 vision_understand 等旧客户端内部非流式调用使用",
                5, 600,
                llm::getInternalRequestTimeoutSeconds,
                value -> llm.setInternalRequestTimeoutSeconds((Integer) value)));

        // ---------- 认证 ----------
        list.add(intKey("rule.auth.login-failure-limit", "auth",
                "登录失败阈值",
                "同一 IP 达到该次数后直接拒绝；账号达到后改为验证码 + 递增延迟，不会锁死正确密码",
                1, 100,
                auth::getLoginFailureLimit,
                value -> auth.setLoginFailureLimit((Integer) value)));
        list.add(intKey("rule.auth.login-failure-window-minutes", "auth",
                "登录失败计数窗口（分钟）",
                "超过窗口后失败计数自动失效",
                1, 1_440,
                auth::getLoginFailureWindowMinutes,
                value -> auth.setLoginFailureWindowMinutes((Integer) value)));
        list.add(enumKey("rule.auth.captcha-mode", "auth",
                "验证码触发模式",
                "after-failures 连续失败后要求，比 always 对正常用户更友好",
                List.of(AuthProperties.CAPTCHA_ALWAYS, AuthProperties.CAPTCHA_AFTER_FAILURES, AuthProperties.CAPTCHA_OFF),
                () -> List.of(
                        new SysConfigOption("始终要求", AuthProperties.CAPTCHA_ALWAYS),
                        new SysConfigOption("连续失败后要求", AuthProperties.CAPTCHA_AFTER_FAILURES),
                        new SysConfigOption("关闭验证码", AuthProperties.CAPTCHA_OFF)),
                auth::getCaptchaMode,
                value -> auth.setCaptchaMode((String) value)));
        list.add(intKey("rule.auth.captcha-after-failures", "auth",
                "失败多少次后要求验证码",
                "仅在验证码模式为 after-failures 时生效",
                1, 100,
                auth::getCaptchaAfterFailures,
                value -> auth.setCaptchaAfterFailures((Integer) value)));
        list.add(intKey("rule.auth.captcha-ttl-seconds", "auth",
                "验证码有效期（秒）",
                "验证码签发后可用于登录的时间",
                10, 600,
                auth::getCaptchaTtlSeconds,
                value -> auth.setCaptchaTtlSeconds((Integer) value)));
        list.add(intKey("rule.auth.password-min-length", "auth",
                "密码最小长度",
                "新建账号、修改密码时校验；同时受内置下限 8 约束",
                8, 128,
                auth::getPasswordMinLength,
                value -> auth.setPasswordMinLength((Integer) value)));
        list.add(booleanKey("rule.auth.force-password-change-on-first-login", "auth",
                "第一次登录是否强制要求修改密码",
                "关闭后，已标记待改密的账号也立即放行；重新开启后仍未改密的账号会再次被拦截",
                auth::isForcePasswordChangeOnFirstLogin,
                value -> auth.setForcePasswordChangeOnFirstLogin((Boolean) value)));
        list.add(intKey("service.jwt-access-expire-minutes", "auth",
                "访问令牌有效期（分钟）",
                "只影响新签发的令牌，已签发令牌按原有效期到期",
                1, 10_080,
                service::getJwtAccessExpireMinutes,
                value -> service.setJwtAccessExpireMinutes((Integer) value)));
        list.add(intKey("service.jwt-refresh-expire-minutes", "auth",
                "刷新令牌有效期（分钟）",
                "只影响新签发的刷新令牌，已签发令牌按原有效期到期",
                1, 525_600,
                service::getJwtRefreshExpireMinutes,
                value -> service.setJwtRefreshExpireMinutes((Integer) value)));

        // ---------- 文件 ----------
        list.add(intKey("service.attachment-access-code-ttl-hours", "files",
                "附件访问码有效期（小时）",
                "0 表示不过期，兼容既有分享链接",
                0, 8_760,
                service::getAttachmentAccessCodeTtlHours,
                value -> service.setAttachmentAccessCodeTtlHours((Integer) value)));
        list.add(intKey("service.attachment-access-rate-limit-per-minute", "files",
                "附件访问码限流（次/分钟/IP）",
                "超过后返回 429，防止访问码被暴力枚举",
                1, 600,
                service::getAttachmentAccessRateLimitPerMinute,
                value -> service.setAttachmentAccessRateLimitPerMinute((Integer) value)));
        list.add(intKey("service.chat-max-files-per-session", "files",
                "单会话附件数量上限",
                "含用户上传与 AI 生成文件；0 表示不限制，防止单个会话把磁盘写满",
                0, 100_000,
                service::getChatMaxFilesPerSession,
                value -> service.setChatMaxFilesPerSession((Integer) value)));
        list.add(intKey("service.chat-max-total-size-mb", "files",
                "单会话附件总大小上限（MB）",
                "含用户上传与 AI 生成文件；0 表示不限制",
                0, 1_048_576,
                service::getChatMaxTotalSizeMb,
                value -> service.setChatMaxTotalSizeMb((Integer) value)));

        // ---------- 网页缓存 ----------
        list.add(intKey("service.web-cache-ttl-hours", "web-cache",
                "网页缓存有效期（小时）",
                "抓取结果在缓存中的存活时间",
                1, 8_760,
                service::getWebCacheTtlHours,
                value -> service.setWebCacheTtlHours((Integer) value)));
        list.add(intKey("service.web-cache-retention-days", "web-cache",
                "网页缓存保留天数",
                "过期缓存记录的清理周期",
                1, 3_650,
                service::getWebCacheRetentionDays,
                value -> service.setWebCacheRetentionDays((Integer) value)));
        list.add(intKey("service.web-cache-max-size-mb", "web-cache",
                "网页缓存容量上限（MB）",
                "超过后按访问时间淘汰",
                1, 10_240,
                service::getWebCacheMaxSizeMb,
                value -> service.setWebCacheMaxSizeMb((Integer) value)));

        // ---------- 自动化 ----------
        list.add(intKey("service.automation-running-timeout-minutes", "automation",
                "自动化运行超时（分钟）",
                "RUNNING 超过该时长视为进程中断，下次触发时标记失败并允许重新抢占",
                1, 10_080,
                service::getAutomationRunningTimeoutMinutes,
                value -> service.setAutomationRunningTimeoutMinutes((Integer) value)));
        list.add(intKey("service.automation-skipped-retention-days", "automation",
                "自动化跳过记录保留天数",
                "超过后在下次并发跳过时清理，避免记录无限增长",
                1, 3_650,
                service::getAutomationSkippedRetentionDays,
                value -> service.setAutomationSkippedRetentionDays((Integer) value)));

        // ---------- 通用 ----------
        list.add(stringKey("rule.baseUrl", "general",
                "对外基础地址（baseUrl）",
                "生成附件下载、站点入口与表单提交的绝对地址；留空=恢复部署默认（application.yml 的 RULE_BASE_URL）",
                rule::getBaseUrl,
                value -> rule.setBaseUrl((String) value)));

        // ---------- IM 通道 ----------
        list.add(intKey("rule.channel.pairing-ttl-hours", "channel",
                "配对码有效期（小时）",
                "用户完成通道绑定的有效期；过期后需重新获取配对码",
                1, 8_760,
                channel::getPairingTtlHours,
                value -> channel.setPairingTtlHours(((Number) value).intValue())));
        list.add(intKey("rule.channel.turn-stale-after-minutes", "channel",
                "会话轮次占位失效（分钟）",
                "超过该时间视为上一轮泄漏，允许新消息接管会话",
                1, 1_440,
                channel::getTurnStaleAfterMinutes,
                value -> channel.setTurnStaleAfterMinutes(((Number) value).intValue())));
        list.add(stringKey("rule.channel.placeholder-text", "channel",
                "本轮占位文案",
                "IM 侧收到消息后先回一帧的提示语，会留在聊天记录里",
                channel::getPlaceholderText,
                value -> channel.setPlaceholderText((String) value)));
        list.add(booleanKey("rule.channel.echo-mode", "channel",
                "联调回声模式",
                "开启后只回「收到: …」，不跑规则流与智能助手，便于单独验证收发链路",
                channel::isEchoMode,
                value -> channel.setEchoMode((Boolean) value)));
        list.add(intKey("rule.channel.wecom-aibot.heartbeat-seconds", "channel",
                "企微机器人心跳间隔（秒）",
                "官方建议 30s；订阅成功后勿频繁请求，否则触发频率限制",
                5, 600,
                wecomAiBot::getHeartbeatSeconds,
                value -> wecomAiBot.setHeartbeatSeconds(((Number) value).intValue())));
        list.add(intKey("rule.channel.wecom-aibot.connect-timeout-seconds", "channel",
                "企微机器人建连超时（秒）",
                "建立长连接的超时时间",
                1, 120,
                wecomAiBot::getConnectTimeoutSeconds,
                value -> wecomAiBot.setConnectTimeoutSeconds(((Number) value).intValue())));
        list.add(intKey("rule.channel.wecom-aibot.send-timeout-seconds", "channel",
                "企微机器人单帧发送超时（秒）",
                "超时只让当前帧失败，不触发重连",
                1, 120,
                wecomAiBot::getSendTimeoutSeconds,
                value -> wecomAiBot.setSendTimeoutSeconds(((Number) value).intValue())));
        list.add(intKey("rule.channel.wecom-aibot.reconnect-initial-seconds", "channel",
                "企微机器人重连起始间隔（秒）",
                "重连退避起始值，每次失败翻倍，直到重连最大间隔",
                1, 300,
                wecomAiBot::getReconnectInitialSeconds,
                value -> wecomAiBot.setReconnectInitialSeconds(((Number) value).intValue())));
        list.add(intKey("rule.channel.wecom-aibot.reconnect-max-seconds", "channel",
                "企微机器人重连最大间隔（秒）",
                "重连退避的上限",
                1, 3_600,
                wecomAiBot::getReconnectMaxSeconds,
                value -> wecomAiBot.setReconnectMaxSeconds(((Number) value).intValue())));
        list.add(intKey("rule.channel.wecom-aibot.stream-window-seconds", "channel",
                "企微机器人流式气泡窗口（秒）",
                "从本轮首帧流式内容算起；超时后改用主动推送，避免用户停留在「正在思考…」",
                30, 3_600,
                wecomAiBot::getStreamWindowSeconds,
                value -> wecomAiBot.setStreamWindowSeconds(((Number) value).intValue())));
        list.add(intKey("rule.channel.wecom-aibot.max-markdown-bytes", "channel",
                "企微机器人单条 markdown 字节上限",
                "企微按 UTF-8 字节限制（约 4096），中文按 3 字节计，需留余量给标题与围栏",
                100, 4_096,
                wecomAiBot::getMaxMarkdownBytes,
                value -> wecomAiBot.setMaxMarkdownBytes(((Number) value).intValue())));

        // ---------- 站点 ----------
        list.add(intKey("rule.site.max-file-size-kb", "site",
                "站点单文件大小上限（KB）",
                "文本类文件的写入上限",
                1, 102_400,
                site::getMaxFileSizeKb,
                value -> site.setMaxFileSizeKb((Integer) value)));
        list.add(intKey("rule.site.max-files-per-site", "site",
                "单站点文件数量上限",
                "防止 AI 反复生成把目录撑爆",
                1, 100_000,
                site::getMaxFilesPerSite,
                value -> site.setMaxFilesPerSite((Integer) value)));
        list.add(intKey("rule.site.max-total-size-mb", "site",
                "单站点总大小上限（MB）",
                "按站点目录汇总",
                1, 102_400,
                site::getMaxTotalSizeMb,
                value -> site.setMaxTotalSizeMb((Integer) value)));
        list.add(intKey("rule.site.max-sites-per-user", "site",
                "单用户站点数量上限",
                "管理员不受限，用于防止被盗 Token 或提示注入无限建站",
                1, 10_000,
                site::getMaxSitesPerUser,
                value -> site.setMaxSitesPerUser((Integer) value)));
        list.add(intKey("rule.site.max-user-total-size-mb", "site",
                "单用户站点总大小上限（MB）",
                "按归属汇总，防止多个站点各写满单站上限",
                1, 1_048_576,
                site::getMaxUserTotalSizeMb,
                value -> site.setMaxUserTotalSizeMb((Integer) value)));
        list.add(intKey("rule.site.max-rows-per-form", "site",
                "单个表单最多行数",
                "站点数据收集的行数兜底",
                1, 10_000_000,
                site::getMaxRowsPerForm,
                value -> site.setMaxRowsPerForm((Integer) value)));
        list.add(intKey("rule.site.max-db-size-mb", "site",
                "单站点数据库体积上限（MB）",
                "超过后拒绝写入",
                1, 102_400,
                site::getMaxDbSizeMb,
                value -> site.setMaxDbSizeMb((Integer) value)));
        list.add(intKey("rule.site.submit-per-hour-per-ip", "site",
                "单 IP 每小时提交上限",
                "表单未显式声明时的默认值",
                1, 1_000_000,
                site::getSubmitPerHourPerIp,
                value -> site.setSubmitPerHourPerIp((Integer) value)));
        list.add(intKey("rule.site.submit-per-hour-per-site", "site",
                "单站点每小时提交上限",
                "防止站点被当成免费问卷靶子",
                1, 10_000_000,
                site::getSubmitPerHourPerSite,
                value -> site.setSubmitPerHourPerSite((Integer) value)));
        list.add(intKey("rule.site.max-field-value-length", "site",
                "表单单字段长度上限",
                "表单定义里写更大也不生效，公开接口必须有自己的天花板",
                1, 1_000_000,
                site::getMaxFieldValueLength,
                value -> site.setMaxFieldValueLength((Integer) value)));
        list.add(intKey("rule.site.max-submit-body-kb", "site",
                "表单提交请求体上限（KB）",
                "先于解析生效，收表单用不到大文本",
                1, 10_240,
                site::getMaxSubmitBodyKb,
                value -> site.setMaxSubmitBodyKb((Integer) value)));
        list.add(intKey("rule.site.trash-keep-days", "site",
                "站点回收站保留天数",
                "超期后由定时任务物理删除",
                1, 3_650,
                site::getTrashKeepDays,
                value -> site.setTrashKeepDays((Integer) value)));
        list.add(intKey("rule.site.cache-seconds", "site",
                "站点静态资源缓存时间（秒）",
                "0 表示不缓存；HTML 始终 no-cache",
                0, 31_536_000,
                site::getCacheSeconds,
                value -> site.setCacheSeconds((Integer) value)));
        list.add(intKey("rule.site.cookie-max-age-days", "site",
                "访问码解锁 Cookie 有效期（天）",
                "站点门禁通过后保持解锁的时长",
                1, 3_650,
                site::getCookieMaxAgeDays,
                value -> site.setCookieMaxAgeDays((Integer) value)));
        list.add(booleanKey("rule.site.sandbox", "site",
                "站点响应注入 CSP sandbox",
                "开启后站点脚本运行在 opaque origin 中，无法读取管理台 localStorage 凭证",
                site::isSandbox,
                value -> site.setSandbox((Boolean) value)));
        list.add(intKey("rule.site.max-asset-size-kb", "site",
                "站点素材单文件上限（KB）",
                "仅管理端上传素材时校验；AI 写入二进制按图片/视频/音频/字体的分类型上限校验",
                1, 102_400,
                site::getMaxAssetSizeKb,
                value -> site.setMaxAssetSizeKb((Integer) value)));
        list.add(intKey("rule.site.max-image-size-kb", "site",
                "站点单张图片大小上限（KB）",
                "按扩展名判定的图片二进制写入上限；超过则拒绝",
                1, 1_048_576,
                site::getMaxImageSizeKb,
                value -> site.setMaxImageSizeKb((Integer) value)));
        list.add(intKey("rule.site.max-video-size-kb", "site",
                "站点单个视频大小上限（KB）",
                "按扩展名判定的视频二进制写入上限",
                1, 1_048_576,
                site::getMaxVideoSizeKb,
                value -> site.setMaxVideoSizeKb((Integer) value)));
        list.add(intKey("rule.site.max-audio-size-kb", "site",
                "站点单个音频大小上限（KB）",
                "按扩展名判定的音频二进制写入上限",
                1, 1_048_576,
                site::getMaxAudioSizeKb,
                value -> site.setMaxAudioSizeKb((Integer) value)));
        list.add(intKey("rule.site.max-font-size-kb", "site",
                "站点单个字体大小上限（KB）",
                "按扩展名判定的字体二进制写入上限",
                1, 1_048_576,
                site::getMaxFontSizeKb,
                value -> site.setMaxFontSizeKb((Integer) value)));
        list.add(csvKey("rule.site.allowed-extensions", "site",
                "站点允许托管/写入的文件类型",
                "安全相关：改错会让管理台或站点资源被拒绝。小写扩展名、不含点，逗号分隔",
                site::getAllowedExtensions,
                csvApplier(site::setAllowedExtensions)));
        list.add(csvKey("rule.site.asset-extensions", "site",
                "站点素材可上传的二进制类型",
                "必须是允许托管类型的子集，逗号分隔",
                site::getAssetExtensions,
                csvApplier(site::setAssetExtensions)));
        list.add(intKey("rule.site.db-max-pools", "site",
                "站点数据库连接池数量上限",
                "超过后按空闲时间回收最久未用的池，防止连接与线程无限累积",
                1, 1_000,
                site::getDbMaxPools,
                value -> site.setDbMaxPools((Integer) value)));
        list.add(intKey("rule.site.db-idle-minutes", "site",
                "站点数据库连接池空闲回收（分钟）",
                "超过该时间未被借用且无活动连接的池会被关闭，下次访问时重建",
                1, 1_440,
                site::getDbIdleMinutes,
                value -> site.setDbIdleMinutes((Integer) value)));
        list.add(longKey("rule.site.max-image-pixels", "site",
                "图片处理最大像素数",
                "宽 × 高超过该值时跳过缩放/压缩，原样存储；防止小体积大尺寸图片解码时打满堆",
                10_000L, 1_000_000_000L,
                site::getMaxImagePixels,
                value -> site.setMaxImagePixels((Long) value)));
        list.add(intKey("rule.site.default-image-quality", "site",
                "图片处理默认质量",
                "站点素材压缩时的默认 JPEG 质量",
                1, 100,
                site::getDefaultImageQuality,
                value -> site.setDefaultImageQuality((Integer) value)));
        list.add(booleanKey("rule.site.data-enabled", "site",
                "站点数据收集总开关",
                "关闭后表单提交接口一律 404，静态托管不受影响；出问题时可不发版直接关闭",
                site::isDataEnabled,
                value -> site.setDataEnabled((Boolean) value)));

        // ---------- 知识库 ----------
        list.add(decimalKey("rule.knowledge.search.min-vector-score", "knowledge",
                "知识库检索最低余弦分",
                "检索未显式传 minScore 时使用；低于该值的结果不返回，调低放宽召回、调高更严格",
                BigDecimal.ZERO, BigDecimal.ONE,
                () -> knowledge.getSearch().getMinVectorScore(),
                value -> knowledge.getSearch().setMinVectorScore(((BigDecimal) value).doubleValue())));
        list.add(intKey("rule.knowledge.search.top-k", "knowledge",
                "知识库默认返回条数",
                "Agent 未显式指定 topK 时使用",
                1, 100,
                () -> knowledge.getSearch().getTopK(),
                value -> knowledge.getSearch().setTopK((Integer) value)));
        list.add(decimalKey("rule.knowledge.search.score-floor", "knowledge",
                "知识库检索分数下限",
                "Agent 现场传 minScore 时的最低允许值，防止把整库内容倒出来",
                BigDecimal.ZERO, BigDecimal.ONE,
                () -> knowledge.getSearch().getScoreFloor(),
                value -> knowledge.getSearch().setScoreFloor(((BigDecimal) value).doubleValue())));
        list.add(booleanKey("rule.knowledge.vector-cache.enabled", "knowledge",
                "知识库向量缓存开关",
                "关闭后每次检索都走流式扫描；内存紧张时可关",
                () -> knowledge.getVectorCache().isEnabled(),
                value -> knowledge.getVectorCache().setEnabled((Boolean) value)));
        list.add(longKey("rule.knowledge.vector-cache.max-mb", "knowledge",
                "知识库向量缓存上限（MB）",
                "按 4 × 维度 + 64 估算单条占用，超限后按访问时间淘汰",
                1L, 4_096L,
                () -> knowledge.getVectorCache().getMaxMb(),
                value -> knowledge.getVectorCache().setMaxMb((Long) value)));
        list.add(longKey("rule.knowledge.vector-cache.expire-minutes", "knowledge",
                "知识库向量缓存过期（分钟）",
                "最后一次访问后超过该时间即淘汰",
                1L, 10_080L,
                () -> knowledge.getVectorCache().getExpireMinutes(),
                value -> knowledge.getVectorCache().setExpireMinutes((Long) value)));
        list.add(intKey("rule.knowledge.persist-retries", "knowledge",
                "分块落库重试次数",
                "整篇回滚后的重试次数（不含首次）；数据库短暂不可用时不至于整篇作废",
                0, 10,
                knowledge::getPersistRetries,
                value -> knowledge.setPersistRetries((Integer) value)));
        list.add(intKey("rule.knowledge.retry-backoff-ms", "knowledge",
                "分块落库重试间隔（毫秒）",
                "第 N 次重试等待 N × 该值",
                0, 10_000,
                knowledge::getRetryBackoffMs,
                value -> knowledge.setRetryBackoffMs((Integer) value)));
        list.add(booleanKey("rule.knowledge.recovery.enabled", "knowledge",
                "文档处理补偿开关",
                "启动时是否把上次进程遗留的处理中任务退回排队；修改后下次启动生效",
                () -> knowledge.getRecovery().isEnabled(),
                value -> knowledge.getRecovery().setEnabled((Boolean) value)));

        // ---------- MCP ----------
        list.add(booleanKey("rule.mcp.expose-variables", "mcp",
                "MCP 日志工具返回请求/响应变量",
                "关闭时只返回执行状态，避免把业务数据暴露给外部调用方",
                mcp::isExposeVariables,
                value -> mcp.setExposeVariables((Boolean) value)));
        list.add(booleanKey("rule.mcp.heartbeat.enabled", "mcp",
                "外部 MCP 心跳探活开关",
                "关闭后不再周期探活/自动重连；已连接会话不受影响",
                () -> mcp.getHeartbeat().isEnabled(),
                value -> mcp.getHeartbeat().setEnabled((Boolean) value)));
        list.add(intKey("rule.mcp.breaker-threshold", "mcp",
                "外部 MCP 熔断阈值",
                "连续执行失败达到该次数后熔断该服务器",
                1, 100,
                mcp::getBreakerThreshold,
                value -> mcp.setBreakerThreshold((Integer) value)));
        list.add(intKey("rule.mcp.breaker-seconds", "mcp",
                "外部 MCP 熔断时长（秒）",
                "熔断期间工具调用直接失败，不再等网络超时；探活成功会提前恢复",
                1, 3_600,
                mcp::getBreakerSeconds,
                value -> mcp.setBreakerSeconds((Integer) value)));

        // ---------- 动态 URL ----------
        list.add(booleanKey("rule.dynamic-url.allow-public", "dynamic-url",
                "允许创建完全公开的动态 URL",
                "高风险开关：开启后新建映射可以不配置任何认证，请确认访问面可控",
                dynamicUrl::isAllowPublic,
                value -> dynamicUrl.setAllowPublic((Boolean) value)));

        // ---------- 插件执行 ----------
        list.add(intKey("rule.plugin.execute-timeout-seconds", "plugin",
                "插件单次执行超时（秒）",
                "超时后强杀 worker；同时是 watchdog 等待时间的基数",
                1, 900,
                plugin::getExecuteTimeoutSeconds,
                value -> plugin.setExecuteTimeoutSeconds((Integer) value)));
        list.add(intKey("rule.plugin.max-concurrent-per-plugin", "plugin",
                "单插件并发调用上限",
                "超出后排队；防止单个插件占满执行线程",
                1, 64,
                plugin::getMaxConcurrentPerPlugin,
                value -> plugin.setMaxConcurrentPerPlugin((Integer) value)));
        list.add(intKey("rule.plugin.breaker-threshold", "plugin",
                "插件熔断阈值",
                "连续超时达到该次数后暂停调用",
                1, 100,
                plugin::getBreakerThreshold,
                value -> plugin.setBreakerThreshold((Integer) value)));
        list.add(intKey("rule.plugin.breaker-seconds", "plugin",
                "插件熔断时长（秒）",
                "熔断期间该插件的调用直接返回错误",
                1, 3_600,
                plugin::getBreakerSeconds,
                value -> plugin.setBreakerSeconds((Integer) value)));
        list.add(intKey("rule.plugin.zip-max-entries", "plugin",
                "插件 ZIP 条目数上限",
                "防止上传包含海量条目的压缩包",
                1, 10_000,
                plugin::getZipMaxEntries,
                value -> plugin.setZipMaxEntries((Integer) value)));
        list.add(intKey("rule.plugin.zip-max-total-kb", "plugin",
                "插件 ZIP 解压总大小上限（KB）",
                "解压后所有条目合计大小上限",
                1, 1_048_576,
                plugin::getZipMaxTotalKb,
                value -> plugin.setZipMaxTotalKb((Integer) value)));
        list.add(intKey("rule.plugin.zip-max-entry-kb", "plugin",
                "插件 ZIP 单条目上限（KB）",
                "插件里只有源码和 JSON，通常用不到大文件",
                1, 1_048_576,
                plugin::getZipMaxEntryKb,
                value -> plugin.setZipMaxEntryKb((Integer) value)));
        list.add(intKey("rule.plugin.zip-max-ratio", "plugin",
                "插件 ZIP 解压比上限",
                "声明 1MB 以上的条目，解压后体积不得超过压缩体积的该倍数",
                1, 10_000,
                plugin::getZipMaxRatio,
                value -> plugin.setZipMaxRatio((Integer) value)));
        list.add(intKey("rule.plugin.worker-idle-seconds", "plugin",
                "插件 worker 空闲回收（秒）",
                "空闲超过该时间的 worker 会被销毁，下次调用时重建",
                0, 86_400,
                () -> (int) plugin.getWorkerIdleSeconds(),
                value -> plugin.setWorkerIdleSeconds((Integer) value)));
        list.add(intKey("rule.plugin.worker-max-requests", "plugin",
                "插件 worker 最大请求数",
                "单个 worker 服务该次数后重建，兜住插件静态状态与内存泄漏；0 表示不限制",
                0, 100_000,
                plugin::getWorkerMaxRequests,
                value -> plugin.setWorkerMaxRequests((Integer) value)));

        // ---------- 外部触发策略 ----------
        list.add(enumKey("rule.execution.node-access", "execution",
                "外部触发节点策略",
                "RESTRICTED 只允许白名单节点；ALLOWLIST 允许指定流程绕过；UNRESTRICTED 不限制（仅限完全可信部署）",
                List.of(
                        ExecutionProperties.NodeAccessMode.RESTRICTED.name(),
                        ExecutionProperties.NodeAccessMode.ALLOWLIST.name(),
                        ExecutionProperties.NodeAccessMode.UNRESTRICTED.name()),
                () -> List.of(
                        new SysConfigOption("仅白名单节点", ExecutionProperties.NodeAccessMode.RESTRICTED.name()),
                        new SysConfigOption("允许指定流程绕过", ExecutionProperties.NodeAccessMode.ALLOWLIST.name()),
                        new SysConfigOption("不限制（高风险）", ExecutionProperties.NodeAccessMode.UNRESTRICTED.name())),
                () -> execution.getNodeAccess().name(),
                value -> execution.setNodeAccess(
                        ExecutionProperties.NodeAccessMode.valueOf((String) value))));
        list.add(csvKey("rule.execution.allowlist", "execution",
                "允许绕过节点限制的流程 key",
                "仅在 ALLOWLIST 模式下生效；逗号分隔",
                execution::getAllowlist,
                csvSetApplier(execution::setAllowlist)));

        // ---------- 数据源 ----------
        list.add(intKey("rule.datasource.pool-idle-minutes", "datasource",
                "连接池空闲回收（分钟）",
                "超过该时间未被使用且没有在途语句时关闭整池；执行中的连接不会被回收",
                1, 1_440,
                datasource::getPoolIdleMinutes,
                value -> datasource.setPoolIdleMinutes((Integer) value)));
        list.add(intKey("rule.datasource.idle-scan-seconds", "datasource",
                "空闲扫描间隔（秒）",
                "调度线程每 5 秒检查一次，达到该间隔才真正扫描；修改后下一次检查即生效",
                1, 3_600,
                datasource::getIdleScanSeconds,
                value -> datasource.setIdleScanSeconds((Integer) value)));
        list.add(intKey("rule.datasource.pool-max-size", "datasource",
                "单池最大连接数",
                "新建连接池时生效；修改后空闲池会被排空并按新值重建",
                1, 100,
                datasource::getPoolMaxSize,
                value -> datasource.setPoolMaxSize((Integer) value)));
        list.add(intKey("rule.datasource.pool-max-pools", "datasource",
                "连接池数量上限",
                "超过后按 LRU 淘汰空闲池，防止连接数失控",
                1, 1_000,
                datasource::getPoolMaxPools,
                value -> datasource.setPoolMaxPools((Integer) value)));
        list.add(intKey("rule.datasource.default-max-rows", "datasource",
                "默认返回行数",
                "AI 未指定 limit 时使用；保存连接与执行时都会按上限钳制",
                1, 1_000_000,
                datasource::getDefaultMaxRows,
                value -> datasource.setDefaultMaxRows((Integer) value)));
        list.add(intKey("rule.datasource.max-rows", "datasource",
                "返回行数上限",
                "任何请求的实际返回行数都不会超过该值",
                1, 10_000_000,
                datasource::getMaxRows,
                value -> datasource.setMaxRows((Integer) value)));
        list.add(intKey("rule.datasource.default-query-timeout-seconds", "datasource",
                "默认查询超时（秒）",
                "AI 未指定超时时使用",
                1, 3_600,
                datasource::getDefaultQueryTimeoutSeconds,
                value -> datasource.setDefaultQueryTimeoutSeconds((Integer) value)));
        list.add(intKey("rule.datasource.max-query-timeout-seconds", "datasource",
                "查询超时上限（秒）",
                "任何请求的实际超时都不会超过该值",
                1, 3_600,
                datasource::getMaxQueryTimeoutSeconds,
                value -> datasource.setMaxQueryTimeoutSeconds((Integer) value)));

        // 模块贡献的配置键按锚点插回原有位置，页面分组顺序不随模块拆分改变
        contributors.orderedStream().forEach(contributor -> {
            List<SysConfigKey> extra = contributor.contribute();
            String anchorKey = contributor.anchorKey();
            int index = anchorKey == null ? -1 : indexOf(list, anchorKey);
            if (index < 0) {
                list.addAll(extra);
            } else {
                list.addAll(index + 1, extra);
            }
        });

        for (int i = 0; i < list.size(); i++) {
            list.get(i).setSortOrder(i);
        }
        this.keys = List.copyOf(list);
        this.keyIndex = list.stream().collect(Collectors.toUnmodifiableMap(SysConfigKey::getKey, key -> key));
    }

    public List<SysConfigKey> keys() {
        return keys;
    }

    public SysConfigKey find(String key) {
        return keyIndex.get(key);
    }

    /**
     * 保存/删除入口使用：未知键直接拒绝，避免把拼写错误静默写进库
     */
    public SysConfigKey require(String key) {
        SysConfigKey configKey = keyIndex.get(key);
        if (configKey == null) {
            throw new IllegalArgumentException("未知配置键: " + key);
        }
        return configKey;
    }

    private static int indexOf(List<SysConfigKey> keys, String key) {
        for (int i = 0; i < keys.size(); i++) {
            if (keys.get(i).getKey().equals(key)) {
                return i;
            }
        }
        return -1;
    }

    /**
     * 只列出已启用提供方下的已启用对话模型；向量模型不参与 allowlist，避免误导
     */
    private static Supplier<List<SysConfigOption>> modelOptions(AiProviderRepository providerRepository,
                                                               AiProviderModelRepository modelRepository) {
        return () -> {
            Map<Long, String> providerNames = new LinkedHashMap<>();
            for (AiProviderRepository.EnabledProvider provider : providerRepository.findByEnabledTrueOrderByNameAscIdAsc()) {
                providerNames.put(provider.getId(), provider.getName());
            }
            List<SysConfigOption> options = new ArrayList<>();
            for (AiProviderModelRepository.EnabledModel model : modelRepository.findByEnabledTrueOrderByProviderIdAscIdAsc()) {
                String providerName = providerNames.get(model.getProviderId());
                if (providerName == null || "EMBEDDING".equalsIgnoreCase(model.getPurpose())) {
                    continue;
                }
                String modelId = model.getModelId();
                String alias = model.getAlias();
                String label = alias == null || alias.isBlank() || alias.equalsIgnoreCase(modelId)
                        ? providerName + " · " + modelId
                        : providerName + " · " + alias + " (" + modelId + ")";
                options.add(new SysConfigOption(label, model.getProviderId() + "/" + modelId));
            }
            return options;
        };
    }

    private static List<SysConfigOption> timezoneOptions() {
        return TimezoneOptionsHolder.OPTIONS;
    }

    private static List<SysConfigOption> buildTimezoneOptions() {
        Instant now = Instant.now();
        return ZoneId.getAvailableZoneIds().stream()
                .sorted()
                .map(id -> {
                    ZoneOffset offset = ZoneId.of(id).getRules().getStandardOffset(now);
                    String text = "Z".equals(offset.getId()) ? "UTC+00:00" : "UTC" + offset.getId();
                    return new SysConfigOption(id + " (" + text + ")", id);
                })
                .toList();
    }

    /**
     * 时区列表与系统无关，进程内算一次即可
     */
    private static final class TimezoneOptionsHolder {

        private static final List<SysConfigOption> OPTIONS = buildTimezoneOptions();
    }
}
