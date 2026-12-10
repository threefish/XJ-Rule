/**
 * Copyright 2025 threefish.
 * <p>
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 * <p>
 * http://www.apache.org/licenses/LICENSE-2.0
 */
package cn.xjbpm.rule.properties;

import cn.xjbpm.rule.constant.TimeFormats;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.context.annotation.Configuration;

import java.util.ArrayList;
import java.util.List;

/**
 * LLM 调用成本、配额与行为参数。
 * <p>
 * 该 bean 只是承载默认值：字段全部在 {@code SysConfigRegistry} 注册，运行期以
 * {@code rule_flow_sys_config} 中的覆盖值为准；YAML 中的 {@code service.llm.*}
 * 只在首次启动时导入配置表，之后改 YAML 不再生效，避免双份配置源。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
@Configuration
@ConfigurationProperties(prefix = "service.llm")
@Data
public class LlmProperties {

    // ---------- 成本与配额 ----------

    /**
     * 单次输出硬上限；0 表示不限制
     */
    private Integer maxTokensCap = 0;

    /**
     * 客户端未传 maxTokens 时的服务端默认；0 表示不传
     */
    private Integer defaultMaxTokens = 0;

    /**
     * 视觉理解的输出上限；推理模型的思考内容也会占用该预算
     */
    private Integer visionMaxTokens = 4096;

    /**
     * 允许调用的模型；空表示不限制。支持 {@code model} 或 {@code providerId/model}
     */
    private List<String> allowedModels = new ArrayList<>();

    /**
     * 每用户同时进行的聊天数；0 表示不限制
     */
    private Integer perUserConcurrentChats = 3;

    /**
     * 每用户同时运行的自动化数；0 表示不限制
     */
    private Integer perUserConcurrentAutomations = 0;

    /**
     * 每用户每日 token 预算；0 表示不限制
     */
    private Long dailyTokenBudget = 0L;

    /**
     * 每用户每日请求数预算；0 表示不限制
     */
    private Long dailyRequestBudget = 0L;

    /**
     * 日切时区
     */
    private String usageTimezone = TimeFormats.ZONE_ASIA_SHANGHAI;

    /**
     * 用量明细保留天数
     */
    private Integer usageLedgerRetentionDays = 90;

    /**
     * 用量日汇总保留天数
     */
    private Integer usageDailyRetentionDays = 730;

    /**
     * 用量 write-behind 落盘间隔
     */
    private Integer usageFlushIntervalMs = 2000;

    /**
     * 单次落盘最多条数
     */
    private Integer usageFlushBatchSize = 200;

    /**
     * 内存待落盘队列上限
     */
    private Integer usageQueueCapacity = 5000;

    // ---------- 调用行为 ----------

    /**
     * 连接建立超时（秒）；修改后重建 HttpClient 生效
     */
    private Integer connectTimeoutSeconds = 30;

    /**
     * 非流式请求默认超时（秒）
     */
    private Integer requestTimeoutSeconds = 120;

    /**
     * 内部非流式调用超时（秒）
     */
    private Integer internalRequestTimeoutSeconds = 60;

}
