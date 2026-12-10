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

import cn.xjbpm.rule.constant.ConfigKeys;
import lombok.Data;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/**
 * 知识库检索配置属性
 * <p>
 * 阈值必须是配置项：它既要用 /calibrate 的实测分布回填，也允许 Agent 现场用 minScore 放宽，
 * 写死在代码或提示词里都会互相漂移。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
@Data
@Slf4j
@Component
@ConfigurationProperties(prefix = ConfigKeys.KNOWLEDGE_PREFIX)
public class KnowledgeProperties {

    /**
     * 知识库功能总开关。关闭后不加载 Embedding 模型、知识库服务、检索工具，
     * 适用于内存受限的部署环境。Agent 记忆也会退化为无向量模式。
     */
    private boolean enabled = true;

    /**
     * 向量检索配置
     */
    private Search search = new Search();

    /**
     * 向量缓存配置
     */
    private VectorCache vectorCache = new VectorCache();

    /**
     * 文档处理队列配置
     */
    private Processing processing = new Processing();

    /**
     * 文档处理补偿配置
     */
    private Recovery recovery = new Recovery();

    /**
     * 分块落库失败整篇回滚后的重试次数
     */
    private int persistRetries = 2;

    /**
     * 落库重试间隔（毫秒）
     */
    private int retryBackoffMs = 500;

    /**
     * 文档处理队列参数
     */
    @Data
    public static class Processing {

        /**
         * 空闲时轮询间隔（毫秒）；存在待处理文档时处理完一条立即继续
         */
        private long pollIntervalMs = 2000;

        /**
         * 处理线程数。默认 1 保证同一时刻只有一个文档做解析与向量化；
         * 增大可提高吞吐，但会叠加 CPU 峰值
         */
        private int concurrency = 1;
    }

    /**
     * 文档处理补偿参数
     */
    @Data
    public static class Recovery {

        /**
         * 启动时是否把上次进程遗留的 PROCESSING 退回 PENDING
         */
        private boolean enabled = true;
    }

    /**
     * 向量检索参数
     */
    @Data
    public static class Search {

        /**
         * 向量余弦达标线，低于此值的结果不返回。
         * 0.30 与改造前生效的检索行为一致；生产真实提问样本到位后（plan.md P6）用 /calibrate 上收。
         */
        private double minVectorScore = 0.30;

        /**
         * 默认返回条数
         */
        private int topK = 5;

        /**
         * Agent 现场传 minScore 时的下限，防止把整库内容倒出来
         */
        private double scoreFloor = 0.25;
    }

    /**
     * 知识库向量缓存参数
     */
    @Data
    public static class VectorCache {

        /**
         * 是否启用缓存；关闭后每次检索都走流式扫描
         */
        private boolean enabled = true;

        /**
         * 缓存总字节上限（MB），按 4 * 维度 + 64 估算单条占用
         */
        private long maxMb = 64;

        /**
         * 最后一次访问后的过期时间（分钟）
         */
        private long expireMinutes = 30;
    }
}
