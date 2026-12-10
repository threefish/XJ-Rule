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

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

import java.nio.file.Path;

/**
 * 插件执行配置。
 * <p>
 * 执行超时、并发、熔断与 ZIP 解压限制属于运行期业务参数，可在系统配置页热改；
 * isolation / worker-java / worker-classpath / worker-probe 与宿主运行环境绑定，保持 YAML。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
@Data
@Component
@ConfigurationProperties(prefix = "rule.plugin")
public class PluginProperties {

    /**
     * 单次插件工具调用超时（秒）
     */
    private int executeTimeoutSeconds = 30;

    /**
     * 插件跨调用缓存根目录（启动期固定）
     */
    private String cacheDir = Path.of(System.getProperty("java.io.tmpdir"), "xj-rule-plugin-cache").toString();

    /**
     * 隔离模式：process=每次调用启动独立 worker JVM（默认）；in-jvm=仅开发/测试
     */
    private String isolation = "process";

    /**
     * 插件执行线程数
     */
    private int maxThreads = 8;

    /**
     * 插件执行排队上限
     */
    private int queueCapacity = 64;

    /**
     * 单插件并发执行上限
     */
    private int maxConcurrentPerPlugin = 2;

    /**
     * 连续失败多少次后熔断
     */
    private int breakerThreshold = 3;

    /**
     * 熔断时长（秒）
     */
    private int breakerSeconds = 60;

    /**
     * worker 进程年轻代堆上限（MB）
     */
    private int workerMaxHeapMb = 192;

    /**
     * worker 进程元空间上限（MB）
     */
    private int workerMaxMetaspaceMb = 64;

    /**
     * worker 单次输出上限（KB）
     */
    private int workerMaxOutputKb = 10240;

    /**
     * worker stderr 保留量（KB）
     */
    private int workerStderrKb = 4;

    /**
     * worker 启动宽限（秒）
     */
    private int workerStartGraceSeconds = 5;

    /**
     * 启动后探测一次 worker 是否可运行
     */
    private boolean workerProbe = true;

    /**
     * worker 使用的 java 可执行文件；为空时使用当前 JVM
     */
    private String workerJava = "";

    /**
     * worker 的 classpath；留空时自动识别 fat jar 并用 -jar 引导，配置后按 -cp 启动
     */
    private String workerClasspath = "";

    /**
     * 常驻 worker 池大小
     */
    private int poolSize = 4;

    /**
     * 常驻 worker 池最小空闲数
     */
    private int poolMinIdle = 1;

    /**
     * worker 空闲回收时间（秒）
     */
    private int workerIdleSeconds = 300;

    /**
     * worker 处理多少次请求后回收
     */
    private int workerMaxRequests = 500;

    /**
     * 上传 ZIP 的最大条目数
     */
    private int zipMaxEntries = 200;

    /**
     * 上传 ZIP 解压后的总大小上限（KB）
     */
    private int zipMaxTotalKb = 51200;

    /**
     * 上传 ZIP 单文件解压后的大小上限（KB）
     */
    private int zipMaxEntryKb = 5120;

    /**
     * 上传 ZIP 的最大压缩比
     */
    private int zipMaxRatio = 200;
}
