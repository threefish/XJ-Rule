/**
 * Copyright 2025 threefish.
 * <p>
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 * <p>
 * http://www.apache.org/licenses/LICENSE-2.0
 */
package cn.xjbpm.rule.mcp.config;

import cn.xjbpm.rule.constant.ConfigKeys;
import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/**
 * MCP Server 配置属性
 *
 * @author 黄川 huchuc@vip.qq.com
 */
@Data
@Component
@ConfigurationProperties(prefix = ConfigKeys.MCP_PREFIX)
public class McpServerProperties {

    /**
     * 是否启用 MCP Server
     */
    private boolean enabled = true;

    /**
     * 是否暴露规则流执行类 Tool（高危操作）
     */
    private boolean executeEnabled = true;

    /**
     * 是否在日志 Tool 中暴露请求/响应变量
     */
    private boolean exposeVariables = false;

    /**
     * 是否允许匿名访问 MCP 控制面。
     * <p>
     * 默认 false。认证凭证统一来自「服务授权」中勾选了「允许 MCP」的 API Key，
     * 客户端通过 {@code X-API-Key} 请求头或 {@code Authorization: Bearer <key>} 传入。
     * 仅在本机调试时可显式开启匿名访问，生产环境禁止开启。
     */
    private boolean allowAnonymous = false;

    /**
     * 外部 MCP 客户端心跳重连配置
     */
    private Heartbeat heartbeat = new Heartbeat();

    /**
     * 外部服务器连续失败多少次后熔断
     */
    private int breakerThreshold = 3;

    /**
     * 熔断时长（秒）
     */
    private int breakerSeconds = 120;

    /**
     * 连接/探活后台线程数
     */
    private int ioThreads = 4;

    /**
     * 心跳配置
     */
    @Data
    public static class Heartbeat {

        /**
         * 是否启用心跳重连
         */
        private boolean enabled = true;

        /**
         * 心跳间隔（秒）；由 @Scheduled 表达式读取，修改需重启
         */
        private long intervalSeconds = 60;
    }
}
