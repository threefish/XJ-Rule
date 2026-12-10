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

package cn.xjbpm.rule.security;

import cn.xjbpm.rule.common.utils.http.SsrfValidator;
import jakarta.annotation.PostConstruct;
import lombok.Data;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;

/**
 * 统一出站策略。
 * <p>
 * 所有用户可配置的外呼目标（Webhook、LLM baseUrl、MCP、Git、HTTP 节点）都必须经过这里：
 * 默认拒绝私网与云元数据地址；{@code allowed-hosts} 非空时只允许白名单域名及其子域。
 * 自建服务确需访问内网时，显式开启 {@code allow-private-networks} 并最小化白名单；
 * 如果只有 MCP 需要访问内网，使用 {@code rule.mcp.allow-private-networks} 单独放开，
 * 只有 LLM 需要访问内网，使用 {@code rule.llm.allow-private-networks} 单独放开，避免扩大其他出站目标的风险。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
@Data
@Component
@ConfigurationProperties(prefix = "rule.egress")
public class EgressPolicy {

    /**
     * 是否允许访问私网/回环地址，默认关闭
     */
    private boolean allowPrivateNetworks = false;

    /**
     * 出站域名白名单；为空表示只受私网限制，非空时仅允许列出的域名及其子域
     */
    private List<String> allowedHosts = new ArrayList<>();

    /**
     * 仅对 MCP 客户端放开私网/回环地址，不影响 LLM、Webhook、HTTP 节点等其他出站目标。
     * 自建 MCP 服务常部署在本机或内网，因此单独提供开关。
     */
    @Value("${rule.mcp.allow-private-networks:false}")
    private boolean allowMcpPrivateNetworks = false;

    /**
     * 仅对 LLM 出站放开私网/回环地址，不影响 Webhook、HTTP 节点等其他出站目标。
     * AI 提供方只能由管理员配置，自建网关常部署在内网，因此单独提供开关。
     */
    @Value("${rule.llm.allow-private-networks:false}")
    private boolean allowLlmPrivateNetworks = false;

    @PostConstruct
    public void apply() {
        SsrfValidator.configure(allowPrivateNetworks, allowedHosts);
    }

    public void check(String url) {
        SsrfValidator.validate(url, allowPrivateNetworks, allowedHosts);
    }

    public void checkHost(String host) {
        SsrfValidator.validateHost(host, allowPrivateNetworks, allowedHosts);
    }

    /**
     * MCP 客户端出站校验：{@code rule.mcp.allow-private-networks=true} 时可访问内网，
     * 全局 {@code allowed-hosts} 白名单仍然生效。
     */
    public void checkMcp(String url) {
        SsrfValidator.validate(url, allowPrivateNetworks || allowMcpPrivateNetworks, allowedHosts);
    }

    public void checkMcpHost(String host) {
        SsrfValidator.validateHost(host, allowPrivateNetworks || allowMcpPrivateNetworks, allowedHosts);
    }

    /**
     * LLM 出站校验：{@code rule.llm.allow-private-networks=true} 时可访问内网，
     * 全局 {@code allowed-hosts} 白名单仍然生效。
     */
    public void checkLlm(String url) {
        SsrfValidator.validate(url, allowPrivateNetworks || allowLlmPrivateNetworks, allowedHosts);
    }
}
