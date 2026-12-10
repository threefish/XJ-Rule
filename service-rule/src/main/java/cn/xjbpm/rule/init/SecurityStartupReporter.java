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
package cn.xjbpm.rule.init;

import cn.xjbpm.rule.mcp.config.McpServerProperties;
import cn.xjbpm.rule.properties.AuthProperties;
import cn.xjbpm.rule.properties.CorsProperties;
import cn.xjbpm.rule.properties.DeploymentProperties;
import cn.xjbpm.rule.properties.DynamicUrlProperties;
import cn.xjbpm.rule.properties.EncryptionProperties;
import cn.xjbpm.rule.properties.ExecutionProperties;
import cn.xjbpm.rule.properties.RuleServiceProperties;
import cn.xjbpm.rule.properties.SiteProperties;
import cn.xjbpm.rule.security.EgressPolicy;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * 启动时打印关键安全开关，并集中提示默认值/危险配置。
 * <p>
 * 运维排查“线上到底是哪个模式”时不应该靠翻配置文件：文档与部署包可能漂移，
 * 但启动日志是实际生效值。这里只输出开关状态，不输出密钥内容。
 */
@Slf4j
@Component
@Order(Ordered.LOWEST_PRECEDENCE)
@RequiredArgsConstructor
public class SecurityStartupReporter implements ApplicationRunner {

    /** 与 application.yml 中的占位密钥保持一致，仅用于识别“尚未覆盖默认值” */
    private static final String DEFAULT_ENCRYPTION_KEY = "xj-rule-encryption-secret-key-32byte";
    private static final String DEFAULT_JWT_SECRET = "h2g24j#1asda2g2g24j#1asda2g24j#1asda";
    private static final String DEFAULT_BOOTSTRAP_PASSWORD = "superadmin";

    private final DeploymentProperties deploymentProperties;
    private final McpServerProperties mcpProperties;
    private final CorsProperties corsProperties;
    private final AuthProperties authProperties;
    private final SiteProperties siteProperties;
    private final DynamicUrlProperties dynamicUrlProperties;
    private final ExecutionProperties executionProperties;
    private final EncryptionProperties encryptionProperties;
    private final RuleServiceProperties ruleServiceProperties;
    private final EgressPolicy egressPolicy;

    @Override
    public void run(ApplicationArguments args) {
        log.info("安全配置摘要（启动时实际生效值）：");
        summary().forEach(line -> log.info("  {}", line));
        List<String> warnings = warnings();
        if (warnings.isEmpty()) {
            log.info("安全配置检查通过，未发现默认值或高风险开关");
        } else {
            warnings.forEach(warning -> log.warn("安全配置告警: {}", warning));
        }
    }

    List<String> summary() {
        List<String> lines = new ArrayList<>();
        lines.add("deployment.mode=" + safe(deploymentProperties.getMode())
                + ", allow-unsafe-cluster=" + deploymentProperties.isAllowUnsafeCluster());
        lines.add("mcp: enabled=" + mcpProperties.isEnabled()
                + ", execute=" + mcpProperties.isExecuteEnabled()
                + ", auth=" + mcpAuthState());
        lines.add("cors.allowed-origins=" + corsProperties.getAllowedOrigins());
        lines.add("auth: captcha=" + authProperties.getCaptchaMode()
                + ", login-failure-limit=" + authProperties.getLoginFailureLimit()
                + "/" + authProperties.getLoginFailureWindowMinutes() + "min"
                + ", password-min-length=" + authProperties.getPasswordMinLength());
        lines.add("site: sandbox=" + siteProperties.isSandbox()
                + ", cookie-secure=" + siteProperties.isCookieSecure()
                + ", frame-ancestors=" + safe(siteProperties.getFrameAncestors()));
        lines.add("dynamic-url.allow-public=" + dynamicUrlProperties.isAllowPublic()
                + ", execution.node-access=" + executionProperties.getNodeAccess());
        lines.add("encryption=" + encryptionState());
        lines.add("egress: allow-private-networks=" + egressPolicy.isAllowPrivateNetworks()
                + ", allow-mcp-private-networks=" + egressPolicy.isAllowMcpPrivateNetworks()
                + ", allow-llm-private-networks=" + egressPolicy.isAllowLlmPrivateNetworks());
        return lines;
    }

    List<String> warnings() {
        List<String> warnings = new ArrayList<>();
        if (!deploymentProperties.isKnownMode()) {
            warnings.add("rule.deployment.mode 取值未知（" + safe(deploymentProperties.getMode())
                    + "），按单实例运行；有效值为 single / cluster");
        } else if (deploymentProperties.isCluster() && deploymentProperties.isAllowUnsafeCluster()) {
            warnings.add("已显式允许不安全集群模式（rule.deployment.allow-unsafe-cluster=true）："
                    + "必须使用粘性会话；系统配置表跨实例最多 30 秒收敛；SSE 不能跨实例重连；"
                    + "登录失败计数、LLM 预算与并发限制按实例独立计算");
        }
        if (mcpProperties.isEnabled() && mcpProperties.isAllowAnonymous()) {
            warnings.add("MCP 允许匿名访问（rule.mcp.allow-anonymous=true），任何人都能调用已暴露的 Tool");
        }
        if (corsProperties.getAllowedOrigins() != null
                && corsProperties.getAllowedOrigins().stream().anyMatch(origin -> "*".equals(origin.trim()))) {
            warnings.add("CORS 白名单包含通配符 *，与携带凭证访问冲突，应立即改为精确前端源");
        }
        if (encryptionProperties.isEnabled() && isDefaultOrBlank(encryptionProperties.getSecretKey())) {
            warnings.add("credential 加密密钥为空或仍是默认值，部署时必须覆盖（负载数据中的密文可被还原）");
        }
        if (isDefaultOrBlank(ruleServiceProperties.getJwtSecret())
                || DEFAULT_JWT_SECRET.equals(ruleServiceProperties.getJwtSecret())) {
            warnings.add("JWT 密钥为空或仍是默认值，部署时必须覆盖并轮换");
        }
        if (DEFAULT_BOOTSTRAP_PASSWORD.equals(ruleServiceProperties.getBootstrapAdminPassword())) {
            warnings.add("初始管理员口令仍是默认值，首次启动后应立即修改，或在部署时通过 service.bootstrap-admin-password 覆盖");
        }
        if (!siteProperties.isSandbox()) {
            warnings.add("站点脚本隔离默认关闭（rule.site.sandbox=false），站点页面将获得管理台同源权限");
        }
        if (!siteProperties.isCookieSecure()) {
            warnings.add("站点门禁 Cookie 未启用 Secure（rule.site.cookie-secure=false），仅应在纯 HTTP 内网使用");
        }
        if (dynamicUrlProperties.isAllowPublic()) {
            warnings.add("动态 URL 允许完全公开（rule.dynamic-url.allow-public=true），请确认已配合执行策略");
        }
        if (executionProperties.getNodeAccess() != ExecutionProperties.NodeAccessMode.RESTRICTED) {
            warnings.add("外部触发节点白名单未启用（rule.execution.node-access="
                    + executionProperties.getNodeAccess() + "），"
                    + (executionProperties.getNodeAccess() == ExecutionProperties.NodeAccessMode.ALLOWLIST
                    ? "allowlist 中的流程可包含 Shell/JS/Git 等可执行节点"
                    : "任何节点都可被外部触发执行"));
        } else {
            Set<String> unsafeAllowed = new LinkedHashSet<>(executionProperties.getAllowedNodeTypes());
            unsafeAllowed.retainAll(ExecutionProperties.UNSAFE_NODE_TYPES);
            if (!unsafeAllowed.isEmpty()) {
                warnings.add("外部触发节点白名单包含高风险节点 " + unsafeAllowed
                        + "（rule.execution.allowed-node-types），请确认确有必要");
            }
        }
        if (egressPolicy.isAllowMcpPrivateNetworks()) {
            warnings.add("MCP 允许访问内网（rule.mcp.allow-private-networks=true），"
                    + "请确认已配置的 MCP 服务器来源可信");
        }
        if (egressPolicy.isAllowLlmPrivateNetworks()) {
            warnings.add("LLM 允许访问内网（rule.llm.allow-private-networks=true），"
                    + "请确认已配置的 AI 提供方地址可信");
        }
        return warnings;
    }

    private String mcpAuthState() {
        if (!mcpProperties.isEnabled()) {
            return "DISABLED";
        }
        if (mcpProperties.isAllowAnonymous()) {
            return "ANONYMOUS";
        }
        return "SERVICE_API_KEY";
    }

    private String encryptionState() {
        if (!encryptionProperties.isEnabled()) {
            return "DISABLED";
        }
        return isDefaultOrBlank(encryptionProperties.getSecretKey()) ? "DEFAULT_OR_MISSING" : "CONFIGURED";
    }

    private boolean isDefaultOrBlank(String secret) {
        return !StringUtils.hasText(secret) || DEFAULT_ENCRYPTION_KEY.equals(secret);
    }

    private String safe(String value) {
        return StringUtils.hasText(value) ? value : "<empty>";
    }
}
