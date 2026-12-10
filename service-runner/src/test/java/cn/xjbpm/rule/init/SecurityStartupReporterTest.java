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
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 启动安全摘要：输出实际生效开关，并对默认密钥、匿名 MCP、多实例声明等给出告警
 */
class SecurityStartupReporterTest {

    @Test
    void hardenedConfigurationHasNoWarnings() {
        Fixture f = new Fixture();
        f.deployment.setMode(DeploymentProperties.MODE_SINGLE);
        f.encryption.setSecretKey("deployment-specific-encryption-key-32");
        f.ruleService.setJwtSecret("deployment-specific-jwt-secret-32bytes!!");
        f.ruleService.setBootstrapAdminPassword("S3cure-pass");

        assertThat(f.reporter.warnings()).isEmpty();
        assertThat(f.reporter.summary())
                .anyMatch(line -> line.contains("deployment.mode=single"))
                .anyMatch(line -> line.contains("auth=SERVICE_API_KEY"))
                .anyMatch(line -> line.contains("encryption=CONFIGURED"));
    }

    @Test
    void riskyDefaultsProduceActionableWarnings() {
        Fixture f = new Fixture();
        f.deployment.setMode(DeploymentProperties.MODE_CLUSTER);
        f.deployment.setAllowUnsafeCluster(true);
        f.mcp.setAllowAnonymous(true);
        f.cors.setAllowedOrigins(List.of("*"));
        f.encryption.setSecretKey("xj-rule-encryption-secret-key-32byte");
        f.ruleService.setJwtSecret("h2g24j#1asda2g2g24j#1asda2g24j#1asda");
        f.ruleService.setBootstrapAdminPassword("superadmin");
        f.site.setSandbox(false);
        f.site.setCookieSecure(false);
        f.dynamicUrl.setAllowPublic(true);
        f.execution.setNodeAccess(ExecutionProperties.NodeAccessMode.UNRESTRICTED);

        assertThat(f.reporter.warnings())
                .hasSizeGreaterThanOrEqualTo(9)
                .anyMatch(w -> w.contains("cluster"))
                .anyMatch(w -> w.contains("匿名"))
                .anyMatch(w -> w.contains("通配符"))
                .anyMatch(w -> w.contains("加密密钥"))
                .anyMatch(w -> w.contains("JWT 密钥"))
                .anyMatch(w -> w.contains("初始管理员口令"))
                .anyMatch(w -> w.contains("脚本隔离"))
                .anyMatch(w -> w.contains("Cookie 未启用 Secure"))
                .anyMatch(w -> w.contains("动态 URL 允许完全公开"))
                .anyMatch(w -> w.contains("节点白名单"));
    }

    @Test
    void mcpAuthenticationUsesServiceApiKeys() {
        Fixture f = new Fixture();

        assertThat(f.reporter.summary()).anyMatch(line -> line.contains("auth=SERVICE_API_KEY"));
    }

    @Test
    void mcpPrivateNetworkAccessIsReported() {
        Fixture f = new Fixture();
        f.egress.setAllowMcpPrivateNetworks(true);

        assertThat(f.reporter.summary()).anyMatch(line -> line.contains("allow-mcp-private-networks=true"));
        assertThat(f.reporter.warnings()).anyMatch(w -> w.contains("MCP 允许访问内网"));
    }

    @Test
    void summaryNeverPrintsSecretValues() {
        Fixture f = new Fixture();
        f.encryption.setSecretKey("top-secret-encryption-value");
        f.ruleService.setJwtSecret("top-secret-jwt-value-with-enough-length");

        String summary = String.join("\n", f.reporter.summary());

        assertThat(summary).doesNotContain("top-secret-encryption-value", "top-secret-jwt-value");
    }

    private static class Fixture {
        final DeploymentProperties deployment = new DeploymentProperties();
        final McpServerProperties mcp = new McpServerProperties();
        final CorsProperties cors = new CorsProperties();
        final AuthProperties auth = new AuthProperties();
        final SiteProperties site = new SiteProperties();
        final DynamicUrlProperties dynamicUrl = new DynamicUrlProperties();
        final ExecutionProperties execution = new ExecutionProperties();
        final EncryptionProperties encryption = new EncryptionProperties();
        final RuleServiceProperties ruleService = new RuleServiceProperties();
        final EgressPolicy egress = new EgressPolicy();
        final SecurityStartupReporter reporter = new SecurityStartupReporter(deployment, mcp, cors, auth, site,
                dynamicUrl, execution, encryption, ruleService, egress);
    }
}
