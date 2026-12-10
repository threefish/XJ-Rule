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

import cn.xjbpm.rule.RuleEngineApplication;
import cn.xjbpm.rule.properties.RuleServiceProperties;
import cn.xjbpm.rule.repository.SysUserRepository;
import cn.xjbpm.rule.repository.entity.SysUserEntity;
import lombok.extern.slf4j.Slf4j;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.security.crypto.password.PasswordEncoder;

import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 运维工具：把初始管理员密码重置为 service.bootstrap-admin-password 的当前配置值。
 * <p>
 * 会直接写入真实数据库，故意不以 Test 结尾，避免 mvn test 全量执行时误触发；
 * 需要时在 IDE 中单独运行本类即可。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
@Slf4j
@SpringBootTest(classes = RuleEngineApplication.class, properties = {
        "rule.knowledge.enabled=false",
        "rule.plugin.worker-probe=false",
        "service.config-refresh-initial-delay-ms=3600000"
})
class AdminPasswordResetTool {

    @Autowired
    private SysUserRepository sysUserRepository;

    @Autowired
    private PasswordEncoder passwordEncoder;

    @Autowired
    private RuleServiceProperties properties;

    @Test
    void resetAdminPasswordToBootstrapValue() {
        String account = properties.getBootstrapAdminAccount();
        String password = properties.getBootstrapAdminPassword();

        SysUserEntity admin = sysUserRepository.findByUsername(account)
                .orElseThrow(() -> new IllegalStateException("初始管理员不存在: " + account));

        admin.setPasswordHash(passwordEncoder.encode(password));
        admin.setMustChangePassword(true);
        admin.setTokenVersion((admin.getTokenVersion() == null ? 0L : admin.getTokenVersion()) + 1);
        sysUserRepository.save(admin);

        SysUserEntity saved = sysUserRepository.findByUsername(account).orElseThrow();
        assertTrue(passwordEncoder.matches(password, saved.getPasswordHash()), "密码回写校验失败");
        log.warn("初始管理员密码已重置为 service.bootstrap-admin-password 配置值，旧令牌已全部失效: username={}", account);
    }
}
