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

package cn.xjbpm.rule.service;

import cn.xjbpm.rule.api.LoginManageApi;
import cn.xjbpm.rule.properties.AuthProperties;
import cn.xjbpm.rule.properties.RuleServiceProperties;
import cn.xjbpm.rule.repository.UsedRefreshTokenRepository;
import cn.xjbpm.rule.repository.entity.SysRoleEntity;
import cn.xjbpm.rule.repository.entity.SysUserEntity;
import cn.xjbpm.rule.utils.JwtUtil;
import cn.xjbpm.rule.vo.CaptchaVO;
import cn.xjbpm.rule.vo.LoginVO;
import cn.xjbpm.rule.vo.common.ResultVO;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * 登录验证码、限速与刷新令牌一次性使用
 */
class LoginManageApiSecurityTest {

    private LoginManageApi api;
    private SysUserService sysUserService;
    private CaptchaService captchaService;
    private LoginAttemptService loginAttemptService;
    private RuleServiceProperties ruleProperties;
    private UsedRefreshTokenRepository usedRefreshTokenRepository;
    private SysUserEntity user;
    private SysUserService.UserWithRole userWithRole;

    @BeforeEach
    void setUp() {
        AuthProperties authProperties = new AuthProperties();
        authProperties.setCaptchaMode(AuthProperties.CAPTCHA_AFTER_FAILURES);
        authProperties.setCaptchaAfterFailures(1);
        authProperties.setLoginFailureLimit(5);

        captchaService = new CaptchaService(authProperties);
        loginAttemptService = new LoginAttemptService(authProperties);
        sysUserService = mock(SysUserService.class);
        usedRefreshTokenRepository = mock(UsedRefreshTokenRepository.class);
        ruleProperties = new RuleServiceProperties();
        api = new LoginManageApi(ruleProperties, sysUserService, captchaService,
                loginAttemptService, new RefreshTokenRegistry(usedRefreshTokenRepository),
                new ClientIpResolver(authProperties));

        SysRoleEntity role = new SysRoleEntity();
        role.setId(2L);
        role.setCode(SysRoleEntity.CODE_USER);
        role.setName("普通用户");

        user = new SysUserEntity();
        user.setId(1L);
        user.setUsername("alice");
        user.setDisplayName("Alice");
        user.setRoleId(2L);
        user.setStatus(SysUserEntity.STATUS_ENABLED);
        user.setDeleted(false);
        user.setTokenVersion(0L);
        user.setMustChangePassword(false);
        userWithRole = new SysUserService.UserWithRole(user, role);
    }

    @Test
    void captchaRequiredAfterFailures() {
        loginAttemptService.recordFailure("1.1.1.1", "alice");
        ResultVO<LoginVO.Response> result = api.login(request(null, null), http("1.1.1.1"));
        assertThat(result.getCode()).isEqualTo(400);
        assertThat(result.getMessage()).contains("验证码");
    }

    @Test
    void loginSucceedsWithValidCaptcha() {
        loginAttemptService.recordFailure("1.1.1.1", "alice");
        CaptchaVO captcha = captchaService.issue("1.1.1.1");
        String answer = captchaService.peekAnswer(captcha.getCaptchaId());
        when(sysUserService.authenticate("alice", "pw")).thenReturn(userWithRole);

        ResultVO<LoginVO.Response> result = api.login(
                request(captcha.getCaptchaId(), answer), http("1.1.1.1"));

        assertThat(result.getCode()).isEqualTo(200);
        assertThat(result.getData().getToken()).isNotBlank();
        assertThat(loginAttemptService.failures("1.1.1.1", "alice")).isZero();
    }

    @Test
    void loginReportsRequiredPasswordChangeFromPolicy() {
        user.setMustChangePassword(true);
        when(sysUserService.authenticate("alice", "pw")).thenReturn(userWithRole);
        when(sysUserService.isPasswordChangeRequired(user)).thenReturn(true);

        ResultVO<LoginVO.Response> result = api.login(request(null, null), http("3.3.3.3"));

        assertThat(result.getCode()).isEqualTo(200);
        assertThat(result.getData().getMustChangePassword()).isTrue();
    }

    @Test
    void loginDoesNotReportPasswordChangeWhenPolicyIsDisabled() {
        user.setMustChangePassword(true);
        when(sysUserService.authenticate("alice", "pw")).thenReturn(userWithRole);
        when(sysUserService.isPasswordChangeRequired(user)).thenReturn(false);

        ResultVO<LoginVO.Response> result = api.login(request(null, null), http("4.4.4.4"));

        assertThat(result.getCode()).isEqualTo(200);
        assertThat(result.getData().getMustChangePassword()).isFalse();
    }

    @Test
    void ipLimitRejectsBeforePasswordCheck() {
        for (int i = 0; i < 5; i++) {
            loginAttemptService.recordFailure("1.1.1.1", "alice");
        }
        ResultVO<LoginVO.Response> result = api.login(request("x", "1"), http("1.1.1.1"));
        assertThat(result.getCode()).isEqualTo(429);
    }

    @Test
    void accountLimitDoesNotLockOutCorrectPassword() {
        // 攻击者从其他 IP 把账号失败次数刷到上限
        for (int i = 0; i < 5; i++) {
            loginAttemptService.recordFailure("9.9.9.9", "alice");
        }
        when(sysUserService.authenticate("alice", "pw")).thenReturn(userWithRole);
        CaptchaVO captcha = captchaService.issue("2.2.2.2");
        String answer = captchaService.peekAnswer(captcha.getCaptchaId());

        ResultVO<LoginVO.Response> result = api.login(
                request(captcha.getCaptchaId(), answer), http("2.2.2.2"));

        assertThat(result.getCode()).isEqualTo(200);
        assertThat(loginAttemptService.accountAtLimit("alice")).isFalse();
    }

    @Test
    void refreshTokenCanOnlyBeUsedOnce() {
        when(sysUserService.findActive("alice")).thenReturn(userWithRole);
        when(usedRefreshTokenRepository.insertIfAbsent(anyString(), any(), any())).thenReturn(1, 0);
        String refresh = JwtUtil.createRefreshToken("alice", ruleProperties.getJwtSecret(), 60_000, 0L);
        LoginVO.RefreshRequest request = new LoginVO.RefreshRequest();
        request.setRefreshToken(refresh);

        assertThat(api.refresh(request).getCode()).isEqualTo(200);
        assertThat(api.refresh(request).getCode()).isEqualTo(401);
    }

    @Test
    void refreshRejectsStaleTokenVersion() {
        when(sysUserService.findActive("alice")).thenReturn(userWithRole);
        String refresh = JwtUtil.createRefreshToken("alice", ruleProperties.getJwtSecret(), 60_000, 1L);
        LoginVO.RefreshRequest request = new LoginVO.RefreshRequest();
        request.setRefreshToken(refresh);

        assertThat(api.refresh(request).getCode()).isEqualTo(401);
    }

    private LoginVO.Request request(String captchaId, String captchaCode) {
        LoginVO.Request request = new LoginVO.Request();
        request.setUsername("alice");
        request.setPassword("pw");
        request.setCaptchaId(captchaId);
        request.setCaptchaCode(captchaCode);
        return request;
    }

    private MockHttpServletRequest http(String ip) {
        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/manage/login");
        request.setRemoteAddr(ip);
        return request;
    }
}
