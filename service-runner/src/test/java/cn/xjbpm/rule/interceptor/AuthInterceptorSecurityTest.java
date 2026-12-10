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

package cn.xjbpm.rule.interceptor;

import cn.xjbpm.rule.properties.RuleServiceProperties;
import cn.xjbpm.rule.repository.entity.SysRoleEntity;
import cn.xjbpm.rule.repository.entity.SysUserEntity;
import cn.xjbpm.rule.security.UserAccessPolicy;
import cn.xjbpm.rule.service.SysUserService;
import cn.xjbpm.rule.service.UserContext;
import cn.xjbpm.rule.utils.JwtUtil;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * 拦截器：令牌版本与强制改密
 */
class AuthInterceptorSecurityTest {

    private RuleServiceProperties properties;
    private SysUserService sysUserService;
    private AuthInterceptor interceptor;
    private SysUserEntity user;
    private SysRoleEntity role;

    @BeforeEach
    void setUp() {
        properties = new RuleServiceProperties();
        sysUserService = mock(SysUserService.class);
        interceptor = new AuthInterceptor(properties, sysUserService, new UserAccessPolicy());

        role = new SysRoleEntity();
        role.setId(2L);
        role.setCode(SysRoleEntity.CODE_USER);
        role.setName("普通用户");

        user = new SysUserEntity();
        user.setId(1L);
        user.setUsername("alice");
        user.setRoleId(2L);
        user.setStatus(SysUserEntity.STATUS_ENABLED);
        user.setDeleted(false);
        user.setTokenVersion(0L);
        user.setMustChangePassword(false);
    }

    @AfterEach
    void tearDown() {
        UserContext.clear();
    }

    @Test
    void staleTokenVersionIsRejected() throws Exception {
        user.setTokenVersion(2L);
        when(sysUserService.findActive("alice")).thenReturn(new SysUserService.UserWithRole(user, role));
        MockHttpServletResponse response = new MockHttpServletResponse();

        boolean allowed = interceptor.preHandle(request("/manage/me", 0L), response, new Object());

        assertThat(allowed).isFalse();
        assertThat(response.getStatus()).isEqualTo(401);
    }

    @Test
    void currentTokenVersionIsAllowed() throws Exception {
        when(sysUserService.findActive("alice")).thenReturn(new SysUserService.UserWithRole(user, role));
        MockHttpServletResponse response = new MockHttpServletResponse();

        boolean allowed = interceptor.preHandle(request("/manage/me", 0L), response, new Object());

        assertThat(allowed).isTrue();
    }

    @Test
    void forcedPasswordChangeBlocksBusinessApis() throws Exception {
        user.setMustChangePassword(true);
        when(sysUserService.findActive("alice")).thenReturn(new SysUserService.UserWithRole(user, role));
        when(sysUserService.isPasswordChangeRequired(user)).thenReturn(true);
        MockHttpServletResponse response = new MockHttpServletResponse();

        boolean allowed = interceptor.preHandle(request("/manage/ruleflow/chat/stream", 0L), response, new Object());

        assertThat(allowed).isFalse();
        assertThat(response.getStatus()).isEqualTo(428);
    }

    @Test
    void forcedPasswordChangeAllowsPasswordEndpoint() throws Exception {
        user.setMustChangePassword(true);
        when(sysUserService.findActive("alice")).thenReturn(new SysUserService.UserWithRole(user, role));
        when(sysUserService.isPasswordChangeRequired(user)).thenReturn(true);
        MockHttpServletResponse response = new MockHttpServletResponse();

        boolean allowed = interceptor.preHandle(request("/manage/me/password", 0L), response, new Object());

        assertThat(allowed).isTrue();
    }

    @Test
    void disabledPasswordChangePolicyAllowsBusinessApis() throws Exception {
        user.setMustChangePassword(true);
        when(sysUserService.findActive("alice")).thenReturn(new SysUserService.UserWithRole(user, role));
        when(sysUserService.isPasswordChangeRequired(user)).thenReturn(false);
        MockHttpServletResponse response = new MockHttpServletResponse();

        boolean allowed = interceptor.preHandle(request("/manage/me/profile", 0L), response, new Object());

        assertThat(allowed).isTrue();
        assertThat(response.getStatus()).isEqualTo(200);
    }

    private MockHttpServletRequest request(String path, long version) {
        MockHttpServletRequest request = new MockHttpServletRequest("POST", path);
        String token = JwtUtil.createAccessToken("alice", properties.getJwtSecret(), 60_000, version);
        request.addHeader("Authorization", "Bearer " + token);
        return request;
    }
}
