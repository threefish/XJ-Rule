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

import cn.xjbpm.rule.properties.AuthProperties;
import cn.xjbpm.rule.repository.SysRoleRepository;
import cn.xjbpm.rule.repository.SysUserRepository;
import cn.xjbpm.rule.repository.entity.SysRoleEntity;
import cn.xjbpm.rule.repository.entity.SysUserEntity;
import cn.xjbpm.rule.vo.UserVO;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;

import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 令牌版本与强制改密
 */
class SysUserServiceSecurityTest {

    private static final String OLD_PASSWORD = "OldPassword!23";
    private static final String NEW_PASSWORD = "NewPassword!234";

    private SysUserRepository userRepository;
    private SysRoleService roleService;
    private PasswordEncoder encoder;
    private AuthProperties authProperties;
    private SysUserService service;
    private SysUserEntity user;
    private SysRoleEntity userRole;
    private SysRoleEntity adminRole;

    @BeforeEach
    void setUp() {
        userRepository = mock(SysUserRepository.class);
        roleService = mock(SysRoleService.class);
        encoder = new BCryptPasswordEncoder();
        authProperties = new AuthProperties();
        service = new SysUserService(userRepository, mock(SysRoleRepository.class), roleService,
                mock(cn.xjbpm.rule.repository.MessageChannelRepository.class), encoder,
                new PasswordPolicy(authProperties), authProperties);

        userRole = new SysRoleEntity();
        userRole.setId(2L);
        userRole.setCode(SysRoleEntity.CODE_USER);
        userRole.setName("普通用户");

        adminRole = new SysRoleEntity();
        adminRole.setId(3L);
        adminRole.setCode(SysRoleEntity.CODE_ADMIN);
        adminRole.setName("管理员");

        user = new SysUserEntity();
        user.setId(1L);
        user.setUsername("alice");
        user.setPasswordHash(encoder.encode(OLD_PASSWORD));
        user.setRoleId(2L);
        user.setStatus(SysUserEntity.STATUS_ENABLED);
        user.setDeleted(false);
        user.setBuiltin(false);
        user.setTokenVersion(0L);
        user.setMustChangePassword(false);

        when(userRepository.findById(1L)).thenReturn(Optional.of(user));
        when(userRepository.findByUsernameAndDeletedFalse("alice")).thenReturn(Optional.of(user));
        when(userRepository.save(any(SysUserEntity.class))).thenAnswer(inv -> inv.getArgument(0));
        when(roleService.get(2L)).thenReturn(userRole);
        when(roleService.get(3L)).thenReturn(adminRole);
        when(roleService.require(3L)).thenReturn(adminRole);
    }

    @AfterEach
    void tearDown() {
        UserContext.clear();
    }

    @Test
    void resetPasswordGeneratesRandomAndForcesChange() {
        UserVO.ResetPasswordRequest request = new UserVO.ResetPasswordRequest();
        request.setId(1L);

        String password = service.resetPassword(request);

        assertThat(password).isNotNull();
        assertThat(password.length()).isGreaterThanOrEqualTo(12);
        assertThat(encoder.matches(password, user.getPasswordHash())).isTrue();
        assertThat(user.getTokenVersion()).isEqualTo(1L);
        assertThat(user.getMustChangePassword()).isTrue();
    }

    @Test
    void changePasswordRequiresCurrentPassword() {
        UserVO.ChangePasswordRequest request = new UserVO.ChangePasswordRequest();
        request.setCurrentPassword("wrong-password");
        request.setNewPassword(NEW_PASSWORD);

        assertThatThrownBy(() -> service.changePassword("alice", request))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("当前密码");
        assertThat(user.getTokenVersion()).isZero();
    }

    @Test
    void changePasswordBumpsVersionAndClearsForcedChange() {
        user.setMustChangePassword(true);
        UserVO.ChangePasswordRequest request = new UserVO.ChangePasswordRequest();
        request.setCurrentPassword(OLD_PASSWORD);
        request.setNewPassword(NEW_PASSWORD);

        service.changePassword("alice", request);

        assertThat(user.getTokenVersion()).isEqualTo(1L);
        assertThat(user.getMustChangePassword()).isFalse();
        assertThat(encoder.matches(NEW_PASSWORD, user.getPasswordHash())).isTrue();
    }

    @Test
    void disablingPolicyReleasesPendingAccountWithoutClearingMarker() {
        user.setMustChangePassword(true);
        authProperties.setForcePasswordChangeOnFirstLogin(false);

        assertThat(service.profile("alice").getMustChangePassword()).isFalse();
        assertThat(service.isPasswordChangeRequired(user)).isFalse();
        assertThat(user.getMustChangePassword()).isTrue();

        authProperties.setForcePasswordChangeOnFirstLogin(true);

        assertThat(service.profile("alice").getMustChangePassword()).isTrue();
        assertThat(service.isPasswordChangeRequired(user)).isTrue();
    }

    @Test
    void resetStillRecordsPendingChangeWhilePolicyIsDisabled() {
        authProperties.setForcePasswordChangeOnFirstLogin(false);
        UserVO.ResetPasswordRequest request = new UserVO.ResetPasswordRequest();
        request.setId(1L);

        service.resetPassword(request);

        assertThat(user.getMustChangePassword()).isTrue();
        assertThat(service.isPasswordChangeRequired(user)).isFalse();
    }

    @Test
    void roleChangeBumpsVersion() {
        UserVO.SaveRequest request = new UserVO.SaveRequest();
        request.setId(1L);
        request.setUsername("alice");
        request.setRoleId(3L);

        service.save(request);

        assertThat(user.getRoleId()).isEqualTo(3L);
        assertThat(user.getTokenVersion()).isEqualTo(1L);
    }

    @Test
    void disableBumpsVersion() {
        UserVO.ToggleRequest request = new UserVO.ToggleRequest();
        request.setId(1L);
        request.setEnabled(false);

        service.toggle(request);

        assertThat(user.getStatus()).isEqualTo(SysUserEntity.STATUS_DISABLED);
        assertThat(user.getTokenVersion()).isEqualTo(1L);
    }

    @Test
    void deleteBumpsVersion() {
        UserContext.setCurrent(new UserContext.CurrentUser("admin", SysRoleEntity.CODE_ADMIN, true));

        service.delete(1L);

        assertThat(user.getDeleted()).isTrue();
        assertThat(user.getTokenVersion()).isEqualTo(1L);
        verify(userRepository).save(user);
    }

    @Test
    void createUserForcesPasswordChangeAndAppliesPolicy() {
        when(userRepository.existsByUsernameIgnoreCaseAndDeletedFalse("bob")).thenReturn(false);
        when(roleService.require(2L)).thenReturn(userRole);
        UserVO.SaveRequest request = new UserVO.SaveRequest();
        request.setUsername("bob");
        request.setRoleId(2L);
        request.setPassword(NEW_PASSWORD);

        SysUserEntity created = service.save(request);

        assertThat(created.getMustChangePassword()).isTrue();
        assertThat(encoder.matches(NEW_PASSWORD, created.getPasswordHash())).isTrue();
    }
}
