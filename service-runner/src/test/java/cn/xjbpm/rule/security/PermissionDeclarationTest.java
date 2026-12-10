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

import cn.xjbpm.rule.api.LoginManageApi;
import cn.xjbpm.rule.interceptor.AuthInterceptor;
import cn.xjbpm.rule.properties.RuleServiceProperties;
import cn.xjbpm.rule.repository.entity.SysRoleEntity;
import cn.xjbpm.rule.repository.entity.SysUserEntity;
import cn.xjbpm.rule.service.SysUserService;
import cn.xjbpm.rule.service.UserContext;
import cn.xjbpm.rule.utils.JwtUtil;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.config.BeanDefinition;
import org.springframework.context.annotation.ClassPathScanningCandidateComponentProvider;
import org.springframework.core.annotation.AnnotatedElementUtils;
import org.springframework.core.type.filter.AnnotationTypeFilter;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.method.HandlerMethod;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * 权限声明与默认拒绝
 */
class PermissionDeclarationTest {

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
        when(sysUserService.findActive("alice")).thenReturn(new SysUserService.UserWithRole(user, role));
    }

    @AfterEach
    void tearDown() {
        UserContext.clear();
    }

    @Test
    void everyManageHandlerDeclaresRole() throws Exception {
        List<String> missing = new ArrayList<>();
        for (Class<?> type : manageControllers()) {
            // 登录/刷新走匿名入口，不经过 AuthInterceptor
            if (LoginManageApi.class.equals(type)) {
                continue;
            }
            if (!declaresRoleForAllHandlers(type)) {
                missing.add(type.getSimpleName());
            }
        }
        assertThat(missing).as("管理端每个 handler 都必须通过类级或方法级 @RequireRole 声明访问角色")
                .isEmpty();
    }

    @Test
    void scannerRejectsUnannotatedHandlerAndAcceptsMethodLevel() {
        assertThat(declaresRoleForAllHandlers(UnannotatedMethodHandler.class)).isFalse();
        assertThat(declaresRoleForAllHandlers(MethodLevelHandler.class)).isTrue();
        assertThat(declaresRoleForAllHandlers(ClassLevelHandler.class)).isTrue();
    }

    @Test
    void unannotatedPathOutsideWhitelistIsDenied() throws Exception {
        MockHttpServletResponse response = new MockHttpServletResponse();

        boolean allowed = interceptor.preHandle(request("/manage/ruleflow/legacy"), response,
                handler(new UnannotatedHandler(), "run"));

        assertThat(allowed).isFalse();
        assertThat(response.getStatus()).isEqualTo(403);
    }

    @Test
    void classLevelAdminDeniesNormalUser() throws Exception {
        MockHttpServletResponse response = new MockHttpServletResponse();

        boolean allowed = interceptor.preHandle(request("/manage/ruleflow/definitions"), response,
                handler(new AdminHandler(), "run"));

        assertThat(allowed).isFalse();
        assertThat(response.getStatus()).isEqualTo(403);
    }

    @Test
    void methodLevelAnyOverridesClassLevelAdmin() throws Exception {
        MockHttpServletResponse response = new MockHttpServletResponse();

        boolean allowed = interceptor.preHandle(request("/manage/ruleflow/definitions"), response,
                handler(new MixedHandler(), "open"));

        assertThat(allowed).isTrue();
    }

    @Test
    void classLevelAnyAllowsNormalUser() throws Exception {
        MockHttpServletResponse response = new MockHttpServletResponse();

        boolean allowed = interceptor.preHandle(request("/manage/ruleflow/chat/stream"), response,
                handler(new AnyHandler(), "run"));

        assertThat(allowed).isTrue();
    }

    private List<Class<?>> manageControllers() throws Exception {
        ClassPathScanningCandidateComponentProvider scanner = new ClassPathScanningCandidateComponentProvider(false);
        scanner.addIncludeFilter(new AnnotationTypeFilter(RestController.class));
        List<Class<?>> controllers = new ArrayList<>();
        for (BeanDefinition definition : scanner.findCandidateComponents("cn.xjbpm.rule.api")) {
            Class<?> type = Class.forName(definition.getBeanClassName());
            RequestMapping mapping = AnnotatedElementUtils.findMergedAnnotation(type, RequestMapping.class);
            if (mapping == null) {
                continue;
            }
            for (String path : mapping.value()) {
                if (path.startsWith("/manage")) {
                    controllers.add(type);
                    break;
                }
            }
        }
        return controllers;
    }

    /**
     * 类级声明覆盖全部方法；否则每个 handler 方法都必须自带声明。
     * 抽成方法便于用测试内部类验证扫描逻辑本身会失败。
     */
    private boolean declaresRoleForAllHandlers(Class<?> type) {
        if (AnnotatedElementUtils.findMergedAnnotation(type, RequireRole.class) != null) {
            return true;
        }
        boolean handlerFound = false;
        for (Method method : type.getDeclaredMethods()) {
            if (AnnotatedElementUtils.findMergedAnnotation(method, RequestMapping.class) == null) {
                continue;
            }
            handlerFound = true;
            if (AnnotatedElementUtils.findMergedAnnotation(method, RequireRole.class) == null) {
                return false;
            }
        }
        return handlerFound;
    }

    private HandlerMethod handler(Object bean, String method) throws NoSuchMethodException {
        return new HandlerMethod(bean, bean.getClass().getMethod(method));
    }

    private MockHttpServletRequest request(String path) {
        MockHttpServletRequest request = new MockHttpServletRequest("POST", path);
        String token = JwtUtil.createAccessToken("alice", properties.getJwtSecret(), 60_000, 0L);
        request.addHeader("Authorization", "Bearer " + token);
        return request;
    }

    @RequireRole(RequireRole.Role.ADMIN)
    static class AdminHandler {
        public void run() {
        }
    }

    @RequireRole(RequireRole.Role.ANY)
    static class AnyHandler {
        public void run() {
        }
    }

    @RequireRole(RequireRole.Role.ADMIN)
    static class MixedHandler {
        public void run() {
        }

        @RequireRole(RequireRole.Role.ANY)
        public void open() {
        }
    }

    @RestController
    @RequestMapping("/manage/test")
    static class UnannotatedMethodHandler {
        @PostMapping("/run")
        public void run() {
        }
    }

    @RestController
    @RequestMapping("/manage/test")
    static class MethodLevelHandler {
        @RequireRole(RequireRole.Role.ANY)
        @PostMapping("/run")
        public void run() {
        }
    }

    @RequireRole(RequireRole.Role.ADMIN)
    @RestController
    @RequestMapping("/manage/test")
    static class ClassLevelHandler {
        @PostMapping("/run")
        public void run() {
        }
    }

    static class UnannotatedHandler {
        public void run() {
        }
    }
}
