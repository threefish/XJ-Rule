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

import cn.xjbpm.rule.common.utils.JsonUtils;
import cn.xjbpm.rule.properties.RuleServiceProperties;
import cn.xjbpm.rule.security.RequireRole;
import cn.xjbpm.rule.security.UserAccessPolicy;
import cn.xjbpm.rule.service.SysUserService;
import cn.xjbpm.rule.service.UserContext;
import cn.xjbpm.rule.utils.JwtUtil;
import cn.xjbpm.rule.vo.common.ResultVO;
import cn.xjbpm.rule.constant.HttpHeaders;
import io.jsonwebtoken.Claims;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.AllArgsConstructor;
import org.springframework.core.annotation.AnnotatedElementUtils;
import org.springframework.stereotype.Service;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.HandlerInterceptor;

import java.io.PrintWriter;
import java.util.Set;

/**
 * 登录与角色拦截器
 * <p>
 * 每次请求都重新查库校验用户状态与角色：停用、删除、角色调整立即生效。
 * JWT 中不携带角色，避免权限变更后旧 token 继续生效。
 */
@Service
@AllArgsConstructor
public class AuthInterceptor implements HandlerInterceptor {

    private static final String BEARER_PREFIX = HttpHeaders.BEARER_PREFIX;

    /**
     * 首次登录强制改密期间仍可访问的接口
     */
    private static final Set<String> MUST_CHANGE_PASSWORD_ALLOWED = Set.of(
            "/manage/me", "/manage/me/password", "/manage/logout", "/manage/refresh");

    private final RuleServiceProperties ruleServiceProperties;
    private final SysUserService sysUserService;
    private final UserAccessPolicy userAccessPolicy;

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) throws Exception {
        if ("OPTIONS".equalsIgnoreCase(request.getMethod())) {
            return true;
        }
        String token = request.getHeader(HttpHeaders.AUTHORIZATION);
        if (token != null && token.startsWith(BEARER_PREFIX)) {
            String jwt = token.substring(BEARER_PREFIX.length());
            try {
                Claims claims = JwtUtil.parseToken(jwt, ruleServiceProperties.getJwtSecret());
                Object username = claims.get(JwtUtil.CLAIM_USERNAME);
                if (JwtUtil.isType(claims, JwtUtil.TOKEN_TYPE_ACCESS) && username != null) {
                    SysUserService.UserWithRole user = sysUserService.findActive(username.toString());
                    if (user != null) {
                        long actualVersion = user.user().getTokenVersion() == null ? 0L : user.user().getTokenVersion();
                        if (JwtUtil.tokenVersion(claims) != actualVersion) {
                            UserContext.clear();
                            writeJson(response, HttpServletResponse.SC_UNAUTHORIZED,
                                    ResultVO.fail(401, "登录状态已失效，请重新登录"));
                            return false;
                        }
                        UserContext.CurrentUser current = new UserContext.CurrentUser(
                                user.user().getUsername(), user.roleCode(), user.admin());
                        UserContext.setCurrent(current);
                        String path = pathOf(request);
                        if (sysUserService.isPasswordChangeRequired(user.user())
                                && !MUST_CHANGE_PASSWORD_ALLOWED.contains(path)) {
                            UserContext.clear();
                            writeJson(response, 428, ResultVO.fail(428, "请先修改初始密码"));
                            return false;
                        }
                        if (canAccess(handler, current, path)) {
                            return true;
                        }
                        // 无权限：此处 preHandle 返回 false，afterCompletion 不会执行，必须自行清理
                        UserContext.clear();
                        writeJson(response, HttpServletResponse.SC_FORBIDDEN, ResultVO.fail(403, "无权限访问"));
                        return false;
                    }
                }
            } catch (Exception ignored) {
                // token 无效，走下方未授权分支
            }
        }
        UserContext.clear();
        writeJson(response, HttpServletResponse.SC_UNAUTHORIZED, ResultVO.fail(401, "未授权或Token已过期"));
        return false;
    }

    @Override
    public void afterCompletion(HttpServletRequest request, HttpServletResponse response, Object handler, Exception ex) {
        UserContext.clear();
    }

    /**
     * 管理员放行；普通用户按方法/类上的 {@link RequireRole} 判定，
     * 未声明时退回白名单兜底，两者都不满足即拒绝。
     */
    private boolean canAccess(Object handler, UserContext.CurrentUser current, String path) {
        if (current.admin()) {
            return true;
        }
        RequireRole required = requiredRole(handler);
        if (required != null) {
            return required.value() == RequireRole.Role.ANY;
        }
        return userAccessPolicy.canAccess(current, path);
    }

    private RequireRole requiredRole(Object handler) {
        if (!(handler instanceof HandlerMethod handlerMethod)) {
            return null;
        }
        RequireRole methodLevel = handlerMethod.getMethodAnnotation(RequireRole.class);
        if (methodLevel != null) {
            return methodLevel;
        }
        return AnnotatedElementUtils.findMergedAnnotation(handlerMethod.getBeanType(), RequireRole.class);
    }

    private String pathOf(HttpServletRequest request) {
        String uri = request.getRequestURI();
        String contextPath = request.getContextPath();
        if (contextPath != null && !contextPath.isEmpty() && uri.startsWith(contextPath)) {
            return uri.substring(contextPath.length());
        }
        return uri;
    }

    private void writeJson(HttpServletResponse response, int status, ResultVO<?> body) {
        response.setCharacterEncoding("UTF-8");
        response.setContentType("application/json; charset=utf-8");
        response.setStatus(status);
        try (PrintWriter writer = response.getWriter()) {
            writer.print(JsonUtils.obj2Json(body));
        } catch (Exception ignored) {
            // 响应已提交时忽略
        }
    }
}
