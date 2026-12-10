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

import cn.xjbpm.rule.repository.entity.SiteEntity;
import cn.xjbpm.rule.service.SiteAccessGuard;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.AllArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.web.servlet.HandlerInterceptor;
import org.springframework.web.util.UriUtils;

import java.nio.charset.StandardCharsets;

/**
 * 站点资源访问拦截器
 * <p>
 * 站点走独立的 {@code /s/**} 前缀，不在管理端鉴权范围内（管理端只拦 {@code /manage/**}），
 * 本拦截器只负责站点自身的门禁：站点存在性、启用状态、访问码解锁、可托管类型与安全响应头。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
@Slf4j
@Service
@AllArgsConstructor
public class SiteAccessInterceptor implements HandlerInterceptor {

    private static final String PREFIX = "/s/";

    private final SiteAccessGuard siteAccessGuard;

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) throws Exception {
        String relative = siteRelativePath(request);
        if (relative == null) {
            response.sendError(HttpServletResponse.SC_NOT_FOUND);
            return false;
        }
        int slash = relative.indexOf('/');
        String siteKey = slash < 0 ? relative : relative.substring(0, slash);
        String resourcePath = decode(slash < 0 ? "" : relative.substring(slash + 1), request.getRequestURI());
        SiteEntity site = siteAccessGuard.resolveSite(siteKey);
        // 响应头要用站点级隔离覆盖，所以先解析站点；站点未知或非法转义时按全局配置回 404
        siteAccessGuard.applySecurityHeaders(response, site, resourcePath == null ? "" : resourcePath);
        if (site == null || resourcePath == null) {
            response.sendError(HttpServletResponse.SC_NOT_FOUND);
            return false;
        }
        if (!siteAccessGuard.unlocked(request, site)) {
            if (siteAccessGuard.isSiteRoot(request, siteKey)) {
                // 站点根地址交给解锁页处理，css/js/图片这类子资源直接拒绝
                siteAccessGuard.redirectToGate(request, response, site);
                return false;
            }
            log.info("站点资源未解锁: siteKey={}, path={}, mode={}", siteKey, request.getRequestURI(), site.getAccessMode());
            response.sendError(HttpServletResponse.SC_FORBIDDEN);
            return false;
        }
        if (SiteEntity.ACCESS_MODE_CODE.equals(site.getAccessMode()) && siteAccessGuard.submittedCodeInQuery(request)) {
            // 访问码有效：种下 Cookie 并去掉地址中的码，避免残留在浏览器历史
            siteAccessGuard.grantAccess(response, site);
            response.sendRedirect(request.getContextPath() + siteAccessGuard.cleanLocation(request));
            return false;
        }
        if (!siteAccessGuard.allowedResource(resourcePath)) {
            log.info("站点资源类型不支持: siteKey={}, path={}", siteKey, resourcePath);
            response.sendError(HttpServletResponse.SC_NOT_FOUND);
            return false;
        }
        return true;
    }

    /**
     * 去掉 contextPath 与 /s/ 前缀后的站点内路径，首段即站点标识；不是该形态返回 null
     */
    private String siteRelativePath(HttpServletRequest request) {
        String path = request.getRequestURI();
        String contextPath = request.getContextPath();
        if (contextPath != null && !contextPath.isEmpty() && path.startsWith(contextPath)) {
            path = path.substring(contextPath.length());
        }
        return path.startsWith(PREFIX) && path.length() > PREFIX.length() ? path.substring(PREFIX.length()) : null;
    }

    /**
     * 用解码后的路径判类型，否则 {@code x%2Ephp} 这类转义会绕过扩展名白名单；非法转义返回 null 由调用方 404
     */
    private String decode(String path, String requestUri) {
        try {
            return UriUtils.decode(path, StandardCharsets.UTF_8);
        } catch (IllegalArgumentException e) {
            log.info("站点路径转义非法: {}", requestUri);
            return null;
        }
    }
}
