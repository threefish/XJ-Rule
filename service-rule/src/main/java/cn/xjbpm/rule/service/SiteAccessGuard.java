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

import cn.xjbpm.rule.constant.FileTypes;
import cn.xjbpm.rule.properties.SiteProperties;
import cn.xjbpm.rule.repository.entity.SiteEntity;
import cn.xjbpm.rule.utils.FileNameUtil;
import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseCookie;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.io.IOException;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

/**
 * 站点访问门禁
 * <p>
 * 入口 Controller 与资源拦截器共用本类，保证只有一套判定逻辑：
 * 访问码解锁状态由 {@code Path=/s/{siteKey}} 的 HttpOnly Cookie 承载，
 * 这样 HTML 内的 css/js/图片等子请求才会自动带上凭证。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class SiteAccessGuard {

    public static final String CODE_PARAM = "code";
    private static final String COOKIE_PREFIX = "site_session_";

    private final SiteService siteService;
    private final SiteProperties siteProperties;
    private final SiteSessionToken siteSessionToken;

    /**
     * 站点是否可服务：存在、标识合法且已启用；否则返回 null（对外统一 404）
     */
    public SiteEntity resolveSite(String siteKey) {
        SiteEntity site = siteService.findByKey(siteKey).orElse(null);
        if (site == null || !Boolean.TRUE.equals(site.getEnabled())) {
            return null;
        }
        return site;
    }

    /**
     * 是否已具备访问凭证：Cookie 命中，或本次请求带了正确访问码
     */
    public boolean unlocked(HttpServletRequest request, SiteEntity site) {
        if (SiteEntity.ACCESS_MODE_PUBLIC.equals(site.getAccessMode())) {
            return true;
        }
        if (!hasConfiguredCode(site)) {
            // 配置异常必须 fail-closed：声明了访问码模式却没有码时不能把站点变成公开站点
            log.warn("站点 {} 为访问码模式但访问码为空，已拒绝访问", site.getSiteKey());
            return false;
        }
        return siteSessionToken.verify(readCookie(request, cookieName(site.getSiteKey())), site)
                || matchesCode(site, trimToNull(request.getParameter(CODE_PARAM)));
    }

    /**
     * 访问码是否已正确配置；用于门禁页区分“输入错误”与“站点未正确配置”
     */
    public boolean hasConfiguredCode(SiteEntity site) {
        return StringUtils.hasText(site.getAccessCodeHash());
    }

    /**
     * 常量时间比较访问码哈希，忽略大小写与首尾空白。
     * 只比较哈希：即使拿到库里的密文也不能直接当访问码用
     */
    public boolean matchesCode(SiteEntity site, String submitted) {
        String expected = site.getAccessCodeHash();
        if (!StringUtils.hasText(expected) || submitted == null) {
            return false;
        }
        String actual = SiteEntity.hashAccessCode(submitted);
        if (actual == null) {
            return false;
        }
        return MessageDigest.isEqual(expected.getBytes(StandardCharsets.US_ASCII),
                actual.getBytes(StandardCharsets.US_ASCII));
    }

    /**
     * 本次请求是否通过 query 携带了访问码（需要种 Cookie 并回到干净地址）
     */
    public boolean submittedCodeInQuery(HttpServletRequest request) {
        return StringUtils.hasText(trimToNull(request.getParameter(CODE_PARAM)));
    }

    public void grantAccess(HttpServletResponse response, SiteEntity site) {
        if (!SiteEntity.ACCESS_MODE_CODE.equals(site.getAccessMode()) || !hasConfiguredCode(site)) {
            return;
        }
        Duration ttl = Duration.ofDays(siteProperties.getCookieMaxAgeDays());
        String token = siteSessionToken.issue(site, Instant.now().plus(ttl));
        ResponseCookie cookie = ResponseCookie.from(cookieName(site.getSiteKey()), token)
                .path("/s/" + site.getSiteKey())
                .maxAge(ttl)
                .httpOnly(true)
                .secure(siteProperties.isCookieSecure())
                .sameSite("Strict")
                .build();
        response.addHeader(HttpHeaders.SET_COOKIE, cookie.toString());
        log.info("站点访问解锁: siteKey={}, maxAgeDays={}", site.getSiteKey(), siteProperties.getCookieMaxAgeDays());
    }

    public void revokeAccess(HttpServletResponse response, SiteEntity site) {
        ResponseCookie cookie = ResponseCookie.from(cookieName(site.getSiteKey()), "")
                .path("/s/" + site.getSiteKey())
                .maxAge(Duration.ZERO)
                .httpOnly(true)
                .secure(siteProperties.isCookieSecure())
                .sameSite("Strict")
                .build();
        response.addHeader(HttpHeaders.SET_COOKIE, cookie.toString());
    }

    /**
     * 安全与缓存响应头。站点与管理台同源，CSP sandbox 让站点脚本运行在 opaque origin，
     * 读不到管理台 localStorage 凭证；站点可用 {@code sandboxEnabled} 覆盖全局开关，
     * 覆盖为 false 时站点脚本即可访问同源存储，属于管理员的显式取舍。
     */
    public void applySecurityHeaders(HttpServletResponse response, SiteEntity site, String resourcePath) {
        response.setHeader("X-Content-Type-Options", "nosniff");
        List<String> policies = new ArrayList<>();
        if (useSandbox(site)) {
            // 不给 allow-same-origin：站点内脚本无法访问同源存储
            policies.add("sandbox allow-scripts allow-forms allow-popups allow-modals allow-popups-to-escape-sandbox");
        }
        // 用 frame-ancestors 而不是 X-Frame-Options：管理台与站点常不同端口，SAMEORIGIN 会连自己的预览抽屉一起挡掉
        policies.add("frame-ancestors " + siteProperties.getFrameAncestors());
        response.setHeader("Content-Security-Policy", String.join("; ", policies));
        response.setHeader("Referrer-Policy", "no-referrer");
        response.setHeader(HttpHeaders.CACHE_CONTROL, cacheControl(resourcePath));
    }

    /**
     * 站点可托管的文件类型：无扩展名（站点入口或目录）不受限，带扩展名的必须在白名单内，
     * 避免有人手工往站点目录里放脚本或可执行文件后被同源访问到
     */
    public boolean allowedResource(String resourcePath) {
        String extension = FileNameUtil.extension(resourcePath);
        return extension.isEmpty() || siteProperties.getAllowedExtensions().contains(extension);
    }

    /**
     * 缓存分级：HTML 会被 AI 反复覆写，必须 no-cache；图片字体这类稳定资源才用 max-age
     */
    private String cacheControl(String resourcePath) {
        String extension = FileNameUtil.extension(resourcePath);
        int cacheSeconds = siteProperties.getCacheSeconds();
        boolean cacheable = cacheSeconds > 0 && !FileTypes.HTML.equals(extension) && !FileTypes.HTM.equals(extension);
        return cacheable ? "public, max-age=" + cacheSeconds : "no-cache, must-revalidate";
    }

    /**
     * 站点级覆盖优先，未覆盖（含站点未知）时跟随全局配置
     */
    private boolean useSandbox(SiteEntity site) {
        if (site == null || site.getSandboxEnabled() == null) {
            return siteProperties.isSandbox();
        }
        return Boolean.TRUE.equals(site.getSandboxEnabled());
    }

    /**
     * 去掉 code 参数后的同源相对地址，用于把访问码从地址栏与浏览器历史中抹掉
     */
    public String cleanLocation(HttpServletRequest request) {
        StringBuilder sb = new StringBuilder(request.getRequestURI());
        String query = request.getQueryString();
        if (StringUtils.hasText(query)) {
            StringBuilder rest = new StringBuilder();
            for (String pair : query.split("&")) {
                if (pair.isEmpty() || pair.regionMatches(true, 0, CODE_PARAM + "=", 0, CODE_PARAM.length() + 1)) {
                    continue;
                }
                if (rest.length() > 0) {
                    rest.append('&');
                }
                rest.append(pair);
            }
            if (rest.length() > 0) {
                sb.append('?').append(rest);
            }
        }
        return sb.toString();
    }

    /**
     * 请求是否落在站点根地址（/s/{siteKey} 或 /s/{siteKey}/），只有根地址需要跳解锁页
     */
    public boolean isSiteRoot(HttpServletRequest request, String siteKey) {
        return locationWithoutCode(request).equals("/s/" + siteKey)
                || locationWithoutCode(request).equals("/s/" + siteKey + "/");
    }

    /**
     * 未解锁的站点根地址重定向到解锁页，解锁后回到入口文件
     */
    public void redirectToGate(HttpServletRequest request, HttpServletResponse response, SiteEntity site) throws IOException {
        String contextPath = request.getContextPath();
        String next = entryTarget(contextPath, site.getSiteKey(), site.getEntryPage());
        response.sendRedirect(contextPath + "/gate/" + site.getSiteKey()
                + "?next=" + URLEncoder.encode(next, StandardCharsets.UTF_8));
    }

    public String entryTarget(String contextPath, String siteKey, String entryPage) {
        return contextPath + "/s/" + siteKey + "/" + encodePath(entryPage);
    }

    /**
     * 入口文件允许多级路径，逐段转义保留分隔符
     */
    private static String encodePath(String path) {
        String[] segments = path.split("/");
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < segments.length; i++) {
            if (i > 0) {
                sb.append('/');
            }
            sb.append(URLEncoder.encode(segments[i], StandardCharsets.UTF_8).replace("+", "%20"));
        }
        return sb.toString();
    }

    public String cookieName(String siteKey) {
        return COOKIE_PREFIX + siteKey;
    }

    private String locationWithoutCode(HttpServletRequest request) {
        String path = request.getRequestURI();
        String contextPath = request.getContextPath();
        if (contextPath != null && !contextPath.isEmpty() && path.startsWith(contextPath)) {
            path = path.substring(contextPath.length());
        }
        return path;
    }

    private String readCookie(HttpServletRequest request, String name) {
        Cookie[] cookies = request.getCookies();
        if (cookies == null) {
            return null;
        }
        for (Cookie cookie : cookies) {
            if (name.equals(cookie.getName())) {
                return cookie.getValue();
            }
        }
        return null;
    }

    private String trimToNull(String value) {
        return StringUtils.hasText(value) ? value.trim() : null;
    }
}
