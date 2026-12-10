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

package cn.xjbpm.rule.api;

import cn.xjbpm.rule.repository.entity.SiteEntity;
import cn.xjbpm.rule.service.SiteAccessGuard;
import cn.xjbpm.rule.utils.SiteGatePage;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpHeaders;
import org.springframework.util.StringUtils;
import org.springframework.web.bind.annotation.*;

import java.io.IOException;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 站点访问码解锁页（免鉴权）
 * <p>
 * 独立于 {@code /s/**} 前缀，避免与静态资源映射互相干扰，也避免解锁失败时资源拦截器把页面当成文件处理。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
@Slf4j
@RestController
@RequiredArgsConstructor
public class SiteGateApi {

    private static final int MAX_ATTEMPTS = 20;
    private static final Duration ATTEMPT_WINDOW = Duration.ofMinutes(10);

    /**
     * 失败次数按 IP+站点 计数。访问码为 6 位去歧义字符集（约 10 亿组合），此处只需挡住慢速枚举
     */
    private final Map<String, Attempt> attempts = new ConcurrentHashMap<>();

    private final SiteAccessGuard siteAccessGuard;

    @GetMapping("/gate/{siteKey}")
    public void unlockPage(@PathVariable String siteKey,
                           @RequestParam(required = false) String next,
                           HttpServletRequest request,
                           HttpServletResponse response) throws IOException {
        SiteEntity site = siteAccessGuard.resolveSite(siteKey);
        if (site == null) {
            response.sendError(HttpServletResponse.SC_NOT_FOUND);
            return;
        }
        if (SiteEntity.ACCESS_MODE_CODE.equals(site.getAccessMode()) && !siteAccessGuard.hasConfiguredCode(site)) {
            writeMisconfigured(response, site);
            return;
        }
        writeGate(response, site, safeNext(next, siteKey, request.getContextPath()), null, request.getContextPath());
    }

    @PostMapping("/gate/{siteKey}")
    public void verify(@PathVariable String siteKey,
                       @RequestParam(required = false) String code,
                       @RequestParam(required = false) String next,
                       HttpServletRequest request,
                       HttpServletResponse response) throws IOException {
        SiteEntity site = siteAccessGuard.resolveSite(siteKey);
        if (site == null) {
            response.sendError(HttpServletResponse.SC_NOT_FOUND);
            return;
        }
        String contextPath = request.getContextPath();
        String target = safeNext(next, siteKey, contextPath);
        if (SiteEntity.ACCESS_MODE_PUBLIC.equals(site.getAccessMode())) {
            response.sendRedirect(target);
            return;
        }
        String key = request.getRemoteAddr() + "|" + siteKey;
        if (locked(key)) {
            log.warn("站点访问码尝试次数超限: siteKey={}, ip={}", siteKey, request.getRemoteAddr());
            writeGate(response, site, target, "尝试次数过多，请 10 分钟后再试", contextPath);
            return;
        }
        if (!siteAccessGuard.hasConfiguredCode(site)) {
            writeMisconfigured(response, site);
            return;
        }
        if (siteAccessGuard.matchesCode(site, code == null ? null : code.trim())) {
            attempts.remove(key);
            siteAccessGuard.grantAccess(response, site);
            log.info("站点访问码校验通过: siteKey={}, ip={}", siteKey, request.getRemoteAddr());
            response.sendRedirect(target);
            return;
        }
        recordFailure(key);
        log.info("站点访问码校验失败: siteKey={}, ip={}", siteKey, request.getRemoteAddr());
        response.setStatus(HttpServletResponse.SC_UNAUTHORIZED);
        writeGate(response, site, target, "访问码不正确", contextPath);
    }

    /**
     * 访问码模式但码为空：配置错误必须显式报错，不能退化成公开站点
     */
    private void writeMisconfigured(HttpServletResponse response, SiteEntity site) throws IOException {
        response.setStatus(HttpServletResponse.SC_SERVICE_UNAVAILABLE);
        response.setContentType("text/html;charset=UTF-8");
        response.setHeader(HttpHeaders.CACHE_CONTROL, "no-store");
        response.setHeader("X-Frame-Options", "DENY");
        response.getWriter().write(SiteGatePage.misconfigured(site.getName()));
    }

    private void writeGate(HttpServletResponse response, SiteEntity site, String next, String error, String contextPath) throws IOException {
        response.setContentType("text/html;charset=UTF-8");
        response.setHeader(HttpHeaders.CACHE_CONTROL, "no-store");
        response.setHeader("X-Frame-Options", "DENY");
        response.getWriter().write(SiteGatePage.unlock(site.getName(),
                contextPath + "/gate/" + site.getSiteKey(), error, next));
    }

    /**
     * next 只接受本站点自身的同源子路径，杜绝开放重定向
     */
    private String safeNext(String next, String siteKey, String contextPath) {
        String fallback = contextPath + "/s/" + siteKey + "/";
        if (!StringUtils.hasText(next)) {
            return fallback;
        }
        String candidate = next.trim();
        String prefix = fallback;
        if (candidate.startsWith("//") || !candidate.startsWith(prefix)) {
            return fallback;
        }
        String rest = candidate.substring(prefix.length());
        if (rest.contains("..") || !rest.matches("[A-Za-z0-9._~%!$&'()*+,;=:@/-]*")) {
            return fallback;
        }
        return candidate;
    }

    private boolean locked(String key) {
        Attempt attempt = attempts.get(key);
        return attempt != null && attempt.count() >= MAX_ATTEMPTS && attempt.windowStart().plus(ATTEMPT_WINDOW).isAfter(Instant.now());
    }

    private void recordFailure(String key) {
        Instant now = Instant.now();
        if (attempts.size() > 5000) {
            attempts.entrySet().removeIf(entry -> entry.getValue().windowStart().plus(ATTEMPT_WINDOW).isBefore(now));
        }
        attempts.compute(key, (k, old) -> old == null || old.windowStart().plus(ATTEMPT_WINDOW).isBefore(now)
                ? new Attempt(1, now)
                : new Attempt(old.count() + 1, old.windowStart()));
    }

    private record Attempt(int count, Instant windowStart) {
    }
}
