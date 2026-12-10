/**
 * Copyright 2025 threefish.
 * <p>
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 * <p>
 * http://www.apache.org/licenses/LICENSE-2.0
 */
package cn.xjbpm.rule.api;

import cn.xjbpm.rule.properties.SiteProperties;
import cn.xjbpm.rule.repository.entity.SiteEntity;
import cn.xjbpm.rule.service.ClientIpResolver;
import cn.xjbpm.rule.service.SiteAccessGuard;
import cn.xjbpm.rule.service.SiteDataService;
import cn.xjbpm.rule.vo.SiteDataVO;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import org.springframework.util.StringUtils;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

/**
 * 站点表单提交入口（免鉴权）
 * <p>
 * 写在 {@code /d/} 而不是 {@code /s/} 下：静态托管路径永远只读，写请求混进同一前缀会让
 * {@link cn.xjbpm.rule.interceptor.SiteAccessInterceptor} 的边界变得含糊。
 * <p>
 * 这个口子必须公开：站点页面在 CSP sandbox 里运行于 opaque origin，读不到访问码 Cookie，
 * 所以写是公开的低风险动作（有校验、蜜罐、限流、配额），读与删只留在管理端。
 * 返回体只有一层 {@code {ok,id,message}}，让页面 JS 不必判断 HTTP 状态码就能给用户一句话。
 * <p>
 * 跨域由 {@link cn.xjbpm.rule.config.WebConfig} 的全局映射负责，这里不加 {@code @CrossOrigin}：
 * 它与全局的 {@code allowCredentials(true)} 合并后会变成 {@code origins("*")+credentials}，
 * Spring 在请求派发阶段就抛异常，提交接口直接 500。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
@Slf4j
@RestController
@RequiredArgsConstructor
public class SiteDataApi {

    private final SiteProperties siteProperties;
    private final SiteAccessGuard siteAccessGuard;
    private final SiteDataService siteDataService;
    private final ClientIpResolver clientIpResolver;
    private final ObjectMapper objectMapper;

    @PostMapping("/d/{siteKey}/{formKey}")
    public ResponseEntity<SiteDataVO.SubmitResult> submit(@PathVariable String siteKey,
                                                         @PathVariable String formKey,
                                                         HttpServletRequest request,
                                                         HttpServletResponse response) throws IOException {
        response.setHeader(HttpHeaders.CACHE_CONTROL, "no-store");
        SiteEntity site = siteProperties.isDataEnabled() ? siteAccessGuard.resolveSite(siteKey) : null;
        if (site == null) {
            log.info("站点提交被拒（站点不可用或数据收集已关闭）: siteKey={}, formKey={}", siteKey, formKey);
            return ResponseEntity.notFound().build();
        }
        Map<String, Object> raw;
        try {
            raw = parseBody(readBody(request), request.getContentType());
        } catch (IllegalArgumentException e) {
            log.info("站点提交载荷无法解析: siteKey={}, formKey={}, cause={}", siteKey, formKey, e.getMessage());
            return ResponseEntity.badRequest().body(fail(e.getMessage()));
        }
        try {
            return ResponseEntity.ok(siteDataService.submit(site, formKey, raw, clientInfo(request)));
        } catch (IllegalArgumentException e) {
            // 字段校验没过、命中蜜罐之外的限流与配额：对外只是一句提示，不值得让页面区分状态码
            log.info("站点提交未通过校验: siteKey={}, formKey={}, cause={}", siteKey, formKey, e.getMessage());
            return ResponseEntity.ok(fail(e.getMessage()));
        } catch (Exception e) {
            log.error("站点提交异常: siteKey={}, formKey={}", siteKey, formKey, e);
            return ResponseEntity.internalServerError().body(fail("提交失败，请稍后再试"));
        }
    }

    private SiteDataVO.SubmitResult fail(String message) {
        SiteDataVO.SubmitResult result = new SiteDataVO.SubmitResult();
        result.setOk(false);
        result.setMessage(StringUtils.hasText(message) ? message : "提交未成功");
        return result;
    }

    /**
     * 先按字节数截断再解析：公开接口不能指望调用方自觉
     */
    private String readBody(HttpServletRequest request) throws IOException {
        int maxBytes = siteProperties.getMaxSubmitBodyKb() * 1024;
        ByteArrayOutputStream buffer = new ByteArrayOutputStream();
        try (InputStream in = request.getInputStream()) {
            byte[] chunk = new byte[4096];
            int read;
            int total = 0;
            while ((read = in.read(chunk)) > 0) {
                total += read;
                if (total > maxBytes) {
                    throw new IllegalArgumentException("提交内容过大，请精简后重试");
                }
                buffer.write(chunk, 0, read);
            }
        }
        return buffer.toString(StandardCharsets.UTF_8);
    }

    /**
     * 两种载荷形状：JSON（页面用 {@code content-type: text/plain} 发，避开 CORS 预检）和表单原生编码
     */
    private Map<String, Object> parseBody(String body, String contentType) {
        if (!StringUtils.hasText(body)) {
            throw new IllegalArgumentException("提交内容为空");
        }
        if (contentType != null && contentType.toLowerCase(Locale.ROOT)
                .startsWith("application/x-www-form-urlencoded")) {
            return parseForm(body);
        }
        try {
            return objectMapper.readValue(body, new TypeReference<LinkedHashMap<String, Object>>() {
            });
        } catch (Exception e) {
            throw new IllegalArgumentException("提交内容需为 JSON 或表单编码");
        }
    }

    /**
     * 原生 form 提交：重复字段取第一次出现的值，checkbox 未勾选时压根不会有这个键
     */
    private Map<String, Object> parseForm(String body) {
        Map<String, Object> values = new LinkedHashMap<>();
        for (String pair : body.split("&")) {
            if (pair.isEmpty()) {
                continue;
            }
            int index = pair.indexOf('=');
            String name = decode(index < 0 ? pair : pair.substring(0, index));
            String value = index < 0 ? "" : decode(pair.substring(index + 1));
            if (StringUtils.hasText(name)) {
                values.putIfAbsent(name, value);
            }
        }
        return values;
    }

    private String decode(String text) {
        try {
            return URLDecoder.decode(text, StandardCharsets.UTF_8);
        } catch (IllegalArgumentException e) {
            return text;
        }
    }

    /**
     * 来源信息全部取自请求头：访客能伪装的只有 UA 文案，地址由服务自己看见才算
     * <p>
     * IP 走 {@link ClientIpResolver}：只有直连地址命中 {@code rule.auth.trusted-proxies}
     * 时才采信 {@code X-Forwarded-For}，与登录限流共用同一套信任规则
     */
    private SiteDataVO.ClientInfo clientInfo(HttpServletRequest request) {
        SiteDataVO.ClientInfo client = new SiteDataVO.ClientInfo();
        client.setIp(clientIpResolver.resolve(request));
        client.setUa(request.getHeader(HttpHeaders.USER_AGENT));
        client.setReferer(request.getHeader(HttpHeaders.REFERER));
        return client;
    }
}
