/**
 * Copyright 2025 threefish.
 * <p>
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 * <p>
 * http://www.apache.org/licenses/LICENSE-2.0
 */

package cn.xjbpm.rule.service;

import cn.xjbpm.rule.properties.RuleProperties;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.support.ServletUriComponentsBuilder;

/**
 * 文件公开访问链接构建器
 * <p>
 * 优先使用 rule.baseUrl 配置项；未配置时从当前 HTTP 请求自动检测。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class FileAccessUrlHelper {

    private final RuleProperties ruleProperties;

    public String buildAccessUrl(String accessCode) {
        return resolveBaseUrl() + "/manage/ruleflow/files/access/" + accessCode;
    }

    /**
     * 站点入口地址，末尾带斜杠，可直接拼接站点内相对路径
     */
    public String buildSiteUrl(String siteKey) {
        return resolveBaseUrl() + "/s/" + siteKey + "/";
    }

    /**
     * 站点表单提交地址。走 /d/ 而不是 /s/：静态托管路径永远不接受写请求
     */
    public String buildSiteDataUrl(String siteKey, String formKey) {
        return resolveBaseUrl() + "/d/" + siteKey + "/" + formKey;
    }

    private String resolveBaseUrl() {
        String configured = ruleProperties.getBaseUrl();
        if (configured != null && !configured.isBlank()) {
            return configured.replaceAll("/+$", "");
        }
        try {
            return ServletUriComponentsBuilder.fromCurrentContextPath().build().toUriString().replaceAll("/+$", "");
        } catch (Exception e) {
            log.warn("无法检测当前请求地址，使用默认 localhost:8080。建议配置 rule.baseUrl");
            return "http://localhost:8080";
        }
    }
}
