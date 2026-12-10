/**
 * Copyright 2025 threefish.
 * <p>
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 * <p>
 * http://www.apache.org/licenses/LICENSE-2.0
 */
package cn.xjbpm.rule.config;

import cn.xjbpm.rule.interceptor.AuthInterceptor;
import cn.xjbpm.rule.interceptor.SiteAccessInterceptor;
import cn.xjbpm.rule.properties.CorsProperties;
import cn.xjbpm.rule.properties.SiteProperties;
import org.junit.jupiter.api.Test;
import org.springframework.web.cors.CorsConfiguration;
import org.springframework.web.servlet.config.annotation.CorsRegistry;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.mockito.Mockito.mock;

/**
 * 跨域白名单回归测试（P1-8 的 Phase 0 部分）
 */
class CorsConfigTest {

    @Test
    void onlyConfiguredOriginsAreAllowed() {
        CorsProperties properties = new CorsProperties();
        WebConfig config = config(properties);
        ExposedCorsRegistry registry = new ExposedCorsRegistry();

        config.addCorsMappings(registry);

        Map<String, CorsConfiguration> configurations = registry.configurations();
        CorsConfiguration cors = configurations.get("/**");
        assertEquals(List.of("http://127.0.0.1:3000", "http://localhost:3000"), cors.getAllowedOrigins());
        assertEquals(Boolean.TRUE, cors.getAllowCredentials());
    }

    @Test
    void sandboxSiteSubmitAllowsOpaqueOrigin() {
        CorsProperties properties = new CorsProperties();
        WebConfig config = config(properties);
        ExposedCorsRegistry registry = new ExposedCorsRegistry();

        config.addCorsMappings(registry);

        CorsConfiguration submit = registry.configurations().get("/d/**");
        assertEquals(List.of("null"), submit.getAllowedOrigins(),
                "sandbox 站点提交带 Origin: null，必须单独放行");
        assertEquals(Boolean.FALSE, submit.getAllowCredentials(), "公开提交口不放行凭证");
        assertEquals(List.of("POST", "OPTIONS"), submit.getAllowedMethods());
    }

    @Test
    void sandboxSubmitConfigSurvivesEmptyWhitelist() {
        CorsProperties properties = new CorsProperties();
        properties.setAllowedOrigins(new ArrayList<>());
        WebConfig config = config(properties);
        ExposedCorsRegistry registry = new ExposedCorsRegistry();

        config.addCorsMappings(registry);

        assertNotNull(registry.configurations().get("/d/**"),
                "管理端跨域被禁用也不影响站点表单提交");
        assertNull(registry.configurations().get("/**"));
    }

    @Test
    void wildcardOriginIsIgnoredAndDisablesCors() {
        CorsProperties properties = new CorsProperties();
        properties.setAllowedOrigins(new ArrayList<>(List.of("*")));
        WebConfig config = config(properties);
        ExposedCorsRegistry registry = new ExposedCorsRegistry();

        config.addCorsMappings(registry);

        assertNull(registry.configurations().get("/**"),
                "通配符不能与 credentials 同时生效，必须直接禁用跨域");
    }

    @Test
    void emptyWhitelistDisablesCors() {
        CorsProperties properties = new CorsProperties();
        properties.setAllowedOrigins(new ArrayList<>());
        WebConfig config = config(properties);
        ExposedCorsRegistry registry = new ExposedCorsRegistry();

        config.addCorsMappings(registry);

        assertNull(registry.configurations().get("/**"));
    }

    private WebConfig config(CorsProperties properties) {
        return new WebConfig(mock(AuthInterceptor.class), mock(SiteAccessInterceptor.class),
                new SiteProperties(), properties);
    }

    /**
     * Spring 将 getCorsConfigurations 声明为 protected，测试通过子类读取结果
     */
    private static class ExposedCorsRegistry extends CorsRegistry {
        Map<String, CorsConfiguration> configurations() {
            return getCorsConfigurations();
        }
    }
}
