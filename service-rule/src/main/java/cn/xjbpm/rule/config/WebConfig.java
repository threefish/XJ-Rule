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

package cn.xjbpm.rule.config;

import cn.xjbpm.rule.interceptor.AuthInterceptor;
import cn.xjbpm.rule.interceptor.SiteAccessInterceptor;
import cn.xjbpm.rule.properties.CorsProperties;
import cn.xjbpm.rule.properties.SiteProperties;
import lombok.AllArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;
import org.springframework.web.servlet.config.annotation.CorsRegistry;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.ResourceHandlerRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

import java.util.List;

/**
 * @author 黄川 huchuc@vip.qq.com
 */
@Slf4j
@Component
@AllArgsConstructor
public class WebConfig implements WebMvcConfigurer {

    private final AuthInterceptor authInterceptor;
    private final SiteAccessInterceptor siteAccessInterceptor;
    private final SiteProperties siteProperties;
    private final CorsProperties corsProperties;

    /**
     * 注册拦截器
     * 拦截所有 /manage/** 开头的请求
     */
    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        registry.addInterceptor(authInterceptor)
                .addPathPatterns("/manage/**", "/api/agentx/**")
                .excludePathPatterns("/manage/login")
                .excludePathPatterns("/manage/refresh")
                .excludePathPatterns("/openapi/**")
                .excludePathPatterns("/public/**")
                .excludePathPatterns("/manage/ruleflow/files/access/*")
                .excludePathPatterns("/s/**")
                .excludePathPatterns("/gate/**");
        // 站点自身的门禁（站点存在性、启用状态、访问码），与登录态无关
        registry.addInterceptor(siteAccessInterceptor)
                .addPathPatterns("/s/**");
    }

    /**
     * 站点静态资源直接由资源处理器输出，保留 Last-Modified/304 与 MIME 推断能力。
     * <p>
     * Cache-Control 由 {@link SiteAccessInterceptor} 统一设置，此处不再配置缓存周期。
     */
    @Override
    public void addResourceHandlers(ResourceHandlerRegistry registry) {
        String location = siteProperties.siteRoot().toUri().toString();
        if (!location.endsWith("/")) {
            location = location + "/";
        }
        registry.addResourceHandler("/s/**").addResourceLocations(location);
    }

    /**
     * 跨域白名单：只允许显式配置的前端源携带凭证访问。
     * 未配置时不再注册 {@code /**} 映射（同源访问不受影响），避免通配符 + credentials 把登录态暴露给任意站点；
     * {@code /d/**} 的站点提交是例外，与前端源配置无关。
     */
    @Override
    public void addCorsMappings(CorsRegistry registry) {
        // 站点表单提交必须排在最前：sandbox 站点是 opaque origin，请求带 Origin: null，
        // 与前端源白名单无关；不带凭证，仅放行提交本身。Spring 按注册顺序取第一个匹配的映射。
        registry.addMapping("/d/**")
                .allowedOrigins("null")
                .allowCredentials(false)
                .allowedMethods("POST", "OPTIONS")
                .allowedHeaders("*")
                .maxAge(3600);
        List<String> configured = corsProperties.getAllowedOrigins();
        List<String> origins = configured == null ? List.of()
                : configured.stream()
                .filter(StringUtils::hasText)
                .map(String::trim)
                .filter(origin -> !"*".equals(origin))
                .distinct()
                .toList();
        if (origins.isEmpty()) {
            if (configured != null && !configured.isEmpty()) {
                log.warn("跨域配置不包含有效源（通配符已被忽略），已禁用跨域访问: {}", configured);
            }
            return;
        }
        registry.addMapping("/**")
                .allowedOrigins(origins.toArray(new String[0]))
                .allowCredentials(true)
                .allowedMethods("GET", "POST", "PUT", "PATCH", "DELETE", "OPTIONS")
                .allowedHeaders("*")
                .exposedHeaders("Content-Disposition", TraceIdFilter.HEADER)
                .maxAge(3600);
    }

}