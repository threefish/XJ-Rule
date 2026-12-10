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


package cn.xjbpm.rule.common.utils.http;

import cn.xjbpm.rule.common.utils.StringUtils;
import lombok.extern.slf4j.Slf4j;
import org.apache.hc.client5.http.config.ConnectionConfig;
import org.apache.hc.client5.http.config.RequestConfig;
import org.apache.hc.client5.http.impl.classic.HttpClientBuilder;
import org.apache.hc.client5.http.impl.classic.HttpClients;
import org.apache.hc.client5.http.impl.io.PoolingHttpClientConnectionManagerBuilder;
import org.apache.hc.core5.http.HttpHost;
import org.apache.hc.core5.util.Timeout;
import org.springframework.http.client.ClientHttpRequestFactory;
import org.springframework.http.client.HttpComponentsClientHttpRequestFactory;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.web.client.DefaultResponseErrorHandler;
import org.springframework.web.client.RestTemplate;

import java.io.IOException;
import java.net.HttpURLConnection;
import java.net.InetSocketAddress;
import java.net.Proxy;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * @author 黄川 huchuc@vip.qq.com
 */
@Slf4j
public final class RestTemplateFactory {


    /**
     * 最大缓存容量
     */
    private static final int MAX_CACHE_SIZE = 100;

    /**
     * 使用线程安全的 LinkedHashMap 实现 LRU 缓存
     */
    private static final Map<String, RestTemplate> CACHE = Collections.synchronizedMap(
            new LinkedHashMap<>(MAX_CACHE_SIZE, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<String, RestTemplate> eldest) {
                    return size() > MAX_CACHE_SIZE;
                }
            }
    );

    private RestTemplateFactory() {
    }

    public static RestTemplate getRestTemplate() {
        return getRestTemplate(TimeoutOptions.DEFAULT);
    }

    /**
     * 获取 RestTemplate
     */
    public static RestTemplate getRestTemplate(TimeoutOptions options) {
        // 缓存键包含超时设置和代理完整地址
        String key = String.format("%d_%d_%s",
                options.getConnectTimeout(),
                options.getReadTimeout(),
                options.getProxyHost() != null ? options.getProxyHost() : "none");

        return CACHE.computeIfAbsent(key, k -> create(options));
    }

    /**
     * 创建 RestTemplate
     */
    private static RestTemplate create(TimeoutOptions options) {
        RestTemplate restTemplate = new RestTemplate(createRequestFactory(options));
        restTemplate.setErrorHandler(new DefaultResponseErrorHandler() {
            @Override
            public boolean hasError(org.springframework.http.client.ClientHttpResponse response) {
                return false;
            }
        });
        return restTemplate;
    }

    private static ClientHttpRequestFactory createRequestFactory(TimeoutOptions options) {
        ProxySpec proxy = parseProxy(options.getProxyHost());
        // SOCKS 代理由代理侧解析目标，IP 固定不适用；保留原实现避免行为变化
        if (proxy != null && proxy.type() == Proxy.Type.SOCKS) {
            return legacyRequestFactory(options, proxy);
        }

        HttpClientBuilder builder = HttpClients.custom().disableRedirectHandling();
        PoolingHttpClientConnectionManagerBuilder connectionManager = PoolingHttpClientConnectionManagerBuilder.create()
                .setDefaultConnectionConfig(ConnectionConfig.custom()
                        .setConnectTimeout(Timeout.ofMilliseconds(options.getConnectTimeout()))
                        .build());
        if (proxy != null) {
            // HTTP 代理下由代理解析目标域名，本地无法固定 IP；出口安全由管理员配置的代理保证
            builder.setProxy(new HttpHost(proxy.host(), proxy.port()));
        } else {
            connectionManager.setDnsResolver(SsrfDnsResolver.INSTANCE);
        }
        builder.setConnectionManager(connectionManager.build());
        builder.setDefaultRequestConfig(RequestConfig.custom()
                .setResponseTimeout(Timeout.ofMilliseconds(options.getReadTimeout()))
                .build());

        HttpComponentsClientHttpRequestFactory factory =
                new HttpComponentsClientHttpRequestFactory(builder.build());
        factory.setConnectTimeout(options.getConnectTimeout());
        factory.setReadTimeout(options.getReadTimeout());
        return factory;
    }

    /**
     * 旧实现：仅用于 SOCKS 代理场景
     */
    private static ClientHttpRequestFactory legacyRequestFactory(TimeoutOptions options, ProxySpec proxy) {
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory() {
            @Override
            protected void prepareConnection(HttpURLConnection connection, String httpMethod)
                    throws IOException {
                super.prepareConnection(connection, httpMethod);
                // 不跟随跳转，避免 3xx 绕过出站校验
                connection.setInstanceFollowRedirects(false);
            }
        };
        factory.setProxy(new Proxy(proxy.type(), new InetSocketAddress(proxy.host(), proxy.port())));
        factory.setConnectTimeout(options.getConnectTimeout());
        factory.setReadTimeout(options.getReadTimeout());
        return factory;
    }

    /**
     * 代理地址格式：{@code TYPE:host:port}，TYPE 为 HTTP 或 SOCKS
     */
    private static ProxySpec parseProxy(String proxyAddr) {
        if (StringUtils.isBlank(proxyAddr)) {
            return null;
        }
        try {
            String[] split = proxyAddr.split(":");
            return new ProxySpec(Proxy.Type.valueOf(split[0]), split[1], Integer.parseInt(split[2]));
        } catch (Exception e) {
            log.error("代理地址格式错误", e);
            return null;
        }
    }

    private record ProxySpec(Proxy.Type type, String host, int port) {
    }
}
