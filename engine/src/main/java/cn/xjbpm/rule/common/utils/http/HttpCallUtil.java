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

import cn.hutool.core.collection.CollUtil;
import cn.xjbpm.rule.common.utils.HttpHeaderUtils;
import cn.xjbpm.rule.common.utils.JsonUtils;
import cn.xjbpm.rule.common.utils.LogMaskUtils;
import cn.xjbpm.rule.common.utils.StringUtils;
import cn.xjbpm.rule.common.utils.TimeFormatUtil;
import cn.xjbpm.rule.engine.aviator.functions.UrlUtils;
import jakarta.validation.constraints.NotNull;
import lombok.extern.slf4j.Slf4j;
import org.springframework.core.io.Resource;
import org.springframework.http.*;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestTemplate;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.function.BiConsumer;

/**
 * @author 黄川 huchuc@vip.qq.com
 */
@Slf4j
public final class HttpCallUtil {

    /** 错误响应体只需要用于报错，超长部分直接丢弃 */
    private static final int MAX_ERROR_BODY_BYTES = 64 * 1024;

    private HttpCallUtil() {
    }

    public static HttpCallResult execute(
            HttpMethod method,
            String url,
            Object body,
            Map<String, String> headers,
            Map<String, ?> uriVariables,
            TimeoutOptions timeout) {
        SsrfValidator.validate(url);
        HttpHeaders httpHeaders = buildHeaders(headers);
        long currentTimeMillis = System.currentTimeMillis();
        try {
            RestTemplate restTemplate = getRestTemplate(timeout);
            HttpEntity<?> entity =
                    body == null ? new HttpEntity<>(httpHeaders)
                                 : new HttpEntity<>(body, httpHeaders);
            ResponseEntity<String> response = restTemplate.exchange(
                    url,
                    method,
                    entity,
                    String.class,
                    uriVariables == null ? Collections.emptyMap() : uriVariables
            );

            return toResult(response);

        } catch (ResourceAccessException e) {
            throw new HttpCallException(method.name(), url,
                    "HTTP " + method.name() + " timeout or connection error", e);
        } catch (RestClientException e) {
            throw new HttpCallException(method.name(), url,
                    "HTTP " + method.name() + " failed", e);
        } finally {
            log.info("HttpCallCost：{},method:{},url:{},headers:{},bodyLength:{}", TimeFormatUtil.formatMs(System.currentTimeMillis() - currentTimeMillis), method,
                    LogMaskUtils.maskUrl(url), LogMaskUtils.maskHeaders(httpHeaders), bodyLength(body));
        }
    }

    /**
     * 有界执行器：整个响应体读入内存前先受 maxResponseBytes 约束，超过立即中止。
     * 用于抓取网页这类"内容来源不可信、体积不可控"的场景。
     */
    public static HttpCallResult executeBounded(
            HttpMethod method,
            String url,
            Object body,
            Map<String, String> headers,
            Map<String, ?> uriVariables,
            TimeoutOptions timeout,
            int maxResponseBytes) {
        SsrfValidator.validate(url);
        try {
            RestTemplate restTemplate = getRestTemplate(timeout);
            HttpHeaders httpHeaders = buildHeaders(headers);
            HttpEntity<?> entity =
                    body == null ? new HttpEntity<>(httpHeaders)
                                 : new HttpEntity<>(body, httpHeaders);
            ResponseEntity<Resource> response = restTemplate.exchange(
                    url,
                    method,
                    entity,
                    Resource.class,
                    uriVariables == null ? Collections.emptyMap() : uriVariables
            );
            Map<String, Object> resultHeaders = HttpHeaderUtils.toCamelCaseMap(response.getHeaders());
            byte[] bytes = new byte[0];
            if (response.getBody() != null) {
                try (InputStream in = response.getBody().getInputStream()) {
                    bytes = readBounded(in, maxResponseBytes, true);
                }
            }
            MediaType contentType = response.getHeaders().getContentType();
            Charset charset = contentType != null && contentType.getCharset() != null
                    ? contentType.getCharset() : StandardCharsets.UTF_8;
            return new HttpCallResult(response.getStatusCode().value(),
                    new String(bytes, charset), resultHeaders);
        } catch (ResourceAccessException e) {
            throw new HttpCallException(method.name(), url,
                    "HTTP " + method.name() + " timeout or connection error", e);
        } catch (RestClientException e) {
            throw new HttpCallException(method.name(), url,
                    "HTTP " + method.name() + " failed", e);
        } catch (IOException e) {
            throw new HttpCallException(method.name(), url, "读取响应失败", e);
        }
    }

    /**
     * 流式读取上限。
     *
     * @param failOnOverflow true 时超限抛异常；false 时只保留前 limit 字节
     */
    static byte[] readBounded(InputStream in, int limit, boolean failOnOverflow) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream(Math.min(limit, 8192));
        byte[] buffer = new byte[8192];
        int total = 0;
        int read;
        while ((read = in.read(buffer)) != -1) {
            total += read;
            if (total > limit) {
                if (failOnOverflow) {
                    throw new IllegalStateException("响应体超过 " + limit + " 字节，已中止读取");
                }
                int allowed = read - (total - limit);
                if (allowed > 0) {
                    out.write(buffer, 0, allowed);
                }
                break;
            }
            out.write(buffer, 0, read);
        }
        return out.toByteArray();
    }

    private static int bodyLength(Object body) {
        if (body == null) {
            return 0;
        }
        try {
            String json = JsonUtils.obj2Json(body);
            return json == null ? 0 : json.length();
        } catch (Exception e) {
            return -1;
        }
    }


    private static RestTemplate getRestTemplate(TimeoutOptions timeout) {
        return timeout == null
               ? RestTemplateFactory.getRestTemplate()
               : RestTemplateFactory.getRestTemplate(timeout);
    }

    private static HttpHeaders buildHeaders(Map<String, String> headers) {
        HttpHeaders httpHeaders = new HttpHeaders();
        if (headers != null) {
            headers.forEach(httpHeaders::add);
        }
        return httpHeaders;
    }

    private static HttpCallResult toResult(ResponseEntity<String> response) {
        return new HttpCallResult(
                response.getStatusCode().value(),
                response.getBody(),
                Objects.nonNull(response.getHeaders()) ? HttpHeaderUtils.toCamelCaseMap(response.getHeaders()) : Collections.emptyMap()
        );
    }

    /**
     * 流式下载执行器
     * 通过回调函数处理 InputStream，可以将数据直接写入 FileOutputStream 或 HttpServletResponse，从而避免 OOM。
     *
     * @param streamHandler 两个参数分别为：响应输入流、响应对象(包含状态码和头信息)
     */
    public static HttpCallResult executeStreaming(
            HttpMethod method,
            String url,
            String body,
            Map<String, String> headers,
            Map<String, String> uriVariables,
            TimeoutOptions timeout,
            @NotNull BiConsumer<InputStream, ResponseEntity<Resource>> streamHandler) {
        SsrfValidator.validate(url);
        try {
            RestTemplate restTemplate = getRestTemplate(timeout);
            HttpHeaders httpHeaders = buildHeaders(headers);
            HttpEntity<?> requestEntity = new HttpEntity<>(httpHeaders);
            URI uri = URI.create(url);
            List<String> params = new ArrayList<>();
            if (CollUtil.isNotEmpty(uriVariables)) {
                for (Map.Entry<String, String> entry : uriVariables.entrySet()) {
                    String key = entry.getKey();
                    String value = entry.getValue();
                    String encode = UrlUtils.encode(value);
                    params.add(String.format("%s=%s", key, encode));
                }
                if (StringUtils.isNotBlank(uri.getRawQuery())) {
                    uri = URI.create(url + "&" + String.join("&", params));
                } else {
                    uri = URI.create(url + "?" + String.join("&", params));
                }
            } else {
                uri = URI.create(url);
            }
            if (StringUtils.isNotBlank(body)) {
                if (method == HttpMethod.POST && httpHeaders.getContentType() == MediaType.MULTIPART_FORM_DATA) {
                    httpHeaders.setContentType(MediaType.APPLICATION_FORM_URLENCODED);
                }
                requestEntity = new HttpEntity<>(body, httpHeaders);
            }
            ResponseEntity<Resource> response = restTemplate.exchange(uri, method, requestEntity, Resource.class);
            Map<String, Object> resultHeaders = HttpHeaderUtils.toCamelCaseMap(response.getHeaders());
            int statusCode = response.getStatusCode().value();
            try (InputStream inputStream = response.getBody().getInputStream()) {
                if (response.getStatusCode() == HttpStatus.OK) {
                    streamHandler.accept(inputStream, response);
                    return new HttpCallResult(statusCode, null, resultHeaders);
                }
                byte[] bytes = readBounded(inputStream, MAX_ERROR_BODY_BYTES, false);
                return new HttpCallResult(statusCode, new String(bytes, StandardCharsets.UTF_8), resultHeaders);
            }
        } catch (ResourceAccessException e) {
            throw new HttpCallException(method.name(), url, "HTTP 连接或超时异常", e);
        } catch (RestClientException e) {
            throw new HttpCallException(method.name(), url, "HTTP 请求失败", e);
        } catch (Exception e) {
            throw new HttpCallException(method.name(), url, "执行流式请求发生未知错误", e);
        }
    }
}