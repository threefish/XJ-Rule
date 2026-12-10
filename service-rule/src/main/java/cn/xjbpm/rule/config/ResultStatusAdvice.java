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

import cn.xjbpm.rule.vo.common.ResultVO;
import org.springframework.core.MethodParameter;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.MediaType;
import org.springframework.http.converter.HttpMessageConverter;
import org.springframework.http.server.ServerHttpRequest;
import org.springframework.http.server.ServerHttpResponse;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.servlet.mvc.method.annotation.ResponseBodyAdvice;

/**
 * 让 HTTP 状态码与 {@link ResultVO#getCode()} 一致。
 * <p>
 * 历史上业务失败统一返回 200 + body.code，网关、监控和浏览器都只能看到 200；
 * 这里集中改写，避免逐个控制器换成 ResponseEntity（那会把成功/失败两种返回类型混在一起）。
 * 只处理 ResultVO，文件流、SSE、站点 HTML 等其它响应不受影响。
 */
@RestControllerAdvice(basePackages = "cn.xjbpm.rule")
public class ResultStatusAdvice implements ResponseBodyAdvice<Object> {

    @Override
    public boolean supports(MethodParameter returnType, Class<? extends HttpMessageConverter<?>> converterType) {
        return ResultVO.class.isAssignableFrom(returnType.getParameterType());
    }

    @Override
    public Object beforeBodyWrite(Object body, MethodParameter returnType, MediaType selectedContentType,
                                  Class<? extends HttpMessageConverter<?>> selectedConverterType,
                                  ServerHttpRequest request, ServerHttpResponse response) {
        if (body instanceof ResultVO<?> result
                && result.getCode() != null
                && result.getCode() >= 400
                && result.getCode() <= 599) {
            response.setStatusCode(HttpStatusCode.valueOf(result.getCode()));
        }
        return body;
    }
}
