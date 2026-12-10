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

import cn.xjbpm.rule.error.ErrorCode;
import cn.xjbpm.rule.vo.common.ResultVO;
import org.junit.jupiter.api.Test;
import org.springframework.core.MethodParameter;
import org.springframework.http.MediaType;
import org.springframework.http.server.ServletServerHttpResponse;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.web.context.request.async.DeferredResult;
import org.springframework.web.servlet.mvc.method.annotation.ResponseBodyAdvice;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * API 契约：失败响应必须同时带业务错误码与一致的 HTTP 状态
 */
class ResultErrorContractTest {

    @Test
    void failureCarriesStableErrorCode() {
        assertThat(ResultVO.fail(400, "x").getErrorCode()).isEqualTo(ErrorCode.VALIDATION_FAILED);
        assertThat(ResultVO.fail(401, "x").getErrorCode()).isEqualTo(ErrorCode.AUTH_REQUIRED);
        assertThat(ResultVO.fail(403, "x").getErrorCode()).isEqualTo(ErrorCode.FORBIDDEN);
        assertThat(ResultVO.fail(404, "x").getErrorCode()).isEqualTo(ErrorCode.NOT_FOUND);
        assertThat(ResultVO.fail(409, "x").getErrorCode()).isEqualTo(ErrorCode.CONFLICT);
        assertThat(ResultVO.fail(428, "x").getErrorCode()).isEqualTo(ErrorCode.PASSWORD_CHANGE_REQUIRED);
        assertThat(ResultVO.fail(429, "x").getErrorCode()).isEqualTo(ErrorCode.RATE_LIMITED);
        assertThat(ResultVO.fail(500, "x").getErrorCode()).isEqualTo(ErrorCode.INTERNAL_ERROR);
    }

    @Test
    void successHasNoErrorCode() {
        ResultVO<String> result = ResultVO.success("ok");

        assertThat(result.getCode()).isEqualTo(200);
        assertThat(result.getErrorCode()).isNull();
        assertThat(result.getTraceId()).isNull();
    }

    @Test
    void specificErrorCodeOverridesStatusDefault() {
        ResultVO result = ResultVO.fail(401, ErrorCode.AUTH_EXPIRED, "登录状态已失效", "trace-1");

        assertThat(result.getCode()).isEqualTo(401);
        assertThat(result.getErrorCode()).isEqualTo(ErrorCode.AUTH_EXPIRED);
        assertThat(result.getTraceId()).isEqualTo("trace-1");
    }

    @Test
    void errorBodyDrivesHttpStatus() {
        MockHttpServletResponse servletResponse = new MockHttpServletResponse();
        ServletServerHttpResponse response = new ServletServerHttpResponse(servletResponse);

        new ResultStatusAdvice().beforeBodyWrite(ResultVO.fail(404, "资源不存在或无权访问"),
                null, MediaType.APPLICATION_JSON, null, null, response);

        assertThat(servletResponse.getStatus()).isEqualTo(404);
    }

    @Test
    void successBodyKeepsHttp200() {
        MockHttpServletResponse servletResponse = new MockHttpServletResponse();
        ServletServerHttpResponse response = new ServletServerHttpResponse(servletResponse);

        new ResultStatusAdvice().beforeBodyWrite(ResultVO.success("ok"),
                null, MediaType.APPLICATION_JSON, null, null, response);

        assertThat(servletResponse.getStatus()).isEqualTo(200);
    }

    @Test
    void onlyResultVoIsRewritten() throws Exception {
        ResponseBodyAdvice<Object> advice = new ResultStatusAdvice();
        MethodParameter resultParam = new MethodParameter(ContractSample.class.getDeclaredMethod("result"), -1);
        MethodParameter textParam = new MethodParameter(ContractSample.class.getDeclaredMethod("text"), -1);
        MethodParameter deferredParam = new MethodParameter(ContractSample.class.getDeclaredMethod("deferred"), -1);

        assertThat(advice.supports(resultParam, null)).isTrue();
        assertThat(advice.supports(textParam, null)).isFalse();
        assertThat(advice.supports(deferredParam, null)).isFalse();
    }

    @SuppressWarnings("unused")
    static class ContractSample {
        ResultVO<String> result() {
            return ResultVO.success("ok");
        }

        String text() {
            return "ok";
        }

        DeferredResult<String> deferred() {
            return new DeferredResult<>();
        }
    }
}
