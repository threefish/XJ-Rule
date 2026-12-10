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
import cn.xjbpm.rule.error.NotFoundException;
import cn.xjbpm.rule.vo.common.ResultVO;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * traceId 透传与异常响应脱敏
 */
class TraceAndErrorContractTest {

    @AfterEach
    void tearDown() {
        MDC.clear();
    }

    @Test
    void filterSetsTraceIdAndClearsAfterRequest() throws Exception {
        TraceIdFilter filter = new TraceIdFilter();
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/manage/me");
        MockHttpServletResponse response = new MockHttpServletResponse();
        AtomicReference<String> duringChain = new AtomicReference<>();

        filter.doFilter(request, response, (req, res) -> duringChain.set(MDC.get(TraceIdFilter.MDC_KEY)));

        assertThat(duringChain.get()).isNotBlank();
        assertThat(response.getHeader(TraceIdFilter.HEADER)).isEqualTo(duringChain.get());
        assertThat(MDC.get(TraceIdFilter.MDC_KEY)).isNull();
    }

    @Test
    void filterRejectsUnsafeInboundTraceId() throws Exception {
        TraceIdFilter filter = new TraceIdFilter();
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/manage/me");
        request.addHeader(TraceIdFilter.HEADER, "bad id\nwith-newline-injection");
        MockHttpServletResponse response = new MockHttpServletResponse();

        filter.doFilter(request, response, (req, res) -> {
        });

        assertThat(response.getHeader(TraceIdFilter.HEADER)).doesNotContain("newline");
    }

    @Test
    void unexpectedExceptionDoesNotLeakInternalMessage() {
        GlobalExceptionAdvice advice = new GlobalExceptionAdvice();
        MDC.put(TraceIdFilter.MDC_KEY, "trace-123");

        ResultVO result = advice.exceptionHandler(new IllegalStateException("Table 'rule_flow_user' doesn't exist"));

        assertThat(result.getCode()).isEqualTo(500);
        assertThat(result.getErrorCode()).isEqualTo(ErrorCode.INTERNAL_ERROR);
        assertThat(result.getMessage()).doesNotContain("rule_flow_user").contains("trace-123");
        assertThat(result.getTraceId()).isEqualTo("trace-123");
    }

    @Test
    void businessMessageIsReturnedWith400() {
        GlobalExceptionAdvice advice = new GlobalExceptionAdvice();
        MDC.put(TraceIdFilter.MDC_KEY, "trace-456");

        ResultVO result = advice.illegalArgumentException(new IllegalArgumentException("站点数量已达上限（20）"));

        assertThat(result.getCode()).isEqualTo(400);
        assertThat(result.getErrorCode()).isEqualTo(ErrorCode.VALIDATION_FAILED);
        assertThat(result.getMessage()).contains("站点数量已达上限");
        assertThat(result.getTraceId()).isEqualTo("trace-456");
    }

    @Test
    void notFoundMessageIsGeneric() {
        GlobalExceptionAdvice advice = new GlobalExceptionAdvice();
        MDC.put(TraceIdFilter.MDC_KEY, "trace-789");

        ResultVO result = advice.notFoundException(new NotFoundException("站点不存在"));

        assertThat(result.getCode()).isEqualTo(404);
        assertThat(result.getErrorCode()).isEqualTo(ErrorCode.NOT_FOUND);
        assertThat(result.getMessage()).isEqualTo("资源不存在或无权访问");
    }

    @Test
    void missingRouteStays404() {
        GlobalExceptionAdvice advice = new GlobalExceptionAdvice();
        MDC.put(TraceIdFilter.MDC_KEY, "trace-404");

        ResultVO result = advice.noResourceFound(
                new org.springframework.web.servlet.resource.NoResourceFoundException(
                        org.springframework.http.HttpMethod.GET, "/manage/unknown"));

        assertThat(result.getCode()).isEqualTo(404);
        assertThat(result.getMessage()).isEqualTo("资源不存在");
    }

    @Test
    void missingParameterIs400() {
        GlobalExceptionAdvice advice = new GlobalExceptionAdvice();
        MDC.put(TraceIdFilter.MDC_KEY, "trace-400");

        ResultVO result = advice.missingParameter(
                new org.springframework.web.bind.MissingServletRequestParameterException("fileId", "Long"));

        assertThat(result.getCode()).isEqualTo(400);
        assertThat(result.getMessage()).contains("fileId");
    }

    @Test
    void unsupportedMethodIs405() {
        GlobalExceptionAdvice advice = new GlobalExceptionAdvice();
        MDC.put(TraceIdFilter.MDC_KEY, "trace-405");

        ResultVO result = advice.methodNotSupported(
                new org.springframework.web.HttpRequestMethodNotSupportedException("TRACE"));

        assertThat(result.getCode()).isEqualTo(405);
    }
}
