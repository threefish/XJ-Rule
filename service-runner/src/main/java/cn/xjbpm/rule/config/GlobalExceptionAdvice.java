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

import cn.hutool.core.util.StrUtil;
import cn.xjbpm.rule.agentx.AgentXException;
import cn.xjbpm.rule.common.utils.LogMaskUtils;
import cn.xjbpm.rule.error.ErrorCode;
import cn.xjbpm.rule.error.NotFoundException;
import cn.xjbpm.rule.service.llm.LlmQuotaService;
import cn.xjbpm.rule.vo.common.ResultVO;
import lombok.extern.slf4j.Slf4j;
import org.slf4j.MDC;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.validation.FieldError;
import org.springframework.validation.ObjectError;
import org.springframework.web.HttpRequestMethodNotSupportedException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.bind.annotation.ControllerAdvice;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.ResponseBody;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.context.request.RequestAttributes;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;
import org.springframework.web.context.request.async.AsyncRequestNotUsableException;
import org.springframework.web.context.request.async.AsyncRequestTimeoutException;
import org.springframework.web.servlet.resource.NoResourceFoundException;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

/**
 * 全局异常处理：对外只返回稳定错误码与通用文案，内部细节连同 traceId 写入日志。
 *
 * @author 黄川 huchuc@vip.qq.com
 * date: 2025/11/28
 */
@RestControllerAdvice(basePackages = "cn.xjbpm.rule")
@ControllerAdvice(basePackages = "cn.xjbpm.rule")
@Slf4j
public class GlobalExceptionAdvice {

    private static final int MAX_MESSAGE_LENGTH = 200;

    /**
     * 未预期异常：不回显异常信息，避免表名、SQL、内网地址进入响应
     */
    @ResponseBody
    @ExceptionHandler(value = Exception.class)
    public ResultVO exceptionHandler(Exception ex) {
        String traceId = currentTraceId();
        log.error("请求处理异常 traceId={}, uri={}", traceId, currentUri(), ex);
        return ResultVO.fail(HttpStatus.INTERNAL_SERVER_ERROR.value(), ErrorCode.INTERNAL_ERROR,
                withTraceId("服务器内部错误，请稍后重试", traceId), traceId);
    }

    /**
     * AgentX 业务异常：按错误码映射 HTTP 状态，文案同样脱敏后回显
     */
    @ExceptionHandler(value = AgentXException.class)
    @ResponseBody
    public ResultVO agentXException(AgentXException ex) {
        String traceId = currentTraceId();
        String message = safeMessage(ex, "请求处理失败");
        int status = agentXStatusOf(ex.getCode());
        if (status >= 500) {
            log.error("AgentX 业务异常 traceId={}, uri={}, code={}, message={}",
                    traceId, currentUri(), ex.getCode(), message, ex);
        } else {
            log.info("AgentX 业务异常 traceId={}, uri={}, code={}, message={}",
                    traceId, currentUri(), ex.getCode(), message);
        }
        return ResultVO.fail(status, ex.getCode(), message, traceId);
    }

    /**
     * 业务校验失败：消息面向用户，只做脱敏、去换行与截断
     */
    @ExceptionHandler(value = IllegalArgumentException.class)
    @ResponseBody
    public ResultVO illegalArgumentException(IllegalArgumentException ex) {
        String traceId = currentTraceId();
        String message = safeMessage(ex, "请求参数不合法");
        log.warn("业务参数异常 traceId={}, uri={}, message={}", traceId, currentUri(), message);
        return ResultVO.fail(HttpStatus.BAD_REQUEST.value(), ErrorCode.VALIDATION_FAILED, message, traceId);
    }

    /**
     * 安全策略拒绝（出站地址、执行策略等）：属于可修正的输入问题，按 400 返回原始提示
     */
    @ExceptionHandler(value = SecurityException.class)
    @ResponseBody
    public ResultVO securityException(SecurityException ex) {
        String traceId = currentTraceId();
        String message = safeMessage(ex, "请求被安全策略拒绝");
        log.warn("安全策略拒绝 traceId={}, uri={}, message={}", traceId, currentUri(), message);
        return ResultVO.fail(HttpStatus.BAD_REQUEST.value(), ErrorCode.VALIDATION_FAILED, message, traceId);
    }

    /**
     * 资源不存在或越权访问：统一返回 404，不暴露资源是否存在
     */
    @ExceptionHandler(value = NotFoundException.class)
    @ResponseBody
    public ResultVO notFoundException(NotFoundException ex) {
        String traceId = currentTraceId();
        log.info("资源不存在或无权访问 traceId={}, uri={}, detail={}",
                traceId, currentUri(), LogMaskUtils.maskText(ex.getMessage()));
        return ResultVO.fail(HttpStatus.NOT_FOUND.value(), ErrorCode.NOT_FOUND, "资源不存在或无权访问", traceId);
    }

    /**
     * 请求体无法解析或字段类型不匹配
     */
    @ExceptionHandler(value = HttpMessageNotReadableException.class)
    @ResponseBody
    public ResultVO messageNotReadable(HttpMessageNotReadableException ex) {
        String traceId = currentTraceId();
        log.warn("请求体解析失败 traceId={}, uri={}, detail={}", traceId, currentUri(), ex.getMessage());
        return ResultVO.fail(HttpStatus.BAD_REQUEST.value(), ErrorCode.VALIDATION_FAILED, "请求参数格式错误", traceId);
    }

    /**
     * 唯一约束、外键约束等数据完整性错误
     */
    @ExceptionHandler(value = DataIntegrityViolationException.class)
    @ResponseBody
    public ResultVO dataIntegrityViolation(DataIntegrityViolationException ex) {
        String traceId = currentTraceId();
        log.warn("数据完整性约束冲突 traceId={}, uri={}", traceId, currentUri(), ex);
        return ResultVO.fail(HttpStatus.CONFLICT.value(), ErrorCode.CONFLICT, "数据已存在或违反唯一性约束", traceId);
    }

    /**
     * 未匹配到路由或静态资源：保持 404，避免被兜底处理成 500
     */
    @ExceptionHandler(value = NoResourceFoundException.class)
    @ResponseBody
    public ResultVO noResourceFound(NoResourceFoundException ex) {
        String traceId = currentTraceId();
        log.info("路由或资源不存在 traceId={}, uri={}, path={}", traceId, currentUri(), ex.getResourcePath());
        return ResultVO.fail(HttpStatus.NOT_FOUND.value(), ErrorCode.NOT_FOUND, "资源不存在", traceId);
    }

    /**
     * 请求方法不支持
     */
    @ExceptionHandler(value = HttpRequestMethodNotSupportedException.class)
    @ResponseBody
    public ResultVO methodNotSupported(HttpRequestMethodNotSupportedException ex) {
        String traceId = currentTraceId();
        log.warn("请求方法不支持 traceId={}, uri={}, method={}", traceId, currentUri(), ex.getMethod());
        return ResultVO.fail(HttpStatus.METHOD_NOT_ALLOWED.value(), ErrorCode.METHOD_NOT_ALLOWED,
                "请求方法不支持", traceId);
    }

    /**
     * 缺少必填查询参数
     */
    @ExceptionHandler(value = MissingServletRequestParameterException.class)
    @ResponseBody
    public ResultVO missingParameter(MissingServletRequestParameterException ex) {
        String traceId = currentTraceId();
        log.warn("缺少必填参数 traceId={}, uri={}, parameter={}", traceId, currentUri(), ex.getParameterName());
        return ResultVO.fail(HttpStatus.BAD_REQUEST.value(), ErrorCode.VALIDATION_FAILED,
                "缺少必填参数: " + ex.getParameterName(), traceId);
    }

    /**
     * 方法参数校验失败异常
     */
    @ExceptionHandler(value = MethodArgumentNotValidException.class)
    @ResponseBody
    public ResultVO methodArgumentNotValidException(MethodArgumentNotValidException ex) {
        String traceId = currentTraceId();
        List<ObjectError> errors = ex.getBindingResult().getAllErrors();
        List<String> errorMessage = new ArrayList<>();
        for (ObjectError error : errors) {
            if (error instanceof FieldError fieldError) {
                errorMessage.add(String.format("[%s]%s", fieldError.getField(), fieldError.getDefaultMessage()));
            } else {
                errorMessage.add(String.format("%s", error.getDefaultMessage()));
            }
        }
        return ResultVO.fail(HttpStatus.BAD_REQUEST.value(), ErrorCode.VALIDATION_FAILED,
                String.join("!", errorMessage), traceId);
    }

    @ExceptionHandler(value = AsyncRequestNotUsableException.class)
    public void asyncRequestNotUsableException(AsyncRequestNotUsableException ex) {
        if (log.isDebugEnabled()) {
            log.debug("客户端已关闭连接，忽略异常 {}", ex);
        }
    }

    /**
     * SSE 响应写失败：连接已被客户端关闭，无法再输出 JSON，按客户端断开处理
     */
    @ExceptionHandler(value = IOException.class)
    public ResultVO ioException(IOException ex) {
        if (isEventStreamResponse()) {
            if (log.isDebugEnabled()) {
                log.debug("SSE 连接已断开，忽略写失败 {}", ex.getMessage());
            }
            return null;
        }
        return exceptionHandler(ex);
    }

    @ExceptionHandler(value = AsyncRequestTimeoutException.class)
    public void asyncRequestNotUsableException(AsyncRequestTimeoutException ex) {
        if (log.isDebugEnabled()) {
            log.debug("客户端已关闭连接，忽略异常 {}", ex);
        }
    }

    private int agentXStatusOf(String code) {
        return switch (code) {
            case AgentXException.CODE_NOT_FOUND -> HttpStatus.NOT_FOUND.value();
            case AgentXException.CODE_FORBIDDEN -> HttpStatus.FORBIDDEN.value();
            case AgentXException.CODE_BUSY, AgentXException.CODE_GLOBAL_BUSY -> HttpStatus.CONFLICT.value();
            case LlmQuotaService.QUOTA_EXCEEDED_CODE, LlmQuotaService.CONCURRENCY_EXCEEDED_CODE ->
                    HttpStatus.TOO_MANY_REQUESTS.value();
            case AgentXException.CODE_DISABLED -> HttpStatus.SERVICE_UNAVAILABLE.value();
            case AgentXException.CODE_MODEL_UNAVAILABLE, AgentXException.CODE_INVALID_STATE ->
                    HttpStatus.BAD_REQUEST.value();
            default -> HttpStatus.INTERNAL_SERVER_ERROR.value();
        };
    }

    private String safeMessage(Exception ex, String fallback) {
        String message = ex.getMessage();
        if (StrUtil.isBlank(message)) {
            return fallback;
        }
        String safe = LogMaskUtils.maskText(message).replaceAll("[\\r\\n]+", " ").trim();
        return safe.length() > MAX_MESSAGE_LENGTH ? safe.substring(0, MAX_MESSAGE_LENGTH) + "..." : safe;
    }

    private String withTraceId(String message, String traceId) {
        return traceId.isBlank() ? message : message + "（traceId: " + traceId + "）";
    }

    private String currentTraceId() {
        String traceId = MDC.get(TraceIdFilter.MDC_KEY);
        return traceId == null ? "" : traceId;
    }

    private String currentUri() {
        try {
            RequestAttributes attributes = RequestContextHolder.currentRequestAttributes();
            if (attributes instanceof ServletRequestAttributes servletAttributes) {
                return servletAttributes.getRequest().getRequestURI();
            }
        } catch (Exception ignored) {
            // 非 HTTP 线程（定时任务等）没有请求上下文
        }
        return "";
    }

    private boolean isEventStreamResponse() {
        try {
            RequestAttributes attributes = RequestContextHolder.currentRequestAttributes();
            if (attributes instanceof ServletRequestAttributes servletAttributes) {
                String contentType = servletAttributes.getResponse() == null
                        ? null : servletAttributes.getResponse().getContentType();
                return contentType != null && contentType.startsWith(MediaType.TEXT_EVENT_STREAM_VALUE);
            }
        } catch (Exception ignored) {
            // 非 HTTP 线程没有请求上下文
        }
        return false;
    }
}
