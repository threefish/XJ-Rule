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
package cn.xjbpm.rule.agentx.kernel;

import io.agentscope.core.message.Msg;
import io.agentscope.core.model.ChatResponse;
import io.agentscope.core.model.GenerateOptions;
import io.agentscope.core.model.Model;
import io.agentscope.core.model.ModelHttpException;
import io.agentscope.core.model.ToolSchema;
import io.agentscope.core.model.transport.HttpTransportException;
import lombok.extern.slf4j.Slf4j;
import reactor.core.publisher.Flux;
import reactor.util.retry.Retry;

import java.io.IOException;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;

/**
 * 模型调用重试：只重试临时性失败，且本次尝试已输出内容后不再重试。
 * <p>
 * 判定口径：HTTP 429/5xx、超时与网络异常可重试；鉴权、参数等 4xx
 * 立即失败。流式响应一旦已产生内容，重订阅会重复输出正文，因此只允许「干净失败」重试。
 * 框架内层重试需关闭（{@code maxRetries(1)}），由本层统一负责并上报进度。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
@Slf4j
public class AgentXRetryingModel implements Model {

    /** 一次重试通知：attempt 从 1 开始，max 为允许的重试次数（不含首次调用）。 */
    public record RetryNotice(int attempt, int max, String message) {
    }

    private final Model delegate;
    private final int maxAttempts;
    private final long initialBackoffMs;
    private final long maxBackoffMs;
    private final Consumer<RetryNotice> onRetry;

    public AgentXRetryingModel(Model delegate, int maxAttempts, long initialBackoffMs,
                               long maxBackoffMs, Consumer<RetryNotice> onRetry) {
        this.delegate = delegate;
        this.maxAttempts = Math.max(1, maxAttempts);
        this.initialBackoffMs = Math.max(1, initialBackoffMs);
        this.maxBackoffMs = Math.max(this.initialBackoffMs, maxBackoffMs);
        this.onRetry = onRetry;
    }

    @Override
    public Flux<ChatResponse> stream(List<Msg> messages, List<ToolSchema> tools, GenerateOptions options) {
        if (maxAttempts <= 1) {
            return delegate.stream(messages, tools, options);
        }
        int maxRetries = maxAttempts - 1;
        AtomicInteger failures = new AtomicInteger();
        AtomicBoolean emitted = new AtomicBoolean(false);
        return Flux.defer(() -> delegate.stream(messages, tools, options))
                .doOnNext(response -> emitted.set(true))
                // 失败当下就提示，让用户看到「正在等待重试」，而不是退避结束后才出现
                .doOnError(error -> {
                    if (emitted.get() || !retryable(error)) {
                        return;
                    }
                    int attempt = failures.incrementAndGet();
                    if (attempt > maxRetries) {
                        return;
                    }
                    log.warn("AgentX 模型调用失败: attempt={}/{}, reason={}",
                            attempt, maxRetries, rootMessage(error));
                    notifyRetry(new RetryNotice(attempt, maxRetries, describe(error) + "，正在重试…"));
                })
                .retryWhen(Retry.backoff(maxRetries, Duration.ofMillis(initialBackoffMs))
                        .maxBackoff(Duration.ofMillis(maxBackoffMs))
                        .jitter(0.2)
                        .filter(error -> !emitted.get() && retryable(error))
                        .doBeforeRetry(signal -> emitted.set(false))
                        .onRetryExhaustedThrow((spec, signal) -> signal.failure()));
    }

    private void notifyRetry(RetryNotice notice) {
        if (onRetry == null) {
            return;
        }
        try {
            onRetry.accept(notice);
        } catch (Exception e) {
            log.warn("AgentX 重试事件发送失败: {}", e.getMessage());
        }
    }

    /** 临时性错误才可重试：429、5xx、超时、网络 IO；其余 4xx 与业务错误立即失败。 */
    static boolean retryable(Throwable error) {
        return retryable(error, 0);
    }

    private static boolean retryable(Throwable error, int depth) {
        if (error == null || depth > 10) {
            return false;
        }
        if (error instanceof ModelHttpException http) {
            return http.isRetryableHttpStatus();
        }
        if (error instanceof HttpTransportException transport) {
            return transport.isRetryable();
        }
        if (error instanceof TimeoutException || error instanceof IOException) {
            return true;
        }
        Throwable cause = error.getCause();
        return cause != null && cause != error && retryable(cause, depth + 1);
    }

    /** 重试提示文案：说明是限流、服务端异常、超时还是网络问题。 */
    static String describe(Throwable error) {
        ModelHttpException http = find(error, ModelHttpException.class);
        Integer status = http == null ? null : http.getStatusCode();
        if (status == null) {
            HttpTransportException transport = find(error, HttpTransportException.class);
            status = transport == null ? null : transport.getStatusCode();
        }
        if (status != null) {
            if (status == 429) {
                return "模型服务限流";
            }
            if (status >= 500 && status < 600) {
                return "模型服务暂时不可用（HTTP " + status + "）";
            }
            return "模型服务返回异常（HTTP " + status + "）";
        }
        if (find(error, TimeoutException.class) != null) {
            return "模型响应超时";
        }
        if (find(error, IOException.class) != null) {
            return "模型服务连接异常";
        }
        return "模型服务暂时不可用";
    }

    private static <T> T find(Throwable error, Class<T> type) {
        Throwable current = error;
        for (int depth = 0; current != null && depth < 10; depth++) {
            if (type.isInstance(current)) {
                return type.cast(current);
            }
            Throwable cause = current.getCause();
            if (cause == current) {
                break;
            }
            current = cause;
        }
        return null;
    }

    private static String rootMessage(Throwable error) {
        Throwable current = error;
        for (int depth = 0; current.getCause() != null && current.getCause() != current && depth < 10; depth++) {
            current = current.getCause();
        }
        String message = current.getMessage();
        return message == null || message.isBlank() ? current.getClass().getSimpleName() : message;
    }

    @Override
    public String getModelName() {
        return delegate.getModelName();
    }

    @Override
    public boolean supportsNativeStructuredOutput() {
        return delegate.supportsNativeStructuredOutput();
    }

    @Override
    public boolean supportsNativeStructuredOutputWithTools() {
        return delegate.supportsNativeStructuredOutputWithTools();
    }

    @Override
    public int getContextWindowSize() {
        return delegate.getContextWindowSize();
    }
}
