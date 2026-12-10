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
import io.agentscope.core.message.MsgRole;
import io.agentscope.core.message.TextBlock;
import io.agentscope.core.model.ChatModelBase;
import io.agentscope.core.model.ChatResponse;
import io.agentscope.core.model.GenerateOptions;
import io.agentscope.core.model.ModelException;
import io.agentscope.core.model.ToolSchema;
import io.agentscope.core.model.transport.HttpTransportException;
import io.agentscope.extensions.model.openai.exception.OpenAIException;
import org.junit.jupiter.api.Test;
import reactor.core.publisher.Flux;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 重试判定：429/5xx/超时/网络异常可重试，4xx 与业务错误立即失败，
 * 已输出内容后不再重试；重试进度按 attempt/max 上报。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
class AgentXRetryingModelTest {

    private static final List<Msg> MESSAGES = List.of(
            Msg.builder().role(MsgRole.USER).textContent("hi").build());

    @Test
    void retriesServerErrorsThenSucceeds() {
        List<Object> script = new ArrayList<>();
        script.add(serverError(500));
        script.add(serverError(503));
        script.add(response("ok"));
        ScriptedModel delegate = new ScriptedModel(script);
        List<AgentXRetryingModel.RetryNotice> notices = new CopyOnWriteArrayList<>();
        AgentXRetryingModel model = new AgentXRetryingModel(delegate, 3, 1, 5, notices::add);

        List<ChatResponse> result = model.stream(MESSAGES, List.of(), null).collectList().block();

        assertEquals(3, delegate.calls.get());
        assertEquals(1, result.size());
        assertEquals("ok", ((TextBlock) result.get(0).getContent().get(0)).getText());
        assertEquals(2, notices.size());
        assertEquals(1, notices.get(0).attempt());
        assertEquals(2, notices.get(0).max());
        assertTrue(notices.get(0).message().contains("HTTP 500"), notices.get(0).message());
        assertEquals(2, notices.get(1).attempt());
        assertTrue(notices.get(1).message().contains("HTTP 503"), notices.get(1).message());
    }

    @Test
    void doesNotRetryAuthError() {
        ScriptedModel delegate = new ScriptedModel(List.of(OpenAIException.create(401, "invalid key", null, "{}")));
        List<AgentXRetryingModel.RetryNotice> notices = new CopyOnWriteArrayList<>();
        AgentXRetryingModel model = new AgentXRetryingModel(delegate, 3, 1, 5, notices::add);

        RuntimeException error = assertThrows(RuntimeException.class,
                () -> model.stream(MESSAGES, List.of(), null).blockLast());

        assertEquals(1, delegate.calls.get());
        assertTrue(notices.isEmpty(), "鉴权失败不应重试");
        assertInstanceOf(OpenAIException.class, error);
        assertEquals(401, ((OpenAIException) error).getStatusCode());
    }

    @Test
    void doesNotRetryAfterPartialContent() {
        ChatResponse partial = response("partial-");
        ScriptedModel delegate = new ScriptedModel(List.of(
                Flux.just(partial).concatWith(Flux.error(serverError(500)))));
        List<AgentXRetryingModel.RetryNotice> notices = new CopyOnWriteArrayList<>();
        AgentXRetryingModel model = new AgentXRetryingModel(delegate, 3, 1, 5, notices::add);

        List<ChatResponse> received = new ArrayList<>();
        RuntimeException error = assertThrows(RuntimeException.class,
                () -> model.stream(MESSAGES, List.of(), null).doOnNext(received::add).blockLast());

        assertEquals(1, delegate.calls.get(), "已输出正文后重订阅会重复内容，必须放弃重试");
        assertEquals(1, received.size());
        assertTrue(notices.isEmpty());
        assertInstanceOf(OpenAIException.class, error);
    }

    @Test
    void exhaustsRetriesAndPropagatesOriginalError() {
        ScriptedModel delegate = new ScriptedModel(List.of(
                serverError(500), serverError(500), serverError(500), serverError(500)));
        List<AgentXRetryingModel.RetryNotice> notices = new CopyOnWriteArrayList<>();
        AgentXRetryingModel model = new AgentXRetryingModel(delegate, 3, 1, 5, notices::add);

        RuntimeException error = assertThrows(RuntimeException.class,
                () -> model.stream(MESSAGES, List.of(), null).blockLast());

        assertEquals(3, delegate.calls.get());
        assertEquals(2, notices.size(), "只有真正发生的重试才提示");
        assertInstanceOf(OpenAIException.class, error, "重试耗尽后应保留原始错误而非 RetryExhaustedException");
        assertEquals(500, ((OpenAIException) error).getStatusCode());
    }

    @Test
    void retriesTimeoutAndNetworkErrors() {
        ScriptedModel delegate = new ScriptedModel(List.of(
                new ModelException("timeout", new TimeoutException("read timeout"), "m", "openai"),
                new ModelException("io", new IOException("connection reset"), "m", "openai"),
                response("ok")));
        List<AgentXRetryingModel.RetryNotice> notices = new CopyOnWriteArrayList<>();
        AgentXRetryingModel model = new AgentXRetryingModel(delegate, 3, 1, 5, notices::add);

        model.stream(MESSAGES, List.of(), null).blockLast();

        assertEquals(3, delegate.calls.get());
        assertEquals(2, notices.size());
        assertTrue(notices.get(0).message().contains("超时"), notices.get(0).message());
        assertTrue(notices.get(1).message().contains("连接异常"), notices.get(1).message());
    }

    @Test
    void singleAttemptDisablesRetry() {
        ScriptedModel delegate = new ScriptedModel(List.of(serverError(500), response("ok")));
        List<AgentXRetryingModel.RetryNotice> notices = new CopyOnWriteArrayList<>();
        AgentXRetryingModel model = new AgentXRetryingModel(delegate, 1, 1, 5, notices::add);

        assertThrows(RuntimeException.class, () -> model.stream(MESSAGES, List.of(), null).blockLast());

        assertEquals(1, delegate.calls.get());
        assertTrue(notices.isEmpty());
    }

    @Test
    void retryClassificationMatchesLegacyReactRules() {
        assertTrue(AgentXRetryingModel.retryable(serverError(500)));
        assertTrue(AgentXRetryingModel.retryable(OpenAIException.create(429, "rate limit", null, "{}")));
        assertTrue(AgentXRetryingModel.retryable(new ModelException("wrapped",
                new TimeoutException("timeout"), "m", "openai")));
        assertTrue(AgentXRetryingModel.retryable(new HttpTransportException("connect failed")));

        assertFalse(AgentXRetryingModel.retryable(OpenAIException.create(401, "auth", null, "{}")));
        assertFalse(AgentXRetryingModel.retryable(OpenAIException.create(400, "bad", null, "{}")));
        assertFalse(AgentXRetryingModel.retryable(new IllegalStateException("模型不可用或未启用")));
        assertFalse(AgentXRetryingModel.retryable(null));
    }

    @Test
    void describeExplainsFailureKind() {
        assertEquals("模型服务限流", AgentXRetryingModel.describe(OpenAIException.create(429, "x", null, "{}")));
        assertEquals("模型服务暂时不可用（HTTP 500）",
                AgentXRetryingModel.describe(OpenAIException.create(500, "x", null, "{}")));
        assertEquals("模型响应超时", AgentXRetryingModel.describe(new TimeoutException("x")));
        assertEquals("模型服务连接异常", AgentXRetryingModel.describe(new IOException("x")));
    }

    private static OpenAIException serverError(int status) {
        return OpenAIException.create(status, "server error", null, "{}");
    }

    private static ChatResponse response(String text) {
        return ChatResponse.builder()
                .content(List.of(TextBlock.builder().text(text).build()))
                .finishReason("stop")
                .build();
    }

    /** 按脚本依次返回失败或成功；每次订阅消耗一个脚本项。 */
    private static final class ScriptedModel extends ChatModelBase {

        private final List<Object> script;
        private final AtomicInteger calls = new AtomicInteger();

        private ScriptedModel(List<Object> script) {
            this.script = script;
        }

        @Override
        protected Flux<ChatResponse> doStream(List<Msg> messages, List<ToolSchema> tools,
                                              GenerateOptions options) {
            int index = calls.getAndIncrement();
            Object step = index < script.size() ? script.get(index) : script.get(script.size() - 1);
            if (step instanceof Throwable error) {
                return Flux.error(error);
            }
            if (step instanceof Flux<?> flux) {
                @SuppressWarnings("unchecked")
                Flux<ChatResponse> typed = (Flux<ChatResponse>) flux;
                return typed;
            }
            return Flux.just((ChatResponse) step);
        }

        @Override
        public String getModelName() {
            return "scripted-model";
        }
    }
}
