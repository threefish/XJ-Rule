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

package cn.xjbpm.rule.chat.client;

import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 流式响应解析：空响应的真实原因不能被掩盖成 finish_reason=stop。
 */
class OpenAiCompatibleClientStreamTest {

    private final OpenAiCompatibleClient client = new OpenAiCompatibleClient(null, null);

    @Test
    void inStreamErrorObjectIsReported() throws Exception {
        Recorder recorder = new Recorder();
        client.readStream(stream("""
                data: {"error":{"message":"当前分组上游负载已饱和","type":"server_error","code":"overloaded"}}

                """), recorder);

        assertThat(recorder.error).isNotNull();
        assertThat(recorder.error.getMessage())
                .contains("AI 网关返回错误")
                .contains("当前分组上游负载已饱和")
                .contains("code=overloaded");
        assertThat(recorder.completed).isFalse();
    }

    @Test
    void nonSseErrorBodyIsReported() throws Exception {
        Recorder recorder = new Recorder();
        client.readStream(stream("{\"error\":{\"message\":\"rate limit exceeded\"}}"), recorder);

        assertThat(recorder.error).isNotNull();
        assertThat(recorder.error.getMessage()).contains("rate limit exceeded");
        assertThat(recorder.completed).isFalse();
    }

    @Test
    void emptyStreamDoesNotFabricateStop() throws Exception {
        Recorder recorder = new Recorder();
        client.readStream(stream("data: [DONE]\n"), recorder);

        assertThat(recorder.error).isNull();
        assertThat(recorder.completed).isTrue();
        assertThat(recorder.finishReason).isNull();
    }

    @Test
    void upstreamForbiddenIsNotRetried() throws Exception {
        Recorder recorder = new Recorder();
        client.readStream(stream("""
                data: {"error":{"message":"上游返回 403","code":"403"}}

                """), recorder);

        assertThat(recorder.error).isInstanceOf(AiApiException.class);
        AiApiException exception = (AiApiException) recorder.error;
        assertThat(exception.getStatusCode()).isEqualTo(403);
        assertThat(exception.isRetryable()).isFalse();
        assertThat(exception.getMessage())
                .contains("上游返回 403")
                .contains("上游拒绝访问");
    }

    @Test
    void normalStreamKeepsUpstreamFinishReason() throws Exception {
        Recorder recorder = new Recorder();
        client.readStream(stream("""
                data: {"choices":[{"delta":{"content":"你好"}}]}
                data: {"choices":[{"delta":{},"finish_reason":"stop"}]}

                """), recorder);

        assertThat(recorder.content.toString()).isEqualTo("你好");
        assertThat(recorder.finishReason).isEqualTo("stop");
        assertThat(recorder.error).isNull();
    }

    @Test
    void contentWithoutFinishReasonStillCompletes() throws Exception {
        Recorder recorder = new Recorder();
        client.readStream(stream("""
                data: {"choices":[{"delta":{"content":"hello"}}]}
                data: [DONE]
                """), recorder);

        assertThat(recorder.content.toString()).isEqualTo("hello");
        assertThat(recorder.error).isNull();
        assertThat(recorder.completed).isTrue();
    }

    private static ByteArrayInputStream stream(String body) {
        return new ByteArrayInputStream(body.getBytes(StandardCharsets.UTF_8));
    }

    private static class Recorder implements OpenAiCompatibleClient.StreamCallback {
        final StringBuilder content = new StringBuilder();
        final List<OpenAiCompatibleClient.AggregatedToolCall> toolCalls = new ArrayList<>();
        String finishReason;
        Throwable error;
        boolean completed;

        @Override
        public void onContentDelta(String text) {
            content.append(text);
        }

        @Override
        public void onToolCallComplete(OpenAiCompatibleClient.AggregatedToolCall toolCall) {
            toolCalls.add(toolCall);
        }

        @Override
        public void onComplete(String finishReason) {
            this.finishReason = finishReason;
            this.completed = true;
        }

        @Override
        public void onError(Throwable error) {
            this.error = error;
        }
    }
}
