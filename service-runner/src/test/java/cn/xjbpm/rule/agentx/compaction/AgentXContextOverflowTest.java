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
package cn.xjbpm.rule.agentx.compaction;

import io.agentscope.extensions.model.openai.exception.OpenAIException;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 超限识别口径：状态码 400/413/422 + 关键词双重判定；窗口解析兼容常见报错格式。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
class AgentXContextOverflowTest {

    @Test
    void detectsOpenAiContextLengthError() {
        Throwable error = OpenAIException.create(400,
                "This model's maximum context length is 32768 tokens. However, you requested 40000 tokens.",
                "context_length_exceeded", "{\"error\":{\"code\":\"context_length_exceeded\"}}");

        assertTrue(AgentXContextOverflow.isOverflow(error));
        assertEquals(32768, AgentXContextOverflow.reportedWindow(error));
    }

    @Test
    void detectsOverflowFromResponseBody() {
        Throwable error = OpenAIException.create(400, "Bad Request", "invalid_request_error",
                "{\"error\":{\"message\":\"prompt is too long: 210000 tokens > 200000 maximum\"}}");

        assertTrue(AgentXContextOverflow.isOverflow(error));
        assertEquals(200000, AgentXContextOverflow.reportedWindow(error));
    }

    @Test
    void detectsDashScopeRangeMessage() {
        Throwable error = OpenAIException.create(422, "Range of input length should be [1, 131072]",
                "invalid_parameter_error", null);

        assertTrue(AgentXContextOverflow.isOverflow(error));
        assertEquals(131072, AgentXContextOverflow.reportedWindow(error));
    }

    @Test
    void detectsWrappedCauseMessage() {
        Throwable wrapped = new RuntimeException("model call failed",
                new IllegalStateException("the input length exceeds the context length"));

        assertTrue(AgentXContextOverflow.isOverflow(wrapped));
        assertEquals(0, AgentXContextOverflow.reportedWindow(wrapped), "没有报数时按估算收敛");
    }

    @Test
    void ignoresNonOverflowBadRequest() {
        assertFalse(AgentXContextOverflow.isOverflow(
                OpenAIException.create(400, "invalid temperature", null, "{}")));
    }

    @Test
    void ignoresOverflowPhraseOnOtherStatus() {
        assertFalse(AgentXContextOverflow.isOverflow(
                OpenAIException.create(429, "context length rate limited", null, "{}")));
    }

    @Test
    void ignoresImplausibleWindowNumber() {
        Throwable error = OpenAIException.create(400, "maximum context length is 512 tokens", null, null);

        assertTrue(AgentXContextOverflow.isOverflow(error));
        assertEquals(0, AgentXContextOverflow.reportedWindow(error), "低于 1K 的报数不可信");
    }
}
