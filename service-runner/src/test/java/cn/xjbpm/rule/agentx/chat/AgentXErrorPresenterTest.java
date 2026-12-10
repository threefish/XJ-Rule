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
package cn.xjbpm.rule.agentx.chat;

import cn.xjbpm.rule.agentx.AgentXException;
import cn.xjbpm.rule.service.llm.LlmQuotaService;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.agentscope.extensions.model.openai.exception.OpenAIException;
import org.junit.jupiter.api.Test;

import java.net.ConnectException;
import java.net.http.HttpTimeoutException;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 运行异常用户化：模型 HTTP 错误按状态码给中文建议，详情保留根因，未知异常兜底。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
class AgentXErrorPresenterTest {

    private final ObjectMapper mapper = new ObjectMapper();

    @Test
    void authenticationErrorPointsToModelManagement() {
        OpenAIException auth = OpenAIException.create(401,
                "OpenAI API request failed with status 401 | {\"detail\":\"无效的令牌格式，需要 sk- 前缀\"}",
                null, "{\"detail\":\"无效的令牌格式，需要 sk- 前缀\"}");

        AgentXErrorPresenter.Presented presented =
                AgentXErrorPresenter.present(new RuntimeException("stream failed", auth), mapper);

        assertEquals(AgentXErrorPresenter.CODE_AUTH, presented.code());
        assertEquals("模型服务鉴权失败", presented.title());
        assertTrue(presented.message().contains("模型管理"), presented.message());
        assertTrue(presented.message().contains("无效的令牌格式，需要 sk- 前缀"), presented.message());
        assertTrue(presented.detail().contains("status 401"), presented.detail());
    }

    @Test
    void rateLimitErrorSuggestsRetry() {
        OpenAIException rate = OpenAIException.create(429,
                "OpenAI API request failed with status 429",
                null, "{\"error\":{\"message\":\"Rate limit reached\"}}");

        AgentXErrorPresenter.Presented presented = AgentXErrorPresenter.present(rate, mapper);

        assertEquals(AgentXErrorPresenter.CODE_RATE_LIMITED, presented.code());
        assertTrue(presented.message().contains("稍后重试"), presented.message());
        assertTrue(presented.message().contains("Rate limit reached"), presented.message());
    }

    @Test
    void serverErrorReportsTemporaryUnavailable() {
        OpenAIException internal = OpenAIException.create(503, "upstream unavailable", null, null);

        AgentXErrorPresenter.Presented presented = AgentXErrorPresenter.present(internal, mapper);

        assertEquals(AgentXErrorPresenter.CODE_UNAVAILABLE, presented.code());
        assertEquals("模型服务暂时不可用", presented.title());
        assertFalse(presented.message().contains("服务端提示"), "空响应体不应拼接提示");
    }

    @Test
    void notFoundPointsToModelName() {
        OpenAIException notFound = OpenAIException.create(404, "model not found", null,
                "{\"message\":\"The model `foo` does not exist\"}");

        AgentXErrorPresenter.Presented presented = AgentXErrorPresenter.present(notFound, mapper);

        assertEquals(AgentXErrorPresenter.CODE_NOT_FOUND, presented.code());
        assertTrue(presented.message().contains("模型名称"), presented.message());
        assertTrue(presented.message().contains("does not exist"), presented.message());
    }

    @Test
    void timeoutDetectedFromCause() {
        AgentXErrorPresenter.Presented presented = AgentXErrorPresenter.present(
                new RuntimeException(new HttpTimeoutException("request timed out")), mapper);

        assertEquals(AgentXErrorPresenter.CODE_TIMEOUT, presented.code());
        assertEquals("模型响应超时", presented.title());
    }

    @Test
    void reactorBlockTimeoutDetected() {
        AgentXErrorPresenter.Presented presented = AgentXErrorPresenter.present(
                new IllegalStateException("Timeout on blocking read for 300000000 NANOSECONDS"), mapper);

        assertEquals(AgentXErrorPresenter.CODE_TIMEOUT, presented.code());
    }

    @Test
    void connectionFailureSuggestsBaseUrl() {
        AgentXErrorPresenter.Presented presented = AgentXErrorPresenter.present(
                new RuntimeException(new ConnectException("Connection refused")), mapper);

        assertEquals(AgentXErrorPresenter.CODE_UNREACHABLE, presented.code());
        assertEquals("无法连接模型服务", presented.title());
        assertTrue(presented.message().contains("Base URL"), presented.message());
    }

    @Test
    void nonJsonBodyIsShownAsHint() {
        OpenAIException auth = OpenAIException.create(401, "unauthorized", null, "Unauthorized");

        AgentXErrorPresenter.Presented presented = AgentXErrorPresenter.present(auth, mapper);

        assertEquals(AgentXErrorPresenter.CODE_AUTH, presented.code());
        assertTrue(presented.message().contains("Unauthorized"), presented.message());
    }

    @Test
    void unknownErrorKeepsOriginalMessage() {
        AgentXErrorPresenter.Presented presented = AgentXErrorPresenter.present(
                new IllegalStateException("模型不可用或未启用: foo"), mapper);

        assertEquals(AgentXErrorPresenter.CODE_FAILED, presented.code());
        assertEquals("模型不可用或未启用: foo", presented.message());
        assertNull(presented.detail(), "说明与详情一致时不重复展示");
    }

    @Test
    void contextOverflowGetsDedicatedHint() {
        OpenAIException overflow = OpenAIException.create(400,
                "This model's maximum context length is 32768 tokens. However, you requested 40000 tokens.",
                "context_length_exceeded", null);

        AgentXErrorPresenter.Presented presented = AgentXErrorPresenter.present(overflow, mapper);

        assertEquals(AgentXErrorPresenter.CODE_CONTEXT_OVERFLOW, presented.code());
        assertEquals("上下文超出模型窗口", presented.title());
        assertTrue(presented.message().contains("压缩"), presented.message());
    }

    @Test
    void quotaExceededGetsDedicatedHint() {
        AgentXErrorPresenter.Presented presented = AgentXErrorPresenter.present(
                new RuntimeException(new AgentXException(LlmQuotaService.QUOTA_EXCEEDED_CODE,
                        LlmQuotaService.QUOTA_EXCEEDED_MESSAGE)), mapper);

        assertEquals(LlmQuotaService.QUOTA_EXCEEDED_CODE, presented.code());
        assertEquals("AI 用量已达上限", presented.title());
        assertEquals(LlmQuotaService.QUOTA_EXCEEDED_MESSAGE, presented.message());
    }

    @Test
    void concurrencyExceededGetsDedicatedHint() {
        AgentXErrorPresenter.Presented presented = AgentXErrorPresenter.present(
                new AgentXException(LlmQuotaService.CONCURRENCY_EXCEEDED_CODE,
                        "当前账号同时进行的对话数已达上限（1）"), mapper);

        assertEquals(LlmQuotaService.CONCURRENCY_EXCEEDED_CODE, presented.code());
        assertEquals("对话并发已达上限", presented.title());
    }

    @Test
    void nullErrorFallsBack() {
        AgentXErrorPresenter.Presented presented = AgentXErrorPresenter.present(null, mapper);

        assertEquals(AgentXErrorPresenter.CODE_FAILED, presented.code());
        assertNotNull(presented.message());
    }
}
