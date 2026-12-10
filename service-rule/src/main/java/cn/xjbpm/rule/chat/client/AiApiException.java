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

/**
 * AI API 调用异常，携带 HTTP 状态码以支持上层判断是否可重试。
 */
public class AiApiException extends RuntimeException {

    private final int statusCode;

    /** HTTP 错误响应 */
    public AiApiException(int statusCode, String message) {
        super(message);
        this.statusCode = statusCode;
    }

    /** 网络异常等无 HTTP 响应的情况 */
    public AiApiException(String message, Throwable cause) {
        super(message, cause);
        this.statusCode = 0;
    }

    public int getStatusCode() {
        return statusCode;
    }

    /**
     * 是否可安全重试：服务端临时过载/限流/网络异常，而非客户端参数错误。
     */
    public boolean isRetryable() {
        if (statusCode == 0) return true;
        return statusCode == 429 || statusCode >= 500;
    }
}
