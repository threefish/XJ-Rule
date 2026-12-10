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
package cn.xjbpm.rule.error;

/**
 * 稳定错误码：前端按错误码分支，不解析面向用户的文案；HTTP 状态与之一致。
 * <p>
 * 只做分层与稳定传输，不承载内部细节——内部原因仍在日志里按 traceId 关联。
 */
public final class ErrorCode {

    public static final String VALIDATION_FAILED = "VALIDATION_FAILED";
    public static final String AUTH_REQUIRED = "AUTH_REQUIRED";
    public static final String AUTH_EXPIRED = "AUTH_EXPIRED";
    public static final String PASSWORD_CHANGE_REQUIRED = "PASSWORD_CHANGE_REQUIRED";
    public static final String FORBIDDEN = "FORBIDDEN";
    public static final String NOT_FOUND = "NOT_FOUND";
    public static final String CONFLICT = "CONFLICT";
    public static final String METHOD_NOT_ALLOWED = "METHOD_NOT_ALLOWED";
    public static final String RATE_LIMITED = "RATE_LIMITED";
    public static final String INTERNAL_ERROR = "INTERNAL_ERROR";

    private ErrorCode() {
    }

    /**
     * 按 HTTP 状态给旧调用点补默认错误码，保证所有失败响应都有稳定 code
     */
    public static String fromStatus(int status) {
        return switch (status) {
            case 400 -> VALIDATION_FAILED;
            case 401 -> AUTH_REQUIRED;
            case 403 -> FORBIDDEN;
            case 404 -> NOT_FOUND;
            case 405 -> METHOD_NOT_ALLOWED;
            case 409 -> CONFLICT;
            case 428 -> PASSWORD_CHANGE_REQUIRED;
            case 429 -> RATE_LIMITED;
            case 500 -> INTERNAL_ERROR;
            default -> status >= 500 ? INTERNAL_ERROR : "ERROR_" + status;
        };
    }
}
