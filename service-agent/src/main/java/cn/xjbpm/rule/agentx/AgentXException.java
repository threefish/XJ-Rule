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
package cn.xjbpm.rule.agentx;

/**
 * 带错误码的业务异常，由 API 层转换为 {@code ResultVO.fail(code, message)}。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
public class AgentXException extends RuntimeException {

    public static final String CODE_NOT_FOUND = "SESSION_NOT_FOUND";
    public static final String CODE_FORBIDDEN = "FORBIDDEN";
    public static final String CODE_BUSY = "SESSION_BUSY";
    public static final String CODE_GLOBAL_BUSY = "GLOBAL_BUSY";
    public static final String CODE_MODEL_UNAVAILABLE = "MODEL_UNAVAILABLE";
    public static final String CODE_DISABLED = "AGENTX_DISABLED";
    public static final String CODE_INVALID_STATE = "INVALID_STATE";

    private final String code;

    public AgentXException(String code, String message) {
        super(message);
        this.code = code;
    }

    public String getCode() {
        return code;
    }
}
