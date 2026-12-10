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

package cn.xjbpm.rule.vo.common;

import cn.xjbpm.rule.error.ErrorCode;
import com.fasterxml.jackson.annotation.JsonInclude;
import lombok.Data;
import org.springframework.http.HttpStatus;

/**
 * @author 黄川 huchuc@vip.qq.com
 */
@Data
public class ResultVO<T> {

    private T data;
    private String message;
    private Integer code;

    /**
     * 稳定错误码，前端按它分支；成功响应不返回
     */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    private String errorCode;

    /**
     * 异常响应的追踪号，便于用户反馈时在日志中定位；成功响应不返回
     */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    private String traceId;

    public static <T> ResultVO<T> success(T result) {
        ResultVO resultVO = new ResultVO();
        resultVO.setData(result);
        resultVO.setCode(HttpStatus.OK.value());
        return resultVO;
    }

    public static <T> ResultVO<T> fail(String result) {
        return fail(HttpStatus.INTERNAL_SERVER_ERROR.value(), result);
    }

    public static ResultVO fail(int value, String result) {
        ResultVO resultVO = new ResultVO();
        resultVO.setData(result);
        resultVO.setMessage(result);
        resultVO.setCode(value);
        resultVO.setErrorCode(ErrorCode.fromStatus(value));
        return resultVO;
    }

    public static ResultVO fail(int value, String result, String traceId) {
        ResultVO resultVO = fail(value, result);
        resultVO.setTraceId(traceId);
        return resultVO;
    }

    /**
     * 指定更具体的错误码（例如 401 下区分 AUTH_EXPIRED），其余字段语义不变
     */
    public static ResultVO fail(int value, String errorCode, String result, String traceId) {
        ResultVO resultVO = fail(value, result);
        resultVO.setErrorCode(errorCode);
        resultVO.setTraceId(traceId);
        return resultVO;
    }
}