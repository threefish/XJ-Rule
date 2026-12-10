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

package cn.xjbpm.rule.vo;

import cn.xjbpm.rule.constant.TimeFormats;
import com.fasterxml.jackson.annotation.JsonFormat;
import jakarta.validation.constraints.NotBlank;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 微信扫码登录的请求与响应模型。
 * <p>
 * 响应里只有可编码成二维码的内容与状态，上游 qrcode 令牌、bot_token、微信用户标识都不外发。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
public class WeChatLoginVO {

    public enum Status {
        WAITING,
        SCANNED,
        NEED_VERIFY_CODE,
        VERIFY_CODE_BLOCKED,
        CONFIRMED,
        EXPIRED,
        ALREADY_BOUND
    }

    @Data
    public static class StartRequest {
        @JsonFormat(shape = JsonFormat.Shape.STRING)
        private Long connectionId;
    }

    @Data
    public static class StatusRequest {
        @NotBlank
        private String loginId;
        private String verifyCode;
    }

    @Data
    public static class CancelRequest {
        @NotBlank
        private String loginId;
    }

    @Data
    public static class Session {
        private String loginId;
        private Status status;
        private String qrContent;
        @JsonFormat(pattern = TimeFormats.DATE_TIME_PATTERN, timezone = TimeFormats.ZONE_GMT8)
        private LocalDateTime expiresAt;
        private int refreshRemaining;
        private String message;
        @JsonFormat(shape = JsonFormat.Shape.STRING)
        private Long credentialId;
        private String credentialName;
    }
}