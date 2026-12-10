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

import jakarta.validation.constraints.NotBlank;
import lombok.Builder;
import lombok.Data;

/**
 * @author 黄川 huchuc@vip.qq.com
 */
@Data
@SuppressWarnings("all")
public class LoginVO {


    @Data
    public static class Request {
        @NotBlank
        private String username;
        @NotBlank
        private String password;

        /**
         * 验证码 ID，服务端要求时必填
         */
        private String captchaId;

        /**
         * 验证码答案
         */
        private String captchaCode;
    }

    @Data
    public static class RefreshRequest {
        @NotBlank
        private String refreshToken;
    }

    @Data
    @Builder
    public static class Response {

        private String username;

        private String displayName;

        /**
         * 角色编码：ROLE_ADMIN / ROLE_USER
         */
        private String roleCode;

        private String roleName;

        private String token;

        private String refreshToken;

        /**
         * 访问令牌有效期（秒）
         */
        private Long expiresIn;

        /**
         * 刷新令牌有效期（秒）
         */
        private Long refreshExpiresIn;

        /**
         * 是否需要先修改初始密码
         */
        private Boolean mustChangePassword;
    }

    @Data
    @Builder
    public static class Profile {

        private String username;

        private String displayName;

        /**
         * 角色编码：ROLE_ADMIN / ROLE_USER
         */
        private String roleCode;

        private String roleName;

        /**
         * 是否需要先修改初始密码
         */
        private Boolean mustChangePassword;

        /**
         * 长任务完成后的通知通道（消息通道 id）；为空表示只做站内提醒
         */
        private Long notifyChannelId;
    }
}