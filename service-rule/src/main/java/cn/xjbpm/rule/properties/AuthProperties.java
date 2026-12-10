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

package cn.xjbpm.rule.properties;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;

/**
 * 登录安全配置
 *
 * @author 黄川 huchuc@vip.qq.com
 */
@Data
@Component
@ConfigurationProperties(prefix = "rule.auth")
public class AuthProperties {

    public static final String CAPTCHA_ALWAYS = "always";
    public static final String CAPTCHA_AFTER_FAILURES = "after-failures";
    public static final String CAPTCHA_OFF = "off";

    /**
     * 验证码触发模式：always / after-failures / off
     */
    private String captchaMode = CAPTCHA_AFTER_FAILURES;

    /**
     * 验证码有效期（秒）
     */
    private int captchaTtlSeconds = 120;

    /**
     * after-failures 模式下，同一 IP 或账号连续失败多少次后强制验证码
     */
    private int captchaAfterFailures = 3;

    /**
     * 同一 IP 或账号在窗口内允许的失败次数，达到后锁定
     */
    private int loginFailureLimit = 5;

    /**
     * 失败计数窗口（分钟）
     */
    private int loginFailureWindowMinutes = 15;

    /**
     * 密码最小长度
     */
    private int passwordMinLength = 12;

    /**
     * 首次登录是否强制修改密码
     */
    private boolean forcePasswordChangeOnFirstLogin = true;

    /**
     * 可信反向代理地址（IP 精确匹配）。只有来自这些地址的请求才采信 X-Forwarded-For。
     * 启动期配置，不进入系统配置表，避免运行期改错导致限流被绕过。
     */
    private List<String> trustedProxies = new ArrayList<>();
}
