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

package cn.xjbpm.rule.api;

import cn.xjbpm.rule.service.CaptchaService;
import cn.xjbpm.rule.service.ClientIpResolver;
import cn.xjbpm.rule.service.LoginAttemptService;
import cn.xjbpm.rule.vo.CaptchaVO;
import cn.xjbpm.rule.vo.common.ResultVO;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 登录验证码（公开接口，不在 /manage/** 鉴权范围内）
 *
 * @author 黄川 huchuc@vip.qq.com
 */
@RestController
@RequiredArgsConstructor
public class CaptchaApi {

    private final CaptchaService captchaService;

    private final ClientIpResolver clientIpResolver;

    private final LoginAttemptService loginAttemptService;

    @GetMapping("/captcha")
    public ResultVO<CaptchaVO> captcha(HttpServletRequest request, HttpServletResponse response) {
        response.setHeader("Cache-Control", "no-store");
        return ResultVO.success(captchaService.issue(clientIpResolver.resolve(request)));
    }

    /**
     * 登录场景按需下发验证码：仅在已触发验证码（失败次数达阈值或强制模式）时返回验证码，
     * 否则 data 为空，前端据此决定是否展示验证码输入。
     */
    @GetMapping("/captcha/login")
    public ResultVO<CaptchaVO> loginCaptcha(@RequestParam(required = false) String username,
                                            HttpServletRequest request, HttpServletResponse response) {
        String ip = clientIpResolver.resolve(request);
        if (!loginAttemptService.captchaRequired(ip, username)) {
            return ResultVO.success(null);
        }
        response.setHeader("Cache-Control", "no-store");
        return ResultVO.success(captchaService.issue(ip));
    }
}
