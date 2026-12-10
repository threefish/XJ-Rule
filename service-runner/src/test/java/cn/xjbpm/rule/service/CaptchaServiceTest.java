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

package cn.xjbpm.rule.service;

import cn.xjbpm.rule.properties.AuthProperties;
import cn.xjbpm.rule.vo.CaptchaVO;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * CaptchaServiceTest服务
 *
 * @author 黄川 huchuc@vip.qq.com
 */
class CaptchaServiceTest {

    private CaptchaService captchaService;

    @BeforeEach
    void setUp() {
        AuthProperties properties = new AuthProperties();
        properties.setCaptchaTtlSeconds(120);
        captchaService = new CaptchaService(properties);
    }

    @Test
    void issuedCaptchaCanBeVerifiedOnce() {
        CaptchaVO vo = captchaService.issue("1.1.1.1");
        assertThat(vo.getCaptchaId()).isNotBlank();
        assertThat(vo.getImage()).startsWith("data:image/svg+xml;base64,");

        String answer = captchaService.peekAnswer(vo.getCaptchaId());
        assertThat(captchaService.verify(vo.getCaptchaId(), answer, "1.1.1.1")).isTrue();
        assertThat(captchaService.verify(vo.getCaptchaId(), answer, "1.1.1.1")).isFalse();
    }

    @Test
    void wrongAnswerOrIpIsRejected() {
        CaptchaVO vo = captchaService.issue("1.1.1.1");
        String answer = captchaService.peekAnswer(vo.getCaptchaId());
        assertThat(captchaService.verify(vo.getCaptchaId(), "999", "1.1.1.1")).isFalse();

        CaptchaVO second = captchaService.issue("1.1.1.1");
        assertThat(captchaService.verify(second.getCaptchaId(),
                captchaService.peekAnswer(second.getCaptchaId()), "2.2.2.2")).isFalse();
    }

    @Test
    void expiredCaptchaIsRejected() {
        AuthProperties properties = new AuthProperties();
        properties.setCaptchaTtlSeconds(-1);
        CaptchaService expired = new CaptchaService(properties);
        CaptchaVO vo = expired.issue("1.1.1.1");
        assertThat(expired.verify(vo.getCaptchaId(), expired.peekAnswer(vo.getCaptchaId()), "1.1.1.1")).isFalse();
    }
}
