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

import cn.xjbpm.rule.properties.RuleServiceProperties;
import cn.xjbpm.rule.properties.SiteProperties;
import cn.xjbpm.rule.repository.entity.SiteEntity;
import jakarta.servlet.http.Cookie;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

/**
 * 站点门禁：fail-closed、常量时间比较、签名 Cookie 与版本失效
 */
class SiteGateSecurityTest {

    private static final String ACCESS_CODE = "ABCDEFGHJKLMNPQRSTUVWXYZ2345";

    private SiteAccessGuard guard;
    private SiteProperties siteProperties;
    private SiteEntity site;

    @BeforeEach
    void setUp() {
        SiteService siteService = mock(SiteService.class);
        siteProperties = new SiteProperties();
        guard = new SiteAccessGuard(siteService, siteProperties,
                new SiteSessionToken(siteProperties, new RuleServiceProperties()));

        site = new SiteEntity();
        site.setSiteKey("demo");
        site.setName("演示站点");
        site.setAccessMode(SiteEntity.ACCESS_MODE_CODE);
        site.setAccessCodeHash(SiteEntity.hashAccessCode(ACCESS_CODE));
        site.setAccessCodeVersion(0);
    }

    @Test
    void blankAccessCodeMustFailClosed() {
        site.setAccessCodeHash(null);
        assertThat(guard.hasConfiguredCode(site)).isFalse();
        assertThat(guard.unlocked(new MockHttpServletRequest("GET", "/s/demo/"), site)).isFalse();

        site.setAccessCodeHash("   ");
        assertThat(guard.unlocked(new MockHttpServletRequest("GET", "/s/demo/"), site)).isFalse();
    }

    /**
     * 只有明文/密文、没有哈希的历史行不能被当成可用访问码，必须等启动回填补齐哈希
     */
    @Test
    void storedCodeWithoutHashMustFailClosed() {
        site.setAccessCodeHash(null);
        site.setAccessCode(ACCESS_CODE);
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/s/demo/");
        request.setParameter("code", ACCESS_CODE);
        assertThat(guard.unlocked(request, site)).isFalse();
    }

    @Test
    void publicSiteNeedsNoCode() {
        site.setAccessMode(SiteEntity.ACCESS_MODE_PUBLIC);
        site.setAccessCodeHash(null);
        assertThat(guard.unlocked(new MockHttpServletRequest("GET", "/s/demo/"), site)).isTrue();
    }

    @Test
    void correctCodeIsAcceptedCaseInsensitivelyAndTrimmed() {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/s/demo/");
        request.setParameter("code", "  abcdefghjklmnpqrstuvwxyz2345  ");
        assertThat(guard.unlocked(request, site)).isTrue();
    }

    @Test
    void wrongOrMissingCodeIsRejected() {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/s/demo/");
        request.setParameter("code", "WRONG");
        assertThat(guard.unlocked(request, site)).isFalse();
        assertThat(guard.unlocked(new MockHttpServletRequest("GET", "/s/demo/"), site)).isFalse();
    }

    @Test
    void grantedCookieDoesNotContainCodeAndCarriesSecurityAttributes() {
        MockHttpServletResponse response = new MockHttpServletResponse();
        guard.grantAccess(response, site);

        String setCookie = response.getHeader("Set-Cookie");
        assertThat(setCookie).isNotNull();
        assertThat(setCookie).doesNotContain(ACCESS_CODE);
        assertThat(setCookie).contains("HttpOnly");
        assertThat(setCookie).contains("Secure");
        assertThat(setCookie).contains("SameSite=Strict");
        assertThat(setCookie).contains("Path=/s/demo");

        String token = extractCookieValue(setCookie);
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/s/demo/");
        request.setCookies(new Cookie(guard.cookieName("demo"), token));
        assertThat(guard.unlocked(request, site)).isTrue();
    }

    @Test
    void rotatingAccessCodeVersionInvalidatesIssuedCookies() {
        MockHttpServletResponse response = new MockHttpServletResponse();
        guard.grantAccess(response, site);
        String token = extractCookieValue(response.getHeader("Set-Cookie"));

        site.setAccessCodeVersion(1);
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/s/demo/");
        request.setCookies(new Cookie(guard.cookieName("demo"), token));
        assertThat(guard.unlocked(request, site)).isFalse();
    }

    @Test
    void tamperedCookieIsRejected() {
        MockHttpServletResponse response = new MockHttpServletResponse();
        guard.grantAccess(response, site);
        String token = extractCookieValue(response.getHeader("Set-Cookie"));
        String tampered = token.substring(0, token.length() - 2) + "aa";

        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/s/demo/");
        request.setCookies(new Cookie(guard.cookieName("demo"), tampered));
        assertThat(guard.unlocked(request, site)).isFalse();
    }

    @Test
    void generatedAccessCodeHas128BitEntropy() {
        assertThat(SiteEntity.generateAccessCode()).hasSize(26);
    }

    private String extractCookieValue(String setCookie) {
        String head = setCookie.split(";", 2)[0];
        return head.substring(head.indexOf('=') + 1);
    }
}
