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
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.Base64;

/**
 * 站点门禁会话令牌
 * <p>
 * Cookie 只携带签名后的 {@code 站点标识 + 访问码版本 + 过期时间}，不再保存访问码原文；
 * 重置访问码会递增版本，旧 Cookie 立即失效。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
@Component
@RequiredArgsConstructor
public class SiteSessionToken {

    private static final String VERSION_PREFIX = "v1";
    private static final String HMAC_ALGORITHM = "HmacSHA256";
    private static final String SECRET_DOMAIN = "xj-rule:site-session:";

    private final SiteProperties siteProperties;
    private final RuleServiceProperties ruleServiceProperties;

    public String issue(SiteEntity site, Instant expiresAt) {
        String payload = payload(site, expiresAt.getEpochSecond());
        return VERSION_PREFIX + "." + Base64.getUrlEncoder().withoutPadding()
                .encodeToString(payload.getBytes(StandardCharsets.UTF_8))
                + "." + Base64.getUrlEncoder().withoutPadding().encodeToString(sign(payload));
    }

    public boolean verify(String token, SiteEntity site) {
        if (!StringUtils.hasText(token)) {
            return false;
        }
        String[] parts = token.split("\\.");
        if (parts.length != 3 || !VERSION_PREFIX.equals(parts[0])) {
            return false;
        }
        String payload;
        byte[] signature;
        try {
            payload = new String(Base64.getUrlDecoder().decode(parts[1]), StandardCharsets.UTF_8);
            signature = Base64.getUrlDecoder().decode(parts[2]);
        } catch (IllegalArgumentException e) {
            return false;
        }
        if (!MessageDigest.isEqual(sign(payload), signature)) {
            return false;
        }
        String[] fields = payload.split(":");
        if (fields.length != 3) {
            return false;
        }
        if (!site.getSiteKey().equals(fields[0])) {
            return false;
        }
        if (accessCodeVersion(site) != parseLong(fields[1])) {
            return false;
        }
        return parseLong(fields[2]) > Instant.now().getEpochSecond();
    }

    private String payload(SiteEntity site, long expiresEpochSecond) {
        return site.getSiteKey() + ":" + accessCodeVersion(site) + ":" + expiresEpochSecond;
    }

    private int accessCodeVersion(SiteEntity site) {
        return site.getAccessCodeVersion() == null ? 0 : site.getAccessCodeVersion();
    }

    private long parseLong(String value) {
        try {
            return Long.parseLong(value);
        } catch (NumberFormatException e) {
            return -1L;
        }
    }

    private byte[] sign(String payload) {
        try {
            Mac mac = Mac.getInstance(HMAC_ALGORITHM);
            mac.init(new SecretKeySpec(secret().getBytes(StandardCharsets.UTF_8), HMAC_ALGORITHM));
            return mac.doFinal(payload.getBytes(StandardCharsets.UTF_8));
        } catch (Exception e) {
            throw new IllegalStateException("站点会话签名失败", e);
        }
    }

    private String secret() {
        String configured = siteProperties.getSessionSecret();
        String base = StringUtils.hasText(configured) ? configured : ruleServiceProperties.getJwtSecret();
        return SECRET_DOMAIN + base;
    }
}
