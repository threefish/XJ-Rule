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
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.time.Instant;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 登录失败计数：IP 维度硬限流，账号维度递增延迟 + 验证码。
 * <p>
 * 账号维度不做永久拒绝：攻击者可以伪造失败次数把别人锁在门外，
 * 因此命中上限后只加延迟与验证码，正确密码仍可登录。IP 维度才是防撞库的主手段。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
@Service
@RequiredArgsConstructor
public class LoginAttemptService {

    private static final int MAX_KEYS = 20_000;

    /**
     * 账号维度最大延迟 4 秒，超过后不再增长，避免请求长时间挂起
     */
    private static final int MAX_ACCOUNT_DELAY_SHIFT = 2;

    private final AuthProperties authProperties;
    private final Map<String, Attempt> attempts = new ConcurrentHashMap<>();

    /**
     * IP 维度达到上限：直接拒绝，不再校验密码
     */
    public boolean ipLocked(String ip) {
        return count(ipKey(ip), Instant.now()) >= authProperties.getLoginFailureLimit();
    }

    /**
     * 账号维度达到上限：登录仍会校验密码，但失败时返回 429 而不是 401
     */
    public boolean accountAtLimit(String username) {
        return count(userKey(username), Instant.now()) >= authProperties.getLoginFailureLimit();
    }

    /**
     * 账号维度的递增延迟（毫秒）：未达验证码阈值不加延迟，之后 1s / 2s / 4s 封顶
     */
    public long accountDelayMillis(String username) {
        int failures = count(userKey(username), Instant.now());
        int captchaAfter = Math.max(1, authProperties.getCaptchaAfterFailures());
        if (failures < captchaAfter) {
            return 0L;
        }
        int shift = Math.min(failures - captchaAfter, MAX_ACCOUNT_DELAY_SHIFT);
        return 1000L << shift;
    }

    public boolean captchaRequired(String ip, String username) {
        if (AuthProperties.CAPTCHA_ALWAYS.equalsIgnoreCase(authProperties.getCaptchaMode())) {
            return true;
        }
        if (!AuthProperties.CAPTCHA_AFTER_FAILURES.equalsIgnoreCase(authProperties.getCaptchaMode())) {
            return false;
        }
        return failures(ip, username) >= authProperties.getCaptchaAfterFailures();
    }

    public int failures(String ip, String username) {
        Instant now = Instant.now();
        int ipFailures = count(ipKey(ip), now);
        int userFailures = count(userKey(username), now);
        return Math.max(ipFailures, userFailures);
    }

    public void recordFailure(String ip, String username) {
        Instant now = Instant.now();
        Duration window = Duration.ofMinutes(authProperties.getLoginFailureWindowMinutes());
        if (attempts.size() > MAX_KEYS) {
            attempts.entrySet().removeIf(entry -> entry.getValue().expiresAt().isBefore(now));
        }
        record(ipKey(ip), now, window);
        record(userKey(username), now, window);
    }

    public void reset(String ip, String username) {
        attempts.remove(ipKey(ip));
        attempts.remove(userKey(username));
    }

    /**
     * 管理员解锁指定账号（IP 维度会随窗口自然过期）
     */
    public void unlock(String username) {
        attempts.remove(userKey(username));
    }

    private void record(String key, Instant now, Duration window) {
        attempts.compute(key, (k, old) -> old == null || old.expiresAt().isBefore(now)
                ? new Attempt(1, now.plus(window))
                : new Attempt(old.count() + 1, old.expiresAt()));
    }

    private int count(String key, Instant now) {
        Attempt attempt = attempts.get(key);
        if (attempt == null || attempt.expiresAt().isBefore(now)) {
            return 0;
        }
        return attempt.count();
    }

    private String ipKey(String ip) {
        return "ip:" + (ip == null ? "unknown" : ip);
    }

    private String userKey(String username) {
        return "user:" + (username == null ? "" : username.trim().toLowerCase(Locale.ROOT));
    }

    private record Attempt(int count, Instant expiresAt) {
    }
}
