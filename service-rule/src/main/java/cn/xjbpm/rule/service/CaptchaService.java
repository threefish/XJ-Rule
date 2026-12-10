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
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Instant;
import java.util.Base64;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 登录验证码：算术题 SVG，一次性消费并绑定 IP
 *
 * @author 黄川 huchuc@vip.qq.com
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class CaptchaService {

    private static final int MAX_ENTRIES = 10_000;
    private static final SecureRandom RANDOM = new SecureRandom();

    private final AuthProperties authProperties;
    private final Map<String, Entry> entries = new ConcurrentHashMap<>();

    public CaptchaVO issue(String ip) {
        cleanup();
        int left = RANDOM.nextInt(10) + 1;
        int right = RANDOM.nextInt(10) + 1;
        String answer = String.valueOf(left + right);
        String id = randomId();
        entries.put(id, new Entry(answer, ip, Instant.now().plusSeconds(authProperties.getCaptchaTtlSeconds())));
        return new CaptchaVO(id, svg(left, right), authProperties.getCaptchaTtlSeconds());
    }

    /**
     * 校验即消费：无论成功失败都移除，防止重放
     */
    public boolean verify(String captchaId, String answer, String ip) {
        if (captchaId == null || answer == null) {
            return false;
        }
        Entry entry = entries.remove(captchaId);
        if (entry == null || entry.expiresAt().isBefore(Instant.now())) {
            return false;
        }
        if (entry.ip() != null && !entry.ip().equals(ip)) {
            return false;
        }
        byte[] expected = entry.answer().getBytes(StandardCharsets.UTF_8);
        byte[] actual = answer.trim().getBytes(StandardCharsets.UTF_8);
        return MessageDigest.isEqual(expected, actual);
    }

    /**
     * 仅供测试断言使用
     */
    String peekAnswer(String captchaId) {
        Entry entry = entries.get(captchaId);
        return entry == null ? null : entry.answer();
    }

    private void cleanup() {
        if (entries.size() < MAX_ENTRIES) {
            return;
        }
        Instant now = Instant.now();
        entries.entrySet().removeIf(entry -> entry.getValue().expiresAt().isBefore(now));
    }

    private String randomId() {
        byte[] bytes = new byte[18];
        RANDOM.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    private String svg(int left, int right) {
        String svg = """
                <svg xmlns="http://www.w3.org/2000/svg" width="140" height="44" viewBox="0 0 140 44">
                <rect width="140" height="44" rx="6" fill="#f2f4f8"/>
                <text x="70" y="30" text-anchor="middle" font-family="monospace" font-size="22"
                fill="#1f2329">%d + %d = ?</text>
                </svg>
                """.formatted(left, right);
        return "data:image/svg+xml;base64,"
                + Base64.getEncoder().encodeToString(svg.getBytes(StandardCharsets.UTF_8));
    }

    private record Entry(String answer, String ip, Instant expiresAt) {
    }
}
