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
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.security.SecureRandom;
import java.util.Locale;
import java.util.Set;

/**
 * 口令策略：长度、弱口令与用户名相同；并负责生成符合策略的随机初始密码
 *
 * @author 黄川 huchuc@vip.qq.com
 */
@Component
@RequiredArgsConstructor
public class PasswordPolicy {

    private static final Set<String> COMMON_PASSWORDS = Set.of(
            "123456789012", "1234567890123", "password1234", "password12345",
            "qwertyuiop12", "qwertyuiop123", "admin1234567", "admin12345678",
            "abc123456789", "111111111111", "000000000000", "iloveyou1234",
            "superadmin", "superadmin123", "letmein12345", "welcome12345");

    /**
     * 随机密码默认长度；至少满足策略下限
     */
    private static final int RANDOM_PASSWORD_LENGTH = 16;

    private static final int MAX_PASSWORD_LENGTH = 64;

    /**
     * 去除易混淆字符（0/O、1/l/I、2/Z）
     */
    private static final char[] UPPER = "ABCDEFGHJKLMNPQRSTUVWXY".toCharArray();
    private static final char[] LOWER = "abcdefghijkmnpqrstuvwxyz".toCharArray();
    private static final char[] DIGIT = "3456789".toCharArray();
    private static final char[] SYMBOL = "!@#$%^&*-_=+".toCharArray();
    private static final char[] ALL = (new String(UPPER) + new String(LOWER)
            + new String(DIGIT) + new String(SYMBOL)).toCharArray();

    private static final SecureRandom RANDOM = new SecureRandom();

    private final AuthProperties authProperties;

    /**
     * 生成满足 {@link #validate} 的随机密码：保证四类字符各至少一个
     */
    public String generateRandom() {
        int minLength = Math.max(authProperties.getPasswordMinLength(), 8);
        int length = Math.min(Math.max(minLength, RANDOM_PASSWORD_LENGTH), MAX_PASSWORD_LENGTH);
        char[] chars = new char[length];
        chars[0] = pick(UPPER);
        chars[1] = pick(LOWER);
        chars[2] = pick(DIGIT);
        chars[3] = pick(SYMBOL);
        for (int i = 4; i < length; i++) {
            chars[i] = pick(ALL);
        }
        for (int i = length - 1; i > 0; i--) {
            int j = RANDOM.nextInt(i + 1);
            char tmp = chars[i];
            chars[i] = chars[j];
            chars[j] = tmp;
        }
        return new String(chars);
    }

    private static char pick(char[] pool) {
        return pool[RANDOM.nextInt(pool.length)];
    }

    public void validate(String rawPassword, String username) {
        if (!StringUtils.hasText(rawPassword)) {
            throw new IllegalArgumentException("密码不能为空");
        }
        String password = rawPassword.trim();
        int minLength = Math.max(authProperties.getPasswordMinLength(), 8);
        if (password.length() < minLength) {
            throw new IllegalArgumentException("密码长度至少 " + minLength + " 位");
        }
        if (password.length() > 64) {
            throw new IllegalArgumentException("密码长度不能超过 64 位");
        }
        if (username != null && password.equalsIgnoreCase(username.trim())) {
            throw new IllegalArgumentException("密码不能与用户名相同");
        }
        if (COMMON_PASSWORDS.contains(password.toLowerCase(Locale.ROOT))) {
            throw new IllegalArgumentException("密码过于简单，请更换更复杂的密码");
        }
    }
}
