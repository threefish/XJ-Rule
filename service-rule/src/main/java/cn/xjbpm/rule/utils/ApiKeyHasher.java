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

package cn.xjbpm.rule.utils;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.HexFormat;
import java.util.regex.Pattern;

/**
 * OpenAPI API Key 的生成与哈希。
 * <p>
 * 数据库只保存 SHA-256 哈希，明文只在创建/重置时返回一次；校验使用常量时间比较。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
public final class ApiKeyHasher {

    private static final SecureRandom RANDOM = new SecureRandom();
    private static final Pattern HASH_PATTERN = Pattern.compile("^[0-9a-f]{64}$");

    private ApiKeyHasher() {
    }

    /**
     * 生成 256 位随机 Key（Base64 URL 编码，43 字符，无 padding）
     */
    public static String generate() {
        byte[] bytes = new byte[32];
        RANDOM.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    /**
     * SHA-256 十六进制哈希（小写，64 字符）
     */
    public static String hash(String raw) {
        if (raw == null) {
            throw new IllegalArgumentException("API Key 不能为空");
        }
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest(raw.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 不可用", e);
        }
    }

    /**
     * 常量时间比较明文与已存哈希
     */
    public static boolean matches(String raw, String storedHash) {
        if (raw == null || storedHash == null) {
            return false;
        }
        byte[] expected = storedHash.getBytes(StandardCharsets.UTF_8);
        byte[] actual = hash(raw).getBytes(StandardCharsets.UTF_8);
        return MessageDigest.isEqual(expected, actual);
    }

    public static boolean isHashed(String value) {
        return value != null && HASH_PATTERN.matcher(value).matches();
    }
}
