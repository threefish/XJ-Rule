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

package cn.xjbpm.rule.channel.wechat;

import javax.crypto.Cipher;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.HexFormat;

/**
 * 微信 CDN 媒体的 AES-128-ECB/PKCS#7 编解码与密钥格式归一化。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
public final class WeChatMediaCrypto {

    private static final String TRANSFORMATION = "AES/ECB/PKCS5Padding";
    private static final int KEY_BYTES = 16;
    private static final int BLOCK_BYTES = 16;
    private static final SecureRandom RANDOM = new SecureRandom();

    private WeChatMediaCrypto() {
    }

    public static byte[] decrypt(byte[] encrypted, String aesKey) {
        if (encrypted == null || encrypted.length == 0) {
            throw new IllegalArgumentException("微信媒体密文为空");
        }
        if (encrypted.length % BLOCK_BYTES != 0) {
            throw new IllegalArgumentException("微信媒体密文长度不是 AES 块的整数倍");
        }
        try {
            Cipher cipher = Cipher.getInstance(TRANSFORMATION);
            cipher.init(Cipher.DECRYPT_MODE, new SecretKeySpec(decodeKey(aesKey), "AES"));
            return cipher.doFinal(encrypted);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("微信媒体解密失败", e);
        }
    }

    public static byte[] encrypt(byte[] plaintext, byte[] key) {
        if (plaintext == null) {
            throw new IllegalArgumentException("微信媒体明文不能为空");
        }
        if (key == null || key.length != KEY_BYTES) {
            throw new IllegalArgumentException("微信媒体密钥长度必须为 16 字节");
        }
        try {
            Cipher cipher = Cipher.getInstance(TRANSFORMATION);
            cipher.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(key, "AES"));
            return cipher.doFinal(plaintext);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("微信媒体加密失败", e);
        }
    }

    public static long paddedSize(long plaintextSize) {
        return (plaintextSize / BLOCK_BYTES + 1) * BLOCK_BYTES;
    }

    public static byte[] randomKey() {
        byte[] key = new byte[KEY_BYTES];
        RANDOM.nextBytes(key);
        return key;
    }

    public static String randomHex(int bytes) {
        if (bytes <= 0) {
            throw new IllegalArgumentException("随机值长度必须大于 0");
        }
        byte[] value = new byte[bytes];
        RANDOM.nextBytes(value);
        return HexFormat.of().formatHex(value);
    }

    public static String md5Hex(byte[] data) {
        if (data == null) {
            throw new IllegalArgumentException("媒体内容不能为空");
        }
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("MD5").digest(data));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("当前运行时不支持 MD5", e);
        }
    }

    /**
     * 参考实现出站写入的是 Base64(hex 字符串)，入站同时兼容 Base64(raw16) 与 Base64(hex32)。
     */
    public static String mediaAesKey(byte[] key) {
        if (key == null || key.length != KEY_BYTES) {
            throw new IllegalArgumentException("微信媒体密钥长度必须为 16 字节");
        }
        return Base64.getEncoder().encodeToString(
                HexFormat.of().formatHex(key).getBytes(StandardCharsets.US_ASCII));
    }

    private static byte[] decodeKey(String value) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException("缺少微信媒体密钥");
        }
        String key = value.strip();
        if (key.matches("[0-9a-fA-F]{32}")) {
            return HexFormat.of().parseHex(key);
        }
        byte[] decoded;
        try {
            decoded = Base64.getDecoder().decode(key);
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("微信媒体密钥不是合法的十六进制或 Base64", e);
        }
        if (decoded.length == KEY_BYTES) {
            return decoded;
        }
        if (decoded.length == 32) {
            String hex = new String(decoded, StandardCharsets.US_ASCII);
            if (hex.matches("[0-9a-fA-F]{32}")) {
                return HexFormat.of().parseHex(hex);
            }
        }
        throw new IllegalArgumentException("微信媒体密钥长度或格式不正确");
    }
}
