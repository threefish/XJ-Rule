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

import javax.crypto.Cipher;
import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.PBEKeySpec;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;

/**
 * AES-GCM 加密工具。
 * <p>
 * 新写入使用 <b>PBKDF2 派生密钥 + keyId 信封</b>：{@code enc:v2:<keyId>:<base64(iv|cipher)>}。
 * 信封中的 keyId 让 current/previous 密钥可以在不改动历史数据的情况下轮换；
 * 旧版本（口令字节直接截断/补零）产生的密文仍可通过 {@link #decryptLegacy} 读取。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
public final class AESCryptoUtil {

    private static final String ALGORITHM = "AES";
    private static final String TRANSFORMATION = "AES/GCM/NoPadding";
    private static final String KDF_ALGORITHM = "PBKDF2WithHmacSHA256";
    private static final String ENVELOPE_PREFIX = "enc:v2:";
    private static final int GCM_IV_LENGTH = 12;
    private static final int GCM_TAG_LENGTH = 128;
    private static final int PBKDF2_ITERATIONS = 120_000;
    private static final int KEY_BITS = 256;
    private static final Pattern KEY_ID_PATTERN = Pattern.compile("^[A-Za-z0-9._-]{1,64}$");

    /** 派生密钥开销较大，按“口令 + 盐”缓存；只存派生结果，不额外保存口令 */
    private static final Map<String, byte[]> DERIVED_KEYS = new ConcurrentHashMap<>();

    private AESCryptoUtil() {
    }

    /**
     * 使用 PBKDF2 派生密钥后加密，返回带 keyId 的信封。
     */
    public static String encrypt(String plainText, String passphrase, String keyId, String salt) {
        if (plainText == null || plainText.isEmpty()) {
            return plainText;
        }
        byte[] keyBytes = deriveKey(passphrase, salt);
        byte[] iv = generateIV();
        try {
            Cipher cipher = Cipher.getInstance(TRANSFORMATION);
            cipher.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(keyBytes, ALGORITHM),
                    new GCMParameterSpec(GCM_TAG_LENGTH, iv));
            byte[] encrypted = cipher.doFinal(plainText.getBytes(StandardCharsets.UTF_8));
            byte[] combined = new byte[iv.length + encrypted.length];
            System.arraycopy(iv, 0, combined, 0, iv.length);
            System.arraycopy(encrypted, 0, combined, iv.length, encrypted.length);
            return ENVELOPE_PREFIX + requireKeyId(keyId) + ":"
                    + Base64.getEncoder().encodeToString(combined);
        } catch (Exception e) {
            throw new IllegalStateException("加密失败", e);
        }
    }

    /**
     * 解密信封密文；keyId 对应的口令由调用方根据当前/历史密钥表选择。
     */
    public static String decryptEnvelope(String envelope, String passphrase, String salt) {
        if (!isEnvelope(envelope)) {
            throw new IllegalArgumentException("不是受支持的密文格式");
        }
        String body = envelope.substring(ENVELOPE_PREFIX.length());
        int split = body.indexOf(':');
        if (split <= 0) {
            throw new IllegalArgumentException("密文信封缺少 keyId");
        }
        String payload = body.substring(split + 1);
        byte[] keyBytes = deriveKey(passphrase, salt);
        try {
            byte[] combined = Base64.getDecoder().decode(payload);
            if (combined.length < GCM_IV_LENGTH + 1) {
                throw new IllegalArgumentException("密文格式无效");
            }
            byte[] iv = new byte[GCM_IV_LENGTH];
            byte[] encrypted = new byte[combined.length - GCM_IV_LENGTH];
            System.arraycopy(combined, 0, iv, 0, GCM_IV_LENGTH);
            System.arraycopy(combined, GCM_IV_LENGTH, encrypted, 0, encrypted.length);
            Cipher cipher = Cipher.getInstance(TRANSFORMATION);
            cipher.init(Cipher.DECRYPT_MODE, new SecretKeySpec(keyBytes, ALGORITHM),
                    new GCMParameterSpec(GCM_TAG_LENGTH, iv));
            return new String(cipher.doFinal(encrypted), StandardCharsets.UTF_8);
        } catch (Exception e) {
            throw new IllegalStateException("解密失败", e);
        }
    }

    /**
     * 读取旧版密文：口令原始字节截断/补零后直接作为 AES 密钥。
     * 仅用于兼容历史数据，新写入不再使用。
     */
    public static String decryptLegacy(String cipherText, String secretKey) {
        if (cipherText == null || cipherText.isEmpty()) {
            return cipherText;
        }
        try {
            byte[] keyBytes = legacyKey(secretKey);
            byte[] combined = Base64.getDecoder().decode(cipherText);
            if (combined.length < GCM_IV_LENGTH) {
                throw new IllegalArgumentException("密文格式无效");
            }
            byte[] iv = new byte[GCM_IV_LENGTH];
            byte[] encrypted = new byte[combined.length - GCM_IV_LENGTH];
            System.arraycopy(combined, 0, iv, 0, GCM_IV_LENGTH);
            System.arraycopy(combined, GCM_IV_LENGTH, encrypted, 0, encrypted.length);
            Cipher cipher = Cipher.getInstance(TRANSFORMATION);
            cipher.init(Cipher.DECRYPT_MODE, new SecretKeySpec(keyBytes, ALGORITHM),
                    new GCMParameterSpec(GCM_TAG_LENGTH, iv));
            return new String(cipher.doFinal(encrypted), StandardCharsets.UTF_8);
        } catch (Exception e) {
            throw new IllegalStateException("解密失败", e);
        }
    }

    public static boolean isEnvelope(String text) {
        return text != null && text.startsWith(ENVELOPE_PREFIX);
    }

    /**
     * 提取 envelope 中的 keyId；不是 envelope 时返回 null。
     */
    public static String keyIdOf(String envelope) {
        if (!isEnvelope(envelope)) {
            return null;
        }
        String body = envelope.substring(ENVELOPE_PREFIX.length());
        int split = body.indexOf(':');
        return split <= 0 ? null : body.substring(0, split);
    }

    /**
     * 判断文本是否“看起来像”旧版密文：Base64 字符集，且长度至少容纳 IV + GCM tag。
     * 用于区分历史密文与从未加密过的明文（例如后续才纳入加密的字段）。
     */
    public static boolean looksLikeLegacyCipherText(String text) {
        if (text == null || text.length() < 28) {
            return false;
        }
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            boolean ok = (c >= 'A' && c <= 'Z') || (c >= 'a' && c <= 'z')
                    || (c >= '0' && c <= '9') || c == '+' || c == '/' || c == '=';
            if (!ok) {
                return false;
            }
        }
        return true;
    }

    /**
     * 生成随机密钥（Base64），用于配置 rule.encryption.secret-key。
     */
    public static String generateKey(int keySize) {
        if (keySize != 16 && keySize != 24 && keySize != 32) {
            throw new IllegalArgumentException("密钥长度必须为16、24或32字节");
        }
        byte[] key = new byte[keySize];
        new SecureRandom().nextBytes(key);
        return Base64.getEncoder().encodeToString(key);
    }

    private static byte[] deriveKey(String passphrase, String salt) {
        if (passphrase == null || passphrase.isBlank()) {
            throw new IllegalStateException("加密口令不能为空");
        }
        String effectiveSalt = salt == null || salt.isBlank() ? "xj-rule-default-salt-v1" : salt;
        String cacheKey = passphrase + '\0' + effectiveSalt;
        return DERIVED_KEYS.computeIfAbsent(cacheKey, k -> {
            try {
                PBEKeySpec spec = new PBEKeySpec(passphrase.toCharArray(),
                        effectiveSalt.getBytes(StandardCharsets.UTF_8), PBKDF2_ITERATIONS, KEY_BITS);
                return SecretKeyFactory.getInstance(KDF_ALGORITHM).generateSecret(spec).getEncoded();
            } catch (Exception e) {
                throw new IllegalStateException("密钥派生失败", e);
            }
        });
    }

    private static String requireKeyId(String keyId) {
        if (keyId == null || !KEY_ID_PATTERN.matcher(keyId).matches()) {
            throw new IllegalArgumentException("非法的密钥版本标识");
        }
        return keyId;
    }

    private static byte[] generateIV() {
        byte[] iv = new byte[GCM_IV_LENGTH];
        new SecureRandom().nextBytes(iv);
        return iv;
    }

    /**
     * 旧版密钥处理：保持与历史实现完全一致，避免升级后无法读取已有数据。
     */
    private static byte[] legacyKey(String secretKey) {
        if (secretKey == null || secretKey.isEmpty()) {
            throw new IllegalArgumentException("密钥不能为空");
        }
        byte[] keyBytes = secretKey.getBytes(StandardCharsets.UTF_8);
        int keyLength = keyBytes.length;
        if (keyLength == 16 || keyLength == 24 || keyLength == 32) {
            return keyBytes;
        }
        if (keyLength < 16) {
            byte[] paddedKey = new byte[16];
            System.arraycopy(keyBytes, 0, paddedKey, 0, keyLength);
            return paddedKey;
        }
        if (keyLength < 24) {
            byte[] paddedKey = new byte[24];
            System.arraycopy(keyBytes, 0, paddedKey, 0, keyLength);
            return paddedKey;
        }
        byte[] truncatedKey = new byte[32];
        System.arraycopy(keyBytes, 0, truncatedKey, 0, Math.min(keyLength, 32));
        return truncatedKey;
    }

    /**
     * 常量时间比较两个字节数组。
     */
    public static boolean constantTimeEquals(byte[] left, byte[] right) {
        return MessageDigest.isEqual(left, right);
    }
}
