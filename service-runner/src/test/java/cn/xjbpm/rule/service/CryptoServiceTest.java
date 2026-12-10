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

import cn.xjbpm.rule.properties.EncryptionProperties;
import cn.xjbpm.rule.utils.AESCryptoUtil;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Map;

import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * CryptoServiceTest服务
 *
 * @author 黄川 huchuc@vip.qq.com
 */
class CryptoServiceTest {

    private static final String KEY = "unit-test-secret-key-for-pbkdf2";

    @Test
    void encryptProducesEnvelopeAndRoundTrips() {
        CryptoService service = new CryptoService(props(KEY, "v1", Map.of()));

        String cipher = service.encrypt("hello-秘密");

        assertThat(cipher).startsWith("enc:v2:v1:");
        assertThat(service.decrypt(cipher)).isEqualTo("hello-秘密");
    }

    @Test
    void rotatedKeyDecryptsOldEnvelopeAndEncryptsWithCurrent() {
        CryptoService oldService = new CryptoService(props("old-key", "v1", Map.of()));
        String oldCipher = oldService.encrypt("legacy-value");

        Map<String, String> previous = new LinkedHashMap<>();
        previous.put("v1", "old-key");
        CryptoService newService = new CryptoService(props("new-key", "v2", previous));

        assertThat(newService.decrypt(oldCipher)).isEqualTo("legacy-value");
        String newCipher = newService.encrypt("new-value");
        assertThat(newCipher).startsWith("enc:v2:v2:");
        assertThat(newService.decrypt(newCipher)).isEqualTo("new-value");
    }

    @Test
    void unknownKeyIdFailsClosed() {
        CryptoService service = new CryptoService(props("new-key", "v2", Map.of()));
        String envelope = AESCryptoUtil.encrypt("value", "some-key", "v9", "salt");
        assertThatThrownBy(() -> service.decrypt(envelope))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("未知的加密密钥版本");
    }

    @Test
    void missingSecretKeyFailsInsteadOfStoringPlaintext() {
        CryptoService service = new CryptoService(props("", "v1", Map.of()));
        assertThatThrownBy(() -> service.encrypt("secret"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("secret-key");
    }

    @Test
    void legacyCipherTextStillDecrypts() throws Exception {
        String legacy = legacyEncrypt("old-plain", KEY);
        CryptoService service = new CryptoService(props(KEY, "v1", Map.of()));
        assertThat(service.decrypt(legacy)).isEqualTo("old-plain");
    }

    @Test
    void plaintextLegacyValuePassesThroughForMigration() {
        CryptoService service = new CryptoService(props(KEY, "v1", Map.of()));
        assertThat(service.decrypt("user:password")).isEqualTo("user:password");
        assertThat(service.decrypt("{\"username\":\"a\",\"password\":\"b\"}"))
                .isEqualTo("{\"username\":\"a\",\"password\":\"b\"}");
    }

    @Test
    void corruptedCipherTextDoesNotFallBackToCipherText() {
        CryptoService service = new CryptoService(props(KEY, "v1", Map.of()));
        String envelope = AESCryptoUtil.encrypt("value", "another-key", "v1", "xj-rule-default-salt-v1");
        assertThatThrownBy(() -> service.decrypt(envelope))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("解密失败");
    }

    @Test
    void disabledEncryptionKeepsOriginalValue() {
        EncryptionProperties properties = props(KEY, "v1", Map.of());
        properties.setEnabled(false);
        CryptoService service = new CryptoService(properties);
        assertThat(service.encrypt("plain")).isEqualTo("plain");
        assertThat(service.decrypt("plain")).isEqualTo("plain");
    }

    private EncryptionProperties props(String secret, String keyId, Map<String, String> previous) {
        EncryptionProperties properties = new EncryptionProperties();
        properties.setSecretKey(secret);
        properties.setKeyId(keyId);
        properties.setSalt("test-salt");
        properties.setPreviousKeys(previous);
        return properties;
    }

    /**
     * 按升级前的算法生成历史密文：口令原始字节截断/补零后直接作为 AES-256 密钥
     */
    private String legacyEncrypt(String plainText, String secretKey) throws Exception {
        byte[] key = new byte[32];
        byte[] raw = secretKey.getBytes(StandardCharsets.UTF_8);
        System.arraycopy(raw, 0, key, 0, Math.min(raw.length, 32));
        byte[] iv = new byte[12];
        new java.security.SecureRandom().nextBytes(iv);
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(key, "AES"), new GCMParameterSpec(128, iv));
        byte[] encrypted = cipher.doFinal(plainText.getBytes(StandardCharsets.UTF_8));
        byte[] combined = new byte[iv.length + encrypted.length];
        System.arraycopy(iv, 0, combined, 0, iv.length);
        System.arraycopy(encrypted, 0, combined, iv.length, encrypted.length);
        return Base64.getEncoder().encodeToString(combined);
    }
}
