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

package cn.xjbpm.rule.channel.wecom;

import org.junit.jupiter.api.Test;

import javax.crypto.Cipher;
import javax.crypto.spec.IvParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Base64;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 入站媒体解密：企微按 32 字节倍数补 PKCS#7，jce 默认只认 16 字节块。
 * 这两条同时成立时，用自动去填充必然在末块报错——用例里的密文按平台方式构造，
 * 证明的正是「关闭自动填充 + 手动去填充」这一跳。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
class WeComMediaCryptoTest {

    private static final byte[] KEY = "0123456789abcdef0123456789abcdef".getBytes(StandardCharsets.UTF_8);

    @Test
    void decryptsPayloadPaddedToA32ByteMultiple() throws Exception {
        byte[] plain = "订单：128 单".getBytes(StandardCharsets.UTF_8);

        assertThat(WeComMediaCrypto.decrypt(encrypt(plain), base64(KEY))).isEqualTo(plain);
    }

    @Test
    void decryptsPayloadThatHappensToFillTheLastBlock() throws Exception {
        // 长度恰好是 32 的倍数时，平台仍会补满一整块；不去这 32 字节就会在文件尾留下垃圾
        byte[] plain = new byte[32];
        Arrays.fill(plain, (byte) 7);

        assertThat(WeComMediaCrypto.decrypt(encrypt(plain), base64(KEY))).isEqualTo(plain);
    }

    @Test
    void rejectsAKeyThatIsNot32Bytes() {
        assertThatThrownBy(() -> WeComMediaCrypto.decrypt(encrypt(new byte[]{1}), base64(new byte[16])))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("32");
    }

    @Test
    void rejectsAnEmptyPayload() {
        assertThatThrownBy(() -> WeComMediaCrypto.decrypt(new byte[0], base64(KEY)))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void rejectsCorruptedPadding() throws Exception {
        byte[] encrypted = encrypt("abc".getBytes(StandardCharsets.UTF_8));
        encrypted[encrypted.length - 1] = 0;

        assertThatThrownBy(() -> WeComMediaCrypto.decrypt(encrypted, base64(KEY)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("填充");
    }

    private static byte[] encrypt(byte[] plain) throws Exception {
        int pad = 32 - plain.length % 32;
        byte[] padded = Arrays.copyOf(plain, plain.length + pad);
        Arrays.fill(padded, plain.length, padded.length, (byte) pad);
        Cipher cipher = Cipher.getInstance("AES/CBC/NoPadding");
        cipher.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(KEY, "AES"),
                new IvParameterSpec(KEY, 0, 16));
        return cipher.doFinal(padded);
    }

    private static String base64(byte[] key) {
        return Base64.getEncoder().encodeToString(key);
    }
}
