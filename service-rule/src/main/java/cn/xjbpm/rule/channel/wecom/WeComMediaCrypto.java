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

import javax.crypto.Cipher;
import javax.crypto.spec.IvParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.security.GeneralSecurityException;
import java.util.Base64;

/**
 * 入站媒体解密：下载地址返回的是密文，密钥随消息体（image.aeskey / file.aeskey）下发。
 * <p>
 * 密钥是 Base64 的 32 字节 AES 密钥，IV 取其前 16 字节。易错点是填充：
 * 企微按 <b>32 字节</b>倍数做 PKCS#7，而 jce 的默认自动去填充只认 16 字节块，
 * 直接交给 Cipher 去填充会在末块报 bad padding，所以这里关闭自动填充并手动去除。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
public final class WeComMediaCrypto {

    private static final String TRANSFORMATION = "AES/CBC/NoPadding";
    private static final int KEY_BYTES = 32;
    private static final int IV_BYTES = 16;
    private static final int PAD_BLOCK_BYTES = 32;

    private WeComMediaCrypto() {
    }

    /**
     * 解密下载到的媒体字节。
     *
     * @param encrypted     加密内容
     * @param aesKeyBase64  消息体下发的 aeskey
     * @return 明文字节
     * @throws IllegalArgumentException 密钥或填充不合法
     * @throws IllegalStateException    解密运算失败
     */
    public static byte[] decrypt(byte[] encrypted, String aesKeyBase64) {
        if (encrypted == null || encrypted.length == 0) {
            throw new IllegalArgumentException("媒体密文为空");
        }
        if (encrypted.length % IV_BYTES != 0) {
            throw new IllegalArgumentException("媒体密文长度不是 AES 块的整数倍: " + encrypted.length);
        }
        byte[] key = decodeKey(aesKeyBase64);
        try {
            Cipher cipher = Cipher.getInstance(TRANSFORMATION);
            cipher.init(Cipher.DECRYPT_MODE, new SecretKeySpec(key, "AES"),
                    new IvParameterSpec(key, 0, IV_BYTES));
            return unpad(cipher.doFinal(encrypted));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("媒体解密失败: " + e.getMessage(), e);
        }
    }

    /**
     * 下发的是不带 PEM 头的裸 Base64，补位符可能被省略，两种都接受。
     */
    private static byte[] decodeKey(String aesKeyBase64) {
        if (aesKeyBase64 == null || aesKeyBase64.isBlank()) {
            throw new IllegalArgumentException("缺少媒体解密密钥 aeskey");
        }
        byte[] key;
        try {
            key = Base64.getDecoder().decode(aesKeyBase64.strip());
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("媒体解密密钥不是合法的 Base64", e);
        }
        if (key.length != KEY_BYTES) {
            throw new IllegalArgumentException("媒体解密密钥长度应为 " + KEY_BYTES + " 字节，实际 " + key.length);
        }
        return key;
    }

    private static byte[] unpad(byte[] padded) {
        if (padded.length == 0) {
            throw new IllegalArgumentException("解密结果为空");
        }
        int pad = padded[padded.length - 1] & 0xFF;
        if (pad < 1 || pad > PAD_BLOCK_BYTES || pad > padded.length) {
            throw new IllegalArgumentException("非法的 PKCS#7 填充长度: " + pad);
        }
        for (int i = padded.length - pad; i < padded.length; i++) {
            if ((padded[i] & 0xFF) != pad) {
                throw new IllegalArgumentException("PKCS#7 填充字节不一致");
            }
        }
        byte[] plain = new byte[padded.length - pad];
        System.arraycopy(padded, 0, plain, 0, plain.length);
        return plain;
    }
}
