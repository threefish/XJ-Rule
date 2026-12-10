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
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

/**
 * 敏感字段加解密。
 * <p>
 * 配置了加密但缺少口令时直接失败，不再静默写入明文；解密失败也不会把密文当明文返回。
 * 从未加密过的历史明文（例如后来才纳入加密的字段）会原样读出，并在下一次保存时自动加密。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
@Component
public class CryptoService {

    private final EncryptionProperties props;

    public CryptoService(EncryptionProperties props) {
        this.props = props;
    }

    public boolean isEnabled() {
        return props.isEnabled();
    }

    public String encrypt(String text) {
        if (!StringUtils.hasText(text) || !props.isEnabled()) {
            return text;
        }
        requireConfigured();
        return AESCryptoUtil.encrypt(text, props.getSecretKey(), props.getKeyId(), props.getSalt());
    }

    public String decrypt(String text) {
        if (!StringUtils.hasText(text) || !props.isEnabled()) {
            return text;
        }
        requireConfigured();
        if (AESCryptoUtil.isEnvelope(text)) {
            String keyId = AESCryptoUtil.keyIdOf(text);
            String secret = resolveSecret(keyId);
            try {
                return AESCryptoUtil.decryptEnvelope(text, secret, props.getSalt());
            } catch (RuntimeException e) {
                throw new IllegalStateException("敏感数据解密失败，请检查 rule.encryption 配置", e);
            }
        }
        if (AESCryptoUtil.looksLikeLegacyCipherText(text)) {
            try {
                return AESCryptoUtil.decryptLegacy(text, props.getSecretKey());
            } catch (RuntimeException e) {
                throw new IllegalStateException("历史密文解密失败，请确认 rule.encryption.secret-key 是否被更换", e);
            }
        }
        // 未加密的历史明文：原样返回，下一次保存时由 encrypt 写入信封
        return text;
    }

    /**
     * 判断给定值是否已经是受支持的密文（envlope 或旧版 Base64 密文）。
     * 供迁移任务/运维工具判断是否需要补加密。
     */
    public boolean isEncrypted(String text) {
        return AESCryptoUtil.isEnvelope(text)
                || (AESCryptoUtil.looksLikeLegacyCipherText(text) && canDecryptLegacy(text));
    }

    private boolean canDecryptLegacy(String text) {
        try {
            AESCryptoUtil.decryptLegacy(text, props.getSecretKey());
            return true;
        } catch (RuntimeException e) {
            return false;
        }
    }

    private String resolveSecret(String keyId) {
        if (keyId == null) {
            throw new IllegalStateException("密文缺少 keyId，无法选择解密密钥");
        }
        if (keyId.equals(props.getKeyId())) {
            return props.getSecretKey();
        }
        String previous = props.getPreviousKeys() == null ? null : props.getPreviousKeys().get(keyId);
        if (!StringUtils.hasText(previous)) {
            throw new IllegalStateException("未知的加密密钥版本: " + keyId);
        }
        return previous;
    }

    private void requireConfigured() {
        if (!StringUtils.hasText(props.getSecretKey())) {
            throw new IllegalStateException("已启用加密但未配置 rule.encryption.secret-key");
        }
    }
}
