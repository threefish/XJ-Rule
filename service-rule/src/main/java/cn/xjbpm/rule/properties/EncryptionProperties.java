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

package cn.xjbpm.rule.properties;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 加密配置属性。
 * <p>
 * 新数据使用 PBKDF2 从 {@link #secretKey} 派生密钥，并用 {@link #keyId} 标记版本；
 * 轮换时把旧口令放进 {@link #previousKeys}（keyId → 旧口令），新数据用当前口令写入，
 * 历史信封仍能按 keyId 解密。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
@Component
@ConfigurationProperties(prefix = "rule.encryption")
@Data
public class EncryptionProperties {

    /**
     * 当前加密口令（PBKDF2 的输入，不再是直接截断成 AES 密钥）
     * 可使用 AESCryptoUtil.generateKey(32) 生成
     */
    private String secretKey;

    /**
     * 当前口令对应的版本标识，写入密文信封；轮换时修改它并更新 previousKeys
     */
    private String keyId = "v1";

    /**
     * 历史口令：keyId → 口令。仅用于解密旧信封，不会被用于新写入
     */
    private Map<String, String> previousKeys = new LinkedHashMap<>();

    /**
     * PBKDF2 固定盐；同一部署内保持不变，轮换口令不需要改盐
     */
    private String salt = "xj-rule-default-salt-v1";

    /**
     * 是否启用加密（默认启用）
     */
    private boolean enabled = true;
}
