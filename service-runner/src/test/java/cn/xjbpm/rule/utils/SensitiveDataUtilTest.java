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

import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 凭据详情脱敏：所有凭据类型的密钥字段都不得以明文返回
 */
class SensitiveDataUtilTest {

    private static final String MASK = "******";

    /**
     * 前端 credentials_settings.ts 中 secret:true 的字段合集
     */
    private static final Set<String> SECRET_FIELDS = Set.of(
            "password", "passphrase", "privateKey", "secret", "token",
            "apiKey", "accessKey", "secretKey", "appSecret", "clientSecret",
            "apiV3Key", "value", "key"
    );

    @Test
    void masksEverySecretFieldUsedByCredentialTypes() {
        Map<String, Object> authData = new LinkedHashMap<>();
        authData.put("password", "p@ssw0rd-123");
        authData.put("passphrase", "phrase-123");
        authData.put("privateKey", "-----BEGIN PRIVATE KEY-----\nabc\n-----END PRIVATE KEY-----");
        authData.put("secret", "wecom-secret");
        authData.put("token", "bearer-token");
        authData.put("apiKey", "bd-api-key-123456");
        authData.put("accessKey", "rocketmq-access-key");
        authData.put("secretKey", "baidu-or-crypto-secret-key");
        authData.put("appSecret", "feishu-app-secret");
        authData.put("clientSecret", "dingtalk-client-secret");
        authData.put("apiV3Key", "wxpay-v3-key");
        authData.put("value", "header-value");
        authData.put("key", "X-Api-Key");

        Map<String, Object> masked = SensitiveDataUtil.maskSensitiveData(authData);

        assertThat(masked).containsOnlyKeys(SECRET_FIELDS);
        assertThat(masked.values()).allMatch(MASK::equals);
    }

    @Test
    void matchesSecretFieldNamesCaseAndSeparatorInsensitive() {
        Map<String, Object> authData = Map.of(
                "API_KEY", "v1",
                "secret-key", "v2",
                "client_secret", "v3",
                "ACCESS-TOKEN", "v4",
                "EncodingAESKey", "v5"
        );

        assertThat(SensitiveDataUtil.maskSensitiveData(authData).values()).allMatch(MASK::equals);
    }

    @Test
    void keepsNonSecretFieldsReadable() {
        Map<String, Object> authData = Map.of(
                "appId", "app-1",
                "clientId", "client-1",
                "botId", "bot-1",
                "merchantId", "1900000000",
                "publicKey", "-----BEGIN PUBLIC KEY-----",
                "url", "jdbc:mysql://127.0.0.1:3306/demo",
                "port", 3306
        );

        assertThat(SensitiveDataUtil.maskSensitiveData(authData)).isEqualTo(authData);
    }

    @Test
    void maskRevealsNoPlaintextFragment() {
        Object masked = SensitiveDataUtil.maskSensitiveData(Map.of("secretKey", "abcdefghijklmnop")).get("secretKey");
        assertThat(masked).isEqualTo(MASK);
    }

    @Test
    void mergeKeepsOldSecretWhenMaskedComesBack() {
        Map<String, Object> oldData = Map.of("apiKey", "real-key", "secretKey", "real-secret", "appId", "app-1");
        Map<String, Object> newData = Map.of("apiKey", MASK, "secretKey", MASK, "appId", "app-2");

        Map<String, Object> merged = SensitiveDataUtil.mergeAuthData(oldData, newData);

        assertThat(merged.get("apiKey")).isEqualTo("real-key");
        assertThat(merged.get("secretKey")).isEqualTo("real-secret");
        assertThat(merged.get("appId")).isEqualTo("app-2");
    }

    @Test
    void mergeAcceptsNewOrClearedSecret() {
        Map<String, Object> oldData = Map.of("appSecret", "old-secret", "token", "old-token");

        Map<String, Object> replaced = SensitiveDataUtil.mergeAuthData(oldData,
                Map.of("appSecret", "new-secret", "token", MASK));
        assertThat(replaced.get("appSecret")).isEqualTo("new-secret");
        assertThat(replaced.get("token")).isEqualTo("old-token");

        Map<String, Object> cleared = SensitiveDataUtil.mergeAuthData(oldData,
                Map.of("appSecret", "", "token", MASK));
        assertThat((String) cleared.get("appSecret")).isEmpty();
    }
}
