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

import cn.xjbpm.rule.common.utils.LogMaskUtils;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 日志脱敏：凭据不得以明文进入日志
 */
class LogMaskUtilsTest {

    @Test
    void masksSensitiveHeaderValues() {
        String headers = LogMaskUtils.maskHeaders(Map.of(
                "Authorization", List.of("Bearer secret-token"),
                "Cookie", List.of("SESSION=abc"),
                "X-Api-Key", List.of("key-123"),
                "Content-Type", List.of("application/json")));

        assertThat(headers).doesNotContain("secret-token", "SESSION=abc", "key-123");
        assertThat(headers).contains("Content-Type=[application/json]");
    }

    @Test
    void masksCredentialsAndQueryTokensInUrl() {
        String url = LogMaskUtils.maskUrl("https://alice:p@ss@example.com/api?token=abc123&page=1&accessCode=XYZ");

        assertThat(url).doesNotContain("p@ss", "abc123", "XYZ");
        assertThat(url).contains("******@example.com", "page=1");
    }

    @Test
    void masksSecretsInText() {
        String text = LogMaskUtils.maskText(
                "Authorization: Bearer abc.def\n"
                        + "{\"password\":\"p@ss\",\"apiKey\":\"key-1\",\"note\":\"hello\"}");

        assertThat(text).doesNotContain("abc.def", "p@ss", "key-1");
        assertThat(text).contains("hello");
    }

    @Test
    void masksConnectionStringUserInfo() {
        String text = LogMaskUtils.maskText("jdbc:mysql://root:db-secret@127.0.0.1:3306/rule");

        assertThat(text).doesNotContain("db-secret");
        assertThat(text).contains("127.0.0.1:3306/rule");
    }

    @Test
    void abbreviatesAfterMasking() {
        String text = LogMaskUtils.maskAndAbbreviate("token=abcdefghijklmnop", 20);

        assertThat(text).contains("token=******").doesNotContain("abcdefghij");
    }
}
