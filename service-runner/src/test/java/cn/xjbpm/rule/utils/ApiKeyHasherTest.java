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

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * ApiKeyHasherTest服务
 *
 * @author 黄川 huchuc@vip.qq.com
 */
class ApiKeyHasherTest {

    @Test
    void generatedKeyIsUrlSafeAndUnique() {
        String first = ApiKeyHasher.generate();
        String second = ApiKeyHasher.generate();
        assertThat(first).hasSize(43).matches("^[A-Za-z0-9_-]+$");
        assertThat(second).isNotEqualTo(first);
    }

    @Test
    void hashIsStableSha256Hex() {
        String hash = ApiKeyHasher.hash("abc");
        assertThat(hash).hasSize(64).matches("^[0-9a-f]{64}$");
        assertThat(ApiKeyHasher.hash("abc")).isEqualTo(hash);
        assertThat(ApiKeyHasher.hash("abd")).isNotEqualTo(hash);
    }

    @Test
    void matchesComparesPlainTextAgainstStoredHash() {
        String key = ApiKeyHasher.generate();
        String stored = ApiKeyHasher.hash(key);
        assertThat(ApiKeyHasher.matches(key, stored)).isTrue();
        assertThat(ApiKeyHasher.matches(key + "x", stored)).isFalse();
        assertThat(ApiKeyHasher.matches(null, stored)).isFalse();
    }

    @Test
    void detectsHasherOutput() {
        assertThat(ApiKeyHasher.isHashed(ApiKeyHasher.hash("k"))).isTrue();
        assertThat(ApiKeyHasher.isHashed("0123456789abcdef0123456789abcdef")).isFalse();
        assertThat(ApiKeyHasher.isHashed(null)).isFalse();
        assertThatThrownBy(() -> ApiKeyHasher.hash(null)).isInstanceOf(IllegalArgumentException.class);
    }
}
