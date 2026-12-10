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

import cn.xjbpm.rule.properties.AuthProperties;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * PasswordPolicyTest服务
 *
 * @author 黄川 huchuc@vip.qq.com
 */
class PasswordPolicyTest {

    private PasswordPolicy policy;

    @BeforeEach
    void setUp() {
        policy = new PasswordPolicy(new AuthProperties());
    }

    @Test
    void rejectsShortPassword() {
        assertThatThrownBy(() -> policy.validate("short123", "alice"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("至少");
    }

    @Test
    void rejectsUsernameAsPassword() {
        assertThatThrownBy(() -> policy.validate("AliceUser123", "AliceUser123"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("用户名");
    }

    @Test
    void rejectsCommonPassword() {
        assertThatThrownBy(() -> policy.validate("password1234", "alice"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("过于简单");
    }

    @Test
    void acceptsStrongPassword() {
        assertThatCode(() -> policy.validate("X9!vQ2#mL7@p", "alice")).doesNotThrowAnyException();
    }

    @Test
    void generateRandomProducesPolicyCompliantPassword() {
        for (int i = 0; i < 50; i++) {
            String password = policy.generateRandom();
            assertThat(password).hasSizeGreaterThanOrEqualTo(12);
            assertThatCode(() -> policy.validate(password, "alice")).doesNotThrowAnyException();
        }
    }

    @Test
    void generateRandomIsUnpredictable() {
        assertThat(policy.generateRandom()).isNotEqualTo(policy.generateRandom());
    }
}
