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

import cn.xjbpm.rule.repository.enums.DbType;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * DbJdbcUrlsTest服务
 *
 * @author 黄川 huchuc@vip.qq.com
 */
class DbJdbcUrlsTest {

    @Test
    void rejectsUrlWithPasswordParameter() {
        assertThatThrownBy(() -> DbJdbcUrls.validateForSave(
                "jdbc:mysql://127.0.0.1:3306/db?password=secret", DbType.MYSQL))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("password");
    }

    @Test
    void rejectsExplicitUnsafeParameterRegardlessOfCase() {
        assertThatThrownBy(() -> DbJdbcUrls.validateForSave(
                "jdbc:mysql://127.0.0.1:3306/db?ALLOWMULTIQUERIES=true", DbType.MYSQL))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> DbJdbcUrls.validateForSave(
                "jdbc:mysql://127.0.0.1:3306/db?allowLoadLocalInfile=true", DbType.MYSQL))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void rejectsNonMysqlProtocol() {
        assertThatThrownBy(() -> DbJdbcUrls.validateForSave(
                "jdbc:postgresql://127.0.0.1:5432/db", DbType.MYSQL))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("jdbc:mysql://");
    }

    @Test
    void connectionUrlReplacesUnsafeParamsAndKeepsUserParams() {
        String url = DbJdbcUrls.forConnection(
                "jdbc:mysql://127.0.0.1:3306/db?useSSL=false&ALLOWMULTIQUERIES=true", DbType.MYSQL);

        assertThat(url).startsWith("jdbc:mysql://127.0.0.1:3306/db?");
        assertThat(url).contains("useSSL=false");
        assertThat(url).contains("allowMultiQueries=false");
        assertThat(url).contains("autoDeserialize=false");
        assertThat(url).contains("allowLoadLocalInfile=false");
        assertThat(url).contains("allowUrlInLocalInfile=false");
        assertThat(url).contains("useInformationSchema=true");
        assertThat(url.toLowerCase()).doesNotContain("allowmultiqueries=true");
    }

    @Test
    void targetHidesCredentialsAndPath() {
        assertThat(DbJdbcUrls.target(
                "jdbc:mysql://10.0.0.1:3307/rule?useSSL=false")).isEqualTo("10.0.0.1:3307/rule");
        assertThat(DbJdbcUrls.target("")).isEmpty();
    }
}
