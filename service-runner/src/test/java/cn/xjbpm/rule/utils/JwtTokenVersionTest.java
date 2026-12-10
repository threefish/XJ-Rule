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

import io.jsonwebtoken.Claims;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * JwtTokenVersionTest服务
 *
 * @author 黄川 huchuc@vip.qq.com
 */
class JwtTokenVersionTest {

    private static final String SECRET = "h2g24j#1asda2g2g24j#1asda2g24j#1asda";

    @Test
    void tokenVersionRoundTrips() {
        String token = JwtUtil.createAccessToken("alice", SECRET, 60_000, 3L);
        Claims claims = JwtUtil.parseToken(token, SECRET);
        assertThat(JwtUtil.tokenVersion(claims)).isEqualTo(3L);
        assertThat(claims.getId()).isNotBlank();
    }

    @Test
    void refreshTokenCarriesVersion() {
        String token = JwtUtil.createRefreshToken("alice", SECRET, 60_000, 7L);
        Claims claims = JwtUtil.parseToken(token, SECRET);
        assertThat(JwtUtil.isType(claims, JwtUtil.TOKEN_TYPE_REFRESH)).isTrue();
        assertThat(JwtUtil.tokenVersion(claims)).isEqualTo(7L);
    }
}
