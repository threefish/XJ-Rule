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
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Keys;

import javax.crypto.SecretKey;
import java.nio.charset.StandardCharsets;
import java.util.Date;
import java.util.UUID;

/**
 * JWT 工具类，负责签发和验证 Token
 *
 * @author 黄川 huchuc@vip.qq.com
 */
public class JwtUtil {

    public static final String TOKEN_TYPE_ACCESS = "access";

    public static final String TOKEN_TYPE_REFRESH = "refresh";

    public static final String CLAIM_TYPE = "type";

    public static final String CLAIM_USERNAME = "username";

    /**
     * 令牌版本：改密、重置密码、改角色、停用/删除后递增，旧令牌立即失效
     */
    public static final String CLAIM_VERSION = "ver";

    /**
     * 生成访问令牌
     */
    public static String createAccessToken(String username, String secret, long ttlMillis) {
        return createAccessToken(username, secret, ttlMillis, 0L);
    }

    public static String createAccessToken(String username, String secret, long ttlMillis, long tokenVersion) {
        return createToken(username, secret, ttlMillis, TOKEN_TYPE_ACCESS, tokenVersion);
    }

    /**
     * 生成刷新令牌
     */
    public static String createRefreshToken(String username, String secret, long ttlMillis) {
        return createRefreshToken(username, secret, ttlMillis, 0L);
    }

    public static String createRefreshToken(String username, String secret, long ttlMillis, long tokenVersion) {
        return createToken(username, secret, ttlMillis, TOKEN_TYPE_REFRESH, tokenVersion);
    }

    /**
     * 读取令牌版本；旧令牌没有该声明时按 0 处理
     */
    public static long tokenVersion(Claims claims) {
        Object value = claims.get(CLAIM_VERSION);
        if (value instanceof Number number) {
            return number.longValue();
        }
        if (value instanceof String text) {
            try {
                return Long.parseLong(text);
            } catch (NumberFormatException ignored) {
                return -1L;
            }
        }
        return 0L;
    }

    private static String createToken(String username, String secret, long ttlMillis, String type, long tokenVersion) {
        Date now = new Date();
        return Jwts.builder()
                .subject(username)
                .id(UUID.randomUUID().toString())
                .claim(CLAIM_USERNAME, username)
                .claim(CLAIM_TYPE, type)
                .claim(CLAIM_VERSION, tokenVersion)
                .issuedAt(now)
                .expiration(new Date(now.getTime() + ttlMillis))
                .signWith(getSigningKey(secret))
                .compact();
    }

    /**
     * 判断 Token 类型
     */
    public static boolean isType(Claims claims, String type) {
        return type.equals(claims.get(CLAIM_TYPE));
    }

    /**
     * 根据字符串密钥生成安全密钥对象
     */
    private static SecretKey getSigningKey(String secret) {
        byte[] keyBytes = secret.getBytes(StandardCharsets.UTF_8);
        return Keys.hmacShaKeyFor(keyBytes);
    }

    /**
     * 验证 Token 是否有效
     *
     * @param token  JWT 字符串
     * @param secret 签名密钥
     * @return true 为有效，false 为无效
     */
    public static boolean validateToken(String token, String secret) {
        try {
            parseToken(token, secret);
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    /**
     * 解析并校验 Token
     *
     * @param token  JWT 字符串
     * @param secret 签名密钥
     * @return 解析出的 Claims，如果无效则抛出异常
     */
    public static Claims parseToken(String token, String secret) {
        return Jwts.parser()
                .verifyWith(getSigningKey(secret))
                .build()
                .parseSignedClaims(token)
                .getPayload();
    }
}