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

import cn.xjbpm.rule.common.utils.http.HttpCallResult;
import cn.xjbpm.rule.common.utils.http.HttpCallUtil;
import cn.xjbpm.rule.common.utils.http.TimeoutOptions;
import cn.xjbpm.rule.constant.HttpHeaders;
import cn.xjbpm.rule.utils.FileMimeTypes;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpMethod;
import org.springframework.stereotype.Component;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;

/**
 * 飞书自建应用 tenant_access_token 获取与缓存。
 * <p>
 * TAT 有效期 2 小时，而 X-Lark-MCP-TAT 需要随每个 MCP 请求携带，
 * 因此按 appId 缓存，并在过期前 5 分钟刷新。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
@Slf4j
@Component
public class LarkTenantTokenProvider {

    static final String TOKEN_URL = "https://open.feishu.cn/open-apis/auth/v3/tenant_access_token/internal";

    private static final long REFRESH_AHEAD_MILLIS = TimeUnit.MINUTES.toMillis(5);

    private final Map<String, CachedToken> cache = new ConcurrentHashMap<>();

    public String getToken(String appId, String appSecret) {
        CachedToken cached = cache.get(appId);
        if (cached != null && cached.usable(appSecret, System.currentTimeMillis())) {
            return cached.token;
        }
        synchronized (this) {
            long now = System.currentTimeMillis();
            cached = cache.get(appId);
            if (cached != null && cached.usable(appSecret, now)) {
                return cached.token;
            }
            CachedToken fetched = fetch(appId, appSecret, now);
            cache.put(appId, fetched);
            return fetched.token;
        }
    }

    private CachedToken fetch(String appId, String appSecret, long now) {
        HttpCallResult result;
        try {
            result = HttpCallUtil.execute(HttpMethod.POST, TOKEN_URL,
                    Map.of("app_id", appId, "app_secret", appSecret),
                    Map.of(HttpHeaders.CONTENT_TYPE, FileMimeTypes.JSON), null, TimeoutOptions.DEFAULT);
        } catch (Exception e) {
            throw new IllegalStateException("获取飞书 tenant_access_token 失败: " + e.getMessage(), e);
        }
        Map<?, ?> json = result.getJsonBody();
        if (json == null) {
            throw new IllegalStateException("获取飞书 tenant_access_token 失败: HTTP " + result.getStatusCode());
        }
        int code = json.get("code") instanceof Number number ? number.intValue() : -1;
        if (code != 0) {
            throw new IllegalStateException("获取飞书 tenant_access_token 失败: code=" + code + ", msg=" + json.get("msg"));
        }
        String token = String.valueOf(json.get("tenant_access_token"));
        int expire = json.get("expire") instanceof Number number ? number.intValue() : 7200;
        long refreshAt = now + TimeUnit.SECONDS.toMillis(expire) - REFRESH_AHEAD_MILLIS;
        log.info("飞书 tenant_access_token 获取成功，有效期 {}s", expire);
        return new CachedToken(appSecret, token, refreshAt);
    }

    private record CachedToken(String appSecret, String token, long refreshAt) {

        boolean usable(String currentAppSecret, long now) {
            return appSecret.equals(currentAppSecret) && refreshAt > now;
        }
    }
}
