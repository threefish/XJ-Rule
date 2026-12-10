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

package cn.xjbpm.rule.channel.dingtalk;

import cn.xjbpm.rule.common.utils.JsonUtils;
import cn.xjbpm.rule.common.utils.http.HttpCallResult;
import cn.xjbpm.rule.common.utils.http.HttpCallUtil;
import cn.xjbpm.rule.common.utils.http.TimeoutOptions;
import cn.xjbpm.rule.constant.HttpHeaders;
import cn.xjbpm.rule.utils.FileMimeTypes;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpMethod;
import org.springframework.stereotype.Component;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 钉钉入站媒体地址解析：downloadCode 换临时下载链接。
 * <p>
 * 钉钉回调不直接给可下载地址，只给一次性下载码；换链需要企业 accessToken。
 * 换链发生在真正下载前（工作线程），不占用回调线程；token 按应用缓存，
 * 提前五分钟刷新，避免临界过期。
 * <p>
 * 接口口径（2026-11 官方文档）：
 * accessToken POST https://api.dingtalk.com/v1.0/oauth2/accessToken（appKey/appSecret）；
 * 换链 POST https://api.dingtalk.com/v1.0/robot/messageFiles/download（downloadCode/robotCode）。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
@Slf4j
@Component
public class DingTalkMediaResolver {

    static final String ACCESS_TOKEN_URL = "https://api.dingtalk.com/v1.0/oauth2/accessToken";
    static final String DOWNLOAD_FILE_URL = "https://api.dingtalk.com/v1.0/robot/messageFiles/download";
    static final String HEADER_ACCESS_TOKEN = "x-acs-dingtalk-access-token";

    private static final long DEFAULT_EXPIRE_SECONDS = 7200L;
    private static final long REFRESH_AHEAD_MILLIS = 5 * 60_000L;

    private final Map<String, CachedToken> tokens = new ConcurrentHashMap<>();
    private final TokenClient tokenClient;
    private final DownloadClient downloadClient;

    @Autowired
    public DingTalkMediaResolver() {
        this(DingTalkMediaResolver::fetchToken, DingTalkMediaResolver::requestDownloadUrl);
    }

    DingTalkMediaResolver(TokenClient tokenClient, DownloadClient downloadClient) {
        this.tokenClient = tokenClient;
        this.downloadClient = downloadClient;
    }

    /**
     * @return 临时下载链接；凭据或响应不完整时抛出，由媒体服务计入本轮失败项
     */
    public String downloadUrl(String clientId, String clientSecret, String robotCode, String downloadCode) {
        if (blank(clientId) || blank(clientSecret)) {
            throw new IllegalStateException("钉钉应用凭据缺失，无法换取媒体下载地址");
        }
        if (blank(robotCode) || blank(downloadCode)) {
            throw new IllegalStateException("钉钉媒体下载码或机器人编码缺失");
        }
        String accessToken = accessToken(clientId, clientSecret);
        String url = downloadClient.request(accessToken, robotCode, downloadCode);
        if (blank(url)) {
            throw new IllegalStateException("钉钉未返回媒体下载地址");
        }
        log.info("钉钉媒体下载地址已换取: robotCode={}", robotCode);
        return url;
    }

    String accessToken(String clientId, String clientSecret) {
        String key = clientId + ":" + Integer.toHexString(clientSecret.hashCode());
        long now = System.currentTimeMillis();
        CachedToken cached = tokens.get(key);
        if (cached != null && cached.expiresAt() - now > REFRESH_AHEAD_MILLIS) {
            return cached.token();
        }
        CachedToken fetched = tokenClient.fetch(clientId, clientSecret);
        tokens.put(key, fetched);
        return fetched.token();
    }

    private static CachedToken fetchToken(String clientId, String clientSecret) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("appKey", clientId);
        body.put("appSecret", clientSecret);
        HttpCallResult result = HttpCallUtil.execute(HttpMethod.POST, ACCESS_TOKEN_URL,
                JsonUtils.obj2Json(body), Map.of(HttpHeaders.CONTENT_TYPE, FileMimeTypes.JSON), null,
                TimeoutOptions.DEFAULT);
        if (!result.is2xx()) {
            throw new IllegalStateException("钉钉 accessToken 获取失败: HTTP " + result.getStatusCode());
        }
        Map<?, ?> json = result.getJsonBody();
        String token = json == null ? null : text(json.get("accessToken"));
        if (blank(token)) {
            throw new IllegalStateException("钉钉 accessToken 响应缺少 accessToken");
        }
        long expireIn = longValue(json.get("expireIn"), DEFAULT_EXPIRE_SECONDS);
        return new CachedToken(token, System.currentTimeMillis() + Math.max(60, expireIn) * 1000L);
    }

    private static String requestDownloadUrl(String accessToken, String robotCode, String downloadCode) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("downloadCode", downloadCode);
        body.put("robotCode", robotCode);
        Map<String, String> headers = new LinkedHashMap<>();
        headers.put(HttpHeaders.CONTENT_TYPE, FileMimeTypes.JSON);
        headers.put(HEADER_ACCESS_TOKEN, accessToken);
        HttpCallResult result = HttpCallUtil.execute(HttpMethod.POST, DOWNLOAD_FILE_URL,
                JsonUtils.obj2Json(body), headers, null, TimeoutOptions.DEFAULT);
        if (!result.is2xx()) {
            Map<?, ?> json = result.getJsonBody();
            String code = json == null ? null : text(json.get("code"));
            String message = json == null ? null : text(json.get("message"));
            throw new IllegalStateException(downloadErrorMessage(result.getStatusCode(), code, message));
        }
        Map<?, ?> json = result.getJsonBody();
        String url = json == null ? null : text(json.get("downloadUrl"));
        if (blank(url)) {
            throw new IllegalStateException("钉钉媒体下载响应缺少 downloadUrl");
        }
        return url;
    }

    /**
     * 白名单拒绝时补上处理入口：这段原因会进入本轮提示词并转述给聊天用户，
     * 否则下次只能看到一句「下载失败」，运维无从下手。
     */
    static String downloadErrorMessage(int status, String code, String message) {
        StringBuilder sb = new StringBuilder("钉钉媒体下载地址获取失败: HTTP ").append(status);
        if (code != null) {
            sb.append(", code=").append(code);
        }
        if (message != null) {
            sb.append(", message=").append(message);
        }
        if (isIpWhitelistDenied(code, message)) {
            sb.append("。处理办法：在钉钉开放平台「应用开发 → 企业内部应用 → 你的应用 → 开发管理/安全设置 → "
                    + "服务器出口 IP（IP 白名单）」把错误信息中的 request ip 加入白名单；"
                    + "不需要白名单时也可以直接关闭，改完重发消息即可");
        }
        return sb.toString();
    }

    private static boolean isIpWhitelistDenied(String code, String message) {
        return (code != null && code.contains("IpNotInWhiteList"))
                || (message != null && message.contains("白名单"));
    }

    private static boolean blank(String value) {
        return value == null || value.isBlank();
    }

    private static String text(Object value) {
        return value == null ? null : String.valueOf(value);
    }

    private static long longValue(Object value, long fallback) {
        if (value instanceof Number number) {
            return number.longValue();
        }
        if (value == null) {
            return fallback;
        }
        try {
            return Long.parseLong(String.valueOf(value).trim());
        } catch (NumberFormatException e) {
            return fallback;
        }
    }

    /**
     * 换链缝隙：生产实现走钉钉 OpenAPI，测试注入假实现，不触碰真实网络。
     */
    @FunctionalInterface
    interface TokenClient {
        CachedToken fetch(String clientId, String clientSecret);
    }

    @FunctionalInterface
    interface DownloadClient {
        String request(String accessToken, String robotCode, String downloadCode);
    }

    record CachedToken(String token, long expiresAt) {
    }
}
