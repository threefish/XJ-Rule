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

package cn.xjbpm.rule.channel.wechat;

import cn.xjbpm.rule.common.utils.JsonUtils;
import cn.xjbpm.rule.properties.WeChatProperties;
import cn.xjbpm.rule.security.EgressPolicy;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ThreadLocalRandom;

/**
 * 腾讯 iLink 机器人协议 HTTP 客户端。
 * <p>
 * 只负责传输与结果码解析：token 只出现在 Authorization 头里，不写日志、不进异常文案；
 * 上游返回的 message_id 等 uint64 统一按字符串读取，避免精度丢失。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
@Component
@RequiredArgsConstructor
@Slf4j
public class WeChatILinkApi {

    private static final String BOT_TYPE = "3";
    private static final String QR_IMAGE_STATUS_WAIT = "wait";

    private final WeChatProperties properties;
    private final EgressPolicy egressPolicy;
    private final HttpClient httpClient = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(10))
            .build();

    public record QrCode(String qrcode, String qrContent) {
    }

    public record QrStatus(String status, String botToken, String ilinkBotId, String ilinkUserId,
                           String baseUrl, String redirectHost) {
    }

    public record Updates(List<Map<String, Object>> messages, String cursor, Integer longPollTimeoutMs,
                          boolean timedOut, Integer ret, Integer errcode, String errmsg) {

        public boolean apiError() {
            return (ret != null && ret != 0) || (errcode != null && errcode != 0);
        }

        public boolean staleToken() {
            return (ret != null && ret == -14) || (errcode != null && errcode == -14);
        }
    }

    public record UploadUrl(String uploadFullUrl, String uploadParam) {
    }

    public record UploadedMedia(String encryptedQueryParam, String aesKey, long plaintextSize,
                                long ciphertextSize) {
    }

    /**
     * 校验并规范化接入地址：协议要求 https，且主机必须通过统一出站策略。
     */
    public String normalizeBaseUrl(String raw) {
        String url = raw == null || raw.isBlank() ? properties.getBaseUrl() : raw.trim();
        while (url.endsWith("/")) {
            url = url.substring(0, url.length() - 1);
        }
        URI uri;
        try {
            uri = URI.create(url);
        } catch (Exception e) {
            throw new IllegalArgumentException("微信接入地址格式不正确");
        }
        if (!"https".equalsIgnoreCase(uri.getScheme()) || uri.getHost() == null) {
            throw new IllegalArgumentException("微信接入地址必须使用 https");
        }
        egressPolicy.checkHost(uri.getHost());
        return url;
    }

    /**
     * 申请登录二维码。local_token_list 传入本连接已有令牌时，服务端可为同一机器人重新签发。
     */
    public QrCode fetchQrCode(String baseUrl, List<String> localTokens) throws IOException, InterruptedException {
        Map<String, Object> body = new HashMap<>();
        body.put("local_token_list", localTokens == null ? List.of() : localTokens);
        Map<String, Object> response = postJson(baseUrl + "/ilink/bot/get_bot_qrcode?bot_type=" + BOT_TYPE,
                null, body, properties.getRequestTimeoutSeconds());
        String qrcode = str(response.get("qrcode"));
        String content = str(response.get("qrcode_img_content"));
        if (qrcode == null || qrcode.isBlank() || content == null || content.isBlank()) {
            throw new WeChatApiException("二维码响应缺少 qrcode 或 qrcode_img_content");
        }
        return new QrCode(qrcode, content);
    }

    /**
     * 查询扫码状态。上游按 35s 长轮询挂起，这里按配置主动截断；
     * 超时与网络错误都按「等待」返回，避免把临时抖动放大成登录失败。
     */
    public QrStatus pollQrStatus(String baseUrl, String qrcode, String verifyCode) {
        StringBuilder endpoint = new StringBuilder("/ilink/bot/get_qrcode_status?qrcode=")
                .append(encode(qrcode));
        if (verifyCode != null && !verifyCode.isBlank()) {
            endpoint.append("&verify_code=").append(encode(verifyCode));
        }
        try {
            String raw = get(baseUrl + endpoint, properties.getQrStatusTimeoutSeconds());
            Map<String, Object> response = parseMap(raw);
            return new QrStatus(
                    str(response.get("status")),
                    str(response.get("bot_token")),
                    str(response.get("ilink_bot_id")),
                    str(response.get("ilink_user_id")),
                    str(response.get("baseurl")),
                    str(response.get("redirect_host")));
        } catch (HttpTimeoutException e) {
            return new QrStatus(QR_IMAGE_STATUS_WAIT, null, null, null, null, null);
        } catch (WeChatApiException e) {
            log.warn("微信扫码状态查询失败，按等待处理: {}", e.getMessage());
            return new QrStatus(QR_IMAGE_STATUS_WAIT, null, null, null, null, null);
        } catch (IOException e) {
            log.warn("微信扫码状态查询网络异常，按等待处理: {}", e.getMessage());
            return new QrStatus(QR_IMAGE_STATUS_WAIT, null, null, null, null, null);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return new QrStatus(QR_IMAGE_STATUS_WAIT, null, null, null, null, null);
        }
    }

    /**
     * 长轮询拉取消息。客户端超时属于正常控制流，返回 timedOut=true 让调用方直接续拉。
     */
    public Updates getUpdates(String baseUrl, String token, String cursor, int timeoutMs)
            throws IOException, InterruptedException {
        Map<String, Object> body = new HashMap<>();
        body.put("get_updates_buf", cursor == null ? "" : cursor);
        body.put("base_info", baseInfo());
        int requestTimeoutMs = Math.max(5_000, timeoutMs) + Math.max(1_000, properties.getPollReadBufferMs());
        String raw;
        try {
            raw = postRaw(baseUrl + "/ilink/bot/getupdates", token, body, Duration.ofMillis(requestTimeoutMs));
        } catch (HttpTimeoutException e) {
            return new Updates(List.of(), cursor == null ? "" : cursor, null, true, 0, null, null);
        }
        if (raw == null || raw.isBlank()) {
            throw new WeChatApiException("getupdates 返回空响应");
        }
        Map<String, Object> response = parseMap(raw);
        return new Updates(
                messages(response.get("msgs")),
                str(response.get("get_updates_buf")),
                intVal(response.get("longpolling_timeout_ms")),
                false,
                intVal(response.get("ret")),
                intVal(response.get("errcode")),
                str(response.get("errmsg")));
    }

    /**
     * 发送一条文本消息。返回体为空视为失败：无法确认送达时不能记成功。
     */
    public void sendText(String baseUrl, String token, String toUserId, String contextToken, String text)
            throws IOException, InterruptedException {
        Map<String, Object> item = new HashMap<>();
        item.put("type", 1);
        item.put("text_item", Map.of("text", text));
        sendItem(baseUrl, token, toUserId, contextToken, item);
    }

    public void sendMedia(String baseUrl, String token, String toUserId, String contextToken,
                          boolean image, String fileName, UploadedMedia uploaded)
            throws IOException, InterruptedException {
        Map<String, Object> media = new HashMap<>();
        media.put("encrypt_query_param", uploaded.encryptedQueryParam());
        media.put("aes_key", uploaded.aesKey());
        media.put("encrypt_type", 1);
        Map<String, Object> content = new HashMap<>();
        content.put("media", media);
        Map<String, Object> item = new HashMap<>();
        if (image) {
            item.put("type", 2);
            content.put("mid_size", uploaded.ciphertextSize());
            item.put("image_item", content);
        } else {
            item.put("type", 4);
            content.put("file_name", fileName);
            content.put("len", String.valueOf(uploaded.plaintextSize()));
            item.put("file_item", content);
        }
        sendItem(baseUrl, token, toUserId, contextToken, item);
    }

    private void sendItem(String baseUrl, String token, String toUserId, String contextToken,
                          Map<String, Object> item) throws IOException, InterruptedException {
        Map<String, Object> msg = new HashMap<>();
        msg.put("from_user_id", "");
        msg.put("to_user_id", toUserId);
        msg.put("client_id", "rule-engine-" + java.util.UUID.randomUUID());
        msg.put("message_type", 2);
        msg.put("message_state", 2);
        msg.put("item_list", List.of(item));
        if (contextToken != null && !contextToken.isBlank()) {
            msg.put("context_token", contextToken);
        }
        Map<String, Object> body = new HashMap<>();
        body.put("msg", msg);
        body.put("base_info", baseInfo());
        Map<String, Object> response = postJson(baseUrl + "/ilink/bot/sendmessage", token, body,
                properties.getRequestTimeoutSeconds());
        int ret = intVal(response.get("ret")) == null ? 0 : intVal(response.get("ret"));
        Integer errcode = intVal(response.get("errcode"));
        if (ret != 0 || (errcode != null && errcode != 0)) {
            throw new WeChatApiException("sendmessage 失败: ret=" + ret + " errcode=" + errcode,
                    ret, errcode, str(response.get("errmsg")));
        }
    }

    public UploadUrl getUploadUrl(String baseUrl, String token, String filekey, int mediaType,
                                  String toUserId, long rawSize, String rawFileMd5, long fileSize,
                                  String aesKeyHex) throws IOException, InterruptedException {
        Map<String, Object> body = new HashMap<>();
        body.put("filekey", filekey);
        body.put("media_type", mediaType);
        body.put("to_user_id", toUserId);
        body.put("rawsize", rawSize);
        body.put("rawfilemd5", rawFileMd5);
        body.put("filesize", fileSize);
        body.put("no_need_thumb", true);
        body.put("aeskey", aesKeyHex);
        body.put("base_info", baseInfo());
        Map<String, Object> response = postJson(baseUrl + "/ilink/bot/getuploadurl", token, body,
                properties.getMediaRequestTimeoutSeconds());
        int ret = intVal(response.get("ret")) == null ? 0 : intVal(response.get("ret"));
        Integer errcode = intVal(response.get("errcode"));
        if (ret != 0 || (errcode != null && errcode != 0)) {
            throw new WeChatApiException("getuploadurl 失败: ret=" + ret + " errcode=" + errcode,
                    ret, errcode, str(response.get("errmsg")));
        }
        UploadUrl upload = new UploadUrl(str(response.get("upload_full_url")), str(response.get("upload_param")));
        if ((upload.uploadFullUrl() == null || upload.uploadFullUrl().isBlank())
                && (upload.uploadParam() == null || upload.uploadParam().isBlank())) {
            throw new WeChatApiException("getuploadurl 未返回上传地址");
        }
        return upload;
    }

    /**
     * 上传密文并换取下载凭据。4xx 立即失败，其余失败最多尝试三次。
     */
    public String uploadToCdn(UploadUrl upload, String cdnBaseUrl, String filekey,
                             byte[] aesKey, byte[] plaintext) throws IOException, InterruptedException {
        String url;
        if (upload.uploadFullUrl() != null && !upload.uploadFullUrl().isBlank()) {
            url = upload.uploadFullUrl().strip();
        } else {
            String base = cdnBaseUrl == null || cdnBaseUrl.isBlank() ? properties.getCdnBaseUrl() : cdnBaseUrl.strip();
            url = base.replaceAll("/+$", "") + "/upload?encrypted_query_param="
                    + encode(upload.uploadParam()) + "&filekey=" + encode(filekey);
        }
        validateCdnUrl(url);
        byte[] ciphertext = WeChatMediaCrypto.encrypt(plaintext, aesKey);
        IOException last = null;
        for (int attempt = 1; attempt <= 3; attempt++) {
            try {
                HttpRequest request = HttpRequest.newBuilder(URI.create(url))
                        .timeout(Duration.ofSeconds(Math.max(1, properties.getMediaRequestTimeoutSeconds())))
                        .header("Content-Type", "application/octet-stream")
                        .POST(HttpRequest.BodyPublishers.ofByteArray(ciphertext))
                        .build();
                HttpResponse<byte[]> response = httpClient.send(request, HttpResponse.BodyHandlers.ofByteArray());
                if (response.statusCode() >= 400 && response.statusCode() < 500) {
                    throw new WeChatApiException("微信 CDN 上传被拒绝: HTTP " + response.statusCode());
                }
                if (response.statusCode() != 200) {
                    throw new IOException("微信 CDN 上传失败: HTTP " + response.statusCode());
                }
                String encryptedParam = response.headers().firstValue("x-encrypted-param").orElse(null);
                if (encryptedParam == null || encryptedParam.isBlank()) {
                    throw new IOException("微信 CDN 上传响应缺少 x-encrypted-param");
                }
                return encryptedParam;
            } catch (IOException e) {
                last = e;
                if (attempt < 3 && !Thread.currentThread().isInterrupted()) {
                    continue;
                }
            }
        }
        throw last == null ? new IOException("微信 CDN 上传失败") : last;
    }

    private void validateCdnUrl(String url) {
        try {
            URI uri = URI.create(url);
            if (!"https".equalsIgnoreCase(uri.getScheme()) || uri.getHost() == null) {
                throw new IllegalArgumentException("微信 CDN 地址必须使用 https");
            }
            egressPolicy.check(url);
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("微信 CDN 地址不合法或未通过出站策略", e);
        }
    }

    private Map<String, Object> postJson(String url, String token, Map<String, Object> body, int timeoutSeconds)
            throws IOException, InterruptedException {
        String raw = postRaw(url, token, body, Duration.ofSeconds(Math.max(1, timeoutSeconds)));
        if (raw == null || raw.isBlank()) {
            throw new WeChatApiException("微信接口返回空响应");
        }
        return parseMap(raw);
    }

    private String postRaw(String url, String token, Map<String, Object> body, Duration timeout)
            throws IOException, InterruptedException {
        HttpRequest.Builder builder = newBuilder(url, token, true)
                .timeout(timeout)
                .POST(HttpRequest.BodyPublishers.ofString(JsonUtils.obj2Json(body), StandardCharsets.UTF_8));
        return send(builder.build());
    }

    private String get(String url, int timeoutSeconds) throws IOException, InterruptedException {
        HttpRequest request = newBuilder(url, null, false)
                .timeout(Duration.ofSeconds(Math.max(1, timeoutSeconds)))
                .GET()
                .build();
        return send(request);
    }

    private String send(HttpRequest request) throws IOException, InterruptedException {
        HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        if (response.statusCode() < 200 || response.statusCode() >= 300) {
            throw new WeChatApiException("微信接口返回 HTTP " + response.statusCode());
        }
        return response.body();
    }

    private HttpRequest.Builder newBuilder(String url, String token, boolean withBotHeaders) {
        HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create(url))
                .header("iLink-App-Id", properties.getIlinkAppId())
                .header("iLink-App-ClientVersion", String.valueOf(clientVersion()));
        if (withBotHeaders) {
            builder.header("Content-Type", "application/json")
                    .header("AuthorizationType", "ilink_bot_token")
                    .header("X-WECHAT-UIN", randomWechatUin());
            if (token != null && !token.isBlank()) {
                builder.header("Authorization", "Bearer " + token);
            }
        }
        return builder;
    }

    private Map<String, Object> baseInfo() {
        Map<String, Object> info = new HashMap<>();
        info.put("channel_version", properties.getChannelVersion());
        info.put("bot_agent", properties.getBotAgent());
        return info;
    }

    /**
     * 版本号编码为 0x00MMNNPP，供 iLink-App-ClientVersion 使用。
     */
    private int clientVersion() {
        String version = properties.getChannelVersion() == null ? "0.0.0" : properties.getChannelVersion();
        String[] parts = version.split("[.-]");
        int major = part(parts, 0);
        int minor = part(parts, 1);
        int patch = part(parts, 2);
        return ((major & 0xff) << 16) | ((minor & 0xff) << 8) | (patch & 0xff);
    }

    private int part(String[] parts, int index) {
        if (index >= parts.length) {
            return 0;
        }
        String digits = parts[index].replaceAll("\\D.*$", "");
        if (digits.isEmpty()) {
            return 0;
        }
        try {
            return Math.min(255, Integer.parseInt(digits));
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    private String randomWechatUin() {
        long value = ThreadLocalRandom.current().nextLong(0, 1L << 32);
        return Base64.getEncoder().encodeToString(String.valueOf(value).getBytes(StandardCharsets.UTF_8));
    }

    private String encode(String value) {
        return URLEncoder.encode(value == null ? "" : value, StandardCharsets.UTF_8);
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> parseMap(String raw) {
        Map<String, Object> map;
        try {
            map = JsonUtils.json2Obj(raw, Map.class);
        } catch (RuntimeException e) {
            // Jackson 的解析异常可能携带原始响应片段，不能作为 cause 进入日志
            throw new WeChatApiException("微信接口响应无法解析");
        }
        if (map == null) {
            throw new WeChatApiException("微信接口响应无法解析");
        }
        return map;
    }

    @SuppressWarnings("unchecked")
    private List<Map<String, Object>> messages(Object raw) {
        if (!(raw instanceof List<?> list)) {
            return List.of();
        }
        List<Map<String, Object>> messages = new ArrayList<>(list.size());
        for (Object item : list) {
            if (item instanceof Map<?, ?> map) {
                messages.add((Map<String, Object>) map);
            }
        }
        return messages;
    }

    private Integer intVal(Object value) {
        if (value == null) {
            return null;
        }
        if (value instanceof Number number) {
            return number.intValue();
        }
        try {
            return Integer.parseInt(String.valueOf(value).trim());
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private String str(Object value) {
        return value == null ? null : String.valueOf(value);
    }
}