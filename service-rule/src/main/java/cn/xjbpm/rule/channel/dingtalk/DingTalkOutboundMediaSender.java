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

import cn.xjbpm.rule.channel.ReplyHandle;
import cn.xjbpm.rule.common.utils.JsonUtils;
import cn.xjbpm.rule.common.utils.http.HttpCallResult;
import cn.xjbpm.rule.common.utils.http.HttpCallUtil;
import cn.xjbpm.rule.common.utils.http.TimeoutOptions;
import cn.xjbpm.rule.custom.CredentialsManager;
import cn.xjbpm.rule.engine.runtime.model.credentials.DingtalkCredential;
import cn.xjbpm.rule.repository.ConnectionRepository;
import cn.xjbpm.rule.repository.entity.ConnectionEntity;
import cn.xjbpm.rule.constant.HttpHeaders;
import cn.xjbpm.rule.utils.FileMimeTypes;
import com.dingtalk.api.DefaultDingTalkClient;
import com.dingtalk.api.DingTalkClient;
import com.dingtalk.api.request.OapiMediaUploadRequest;
import com.dingtalk.api.response.OapiMediaUploadResponse;
import com.taobao.api.ApiException;
import com.taobao.api.FileItem;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpMethod;
import org.springframework.stereotype.Component;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 钉钉产物发送：先把字节上传成 mediaId，再发原生图片/文件消息。
 * <p>
 * sessionWebhook 的 markdown 图片要求客户端能直接访问图片地址，内网部署做不到；
 * 改成钉钉托管后，服务不需要对外暴露任何文件地址。上传与发送都要企业 accessToken，
 * 复用 {@link DingTalkMediaResolver} 的缓存，不再维护第二份 token。
 * <p>
 * 接口口径（2026-11 实账号验证）：
 * 上传 POST https://oapi.dingtalk.com/media/upload（multipart，字段 media）；
 * 单聊 POST https://api.dingtalk.com/v1.0/robot/oToMessages/batchSend（userIds）；
 * 群聊 POST https://api.dingtalk.com/v1.0/robot/groupMessages/send（openConversationId）；
 * 图片 msgKey=sampleImageMsg（photoURL 填 mediaId），文件 msgKey=sampleFile；
 * 文本 msgKey=sampleMarkdown（{title,text}，单聊已实测，群聊该类型尚未真机实测）。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
@Slf4j
@Component
public class DingTalkOutboundMediaSender {

    static final String MEDIA_UPLOAD_URL = "https://oapi.dingtalk.com/media/upload";
    static final String DM_SEND_URL = "https://api.dingtalk.com/v1.0/robot/oToMessages/batchSend";
    static final String GROUP_SEND_URL = "https://api.dingtalk.com/v1.0/robot/groupMessages/send";
    static final String HEADER_ACCESS_TOKEN = "x-acs-dingtalk-access-token";
    static final String DEFAULT_MARKDOWN_TITLE = "智能助手";

    private final DingTalkMediaResolver tokenResolver;
    private final ConnectionRepository connectionRepository;
    private final CredentialsManager credentialsManager;
    private final UploadClient uploadClient;
    private final SendClient sendClient;

    @Autowired
    public DingTalkOutboundMediaSender(DingTalkMediaResolver tokenResolver,
                                       ConnectionRepository connectionRepository,
                                       CredentialsManager credentialsManager) {
        this(tokenResolver, connectionRepository, credentialsManager,
                DingTalkOutboundMediaSender::uploadViaSdk, DingTalkOutboundMediaSender::postJson);
    }

    DingTalkOutboundMediaSender(DingTalkMediaResolver tokenResolver,
                                ConnectionRepository connectionRepository,
                                CredentialsManager credentialsManager,
                                UploadClient uploadClient,
                                SendClient sendClient) {
        this.tokenResolver = tokenResolver;
        this.connectionRepository = connectionRepository;
        this.credentialsManager = credentialsManager;
        this.uploadClient = uploadClient;
        this.sendClient = sendClient;
    }

    /**
     * 上传并发送一条产物。失败时返回原因，由调用方决定是否回退成访问链接。
     */
    public Result send(ReplyHandle handle, String fileName, String mimeType, byte[] data) {
        if (handle == null || !handle.hasDurableAddress()) {
            return Result.fail("会话寻址标识缺失");
        }
        DingtalkCredential credential = credential(handle.connectionId());
        if (credential == null || blank(credential.getClientId()) || blank(credential.getClientSecret())) {
            return Result.fail("钉钉应用凭据缺失");
        }
        String name = blank(fileName) ? "产出文件" : fileName;
        boolean image = mimeType != null && mimeType.toLowerCase(Locale.ROOT).startsWith(FileMimeTypes.IMAGE_PREFIX);
        String accessToken;
        String mediaId;
        try {
            accessToken = tokenResolver.accessToken(credential.getClientId(), credential.getClientSecret());
            mediaId = uploadClient.upload(accessToken, image, name, data);
        } catch (RuntimeException e) {
            return Result.fail(e.getMessage());
        }
        if (blank(mediaId)) {
            return Result.fail("钉钉媒体上传未返回 mediaId");
        }
        String msgKey = image ? "sampleImageMsg" : "sampleFile";
        Map<String, Object> msgParam = image ? imageParam(mediaId) : fileParam(mediaId, name);
        Result result = post(handle, credential.getClientId(), accessToken, msgKey, msgParam);
        if (result.success()) {
            log.info("钉钉产物已发送: connectionId={}, chatType={}, image={}, name={}",
                    handle.connectionId(), handle.chatType(), image, name);
        }
        return result;
    }

    /**
     * 按落库的会话地址发一条 markdown 文本，供挂起恢复后的结论回发原会话。
     * <p>
     * 不依赖 sessionWebhook：那个地址出本轮就作废，恢复轮次手里只有 durable 会话标识。
     */
    public Result sendText(ReplyHandle handle, String title, String text) {
        if (handle == null || !handle.hasDurableAddress()) {
            return Result.fail("会话寻址标识缺失");
        }
        if (blank(text)) {
            return Result.fail("消息内容为空");
        }
        DingtalkCredential credential = credential(handle.connectionId());
        if (credential == null || blank(credential.getClientId()) || blank(credential.getClientSecret())) {
            return Result.fail("钉钉应用凭据缺失");
        }
        String accessToken;
        try {
            accessToken = tokenResolver.accessToken(credential.getClientId(), credential.getClientSecret());
        } catch (RuntimeException e) {
            return Result.fail(e.getMessage());
        }
        Result result = post(handle, credential.getClientId(), accessToken, "sampleMarkdown",
                markdownParam(title, text));
        if (result.success()) {
            log.info("钉钉文本已发送: connectionId={}, chatType={}, chars={}",
                    handle.connectionId(), handle.chatType(), text.length());
        }
        return result;
    }

    private Result post(ReplyHandle handle, String robotCode, String accessToken, String msgKey,
                        Map<String, Object> msgParam) {
        Map<String, Object> body = requestBody(handle, robotCode, msgKey, msgParam);
        String url = handle.isGroup() ? GROUP_SEND_URL : DM_SEND_URL;
        return sendClient.send(accessToken, url, JsonUtils.obj2Json(body));
    }

    private DingtalkCredential credential(Long connectionId) {
        ConnectionEntity connection = connectionId == null ? null
                : connectionRepository.findById(connectionId).orElse(null);
        if (connection == null) {
            return null;
        }
        return credentialsManager.getDingtalkCredential(String.valueOf(connection.getCredentialId()));
    }

    static Map<String, Object> imageParam(String mediaId) {
        Map<String, Object> param = new LinkedHashMap<>();
        param.put("photoURL", mediaId);
        return param;
    }

    static Map<String, Object> markdownParam(String title, String text) {
        Map<String, Object> param = new LinkedHashMap<>();
        param.put("title", blank(title) ? DEFAULT_MARKDOWN_TITLE : title);
        param.put("text", text == null ? "" : text);
        return param;
    }

    static Map<String, Object> fileParam(String mediaId, String fileName) {
        Map<String, Object> param = new LinkedHashMap<>();
        param.put("mediaId", mediaId);
        param.put("fileName", fileName);
        param.put("fileType", fileType(fileName));
        return param;
    }

    /**
     * 群聊按 openConversationId 寻址，单聊按 staffId 批量寻址；两者的会话标识都来自回调，
     * 不额外查群成员，避免把回复发到错误的人。
     */
    static Map<String, Object> requestBody(ReplyHandle handle, String robotCode, String msgKey,
                                           Map<String, Object> msgParam) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("robotCode", robotCode);
        if (handle.isGroup()) {
            body.put("openConversationId", handle.durableChatId());
        } else {
            body.put("userIds", List.of(handle.durableChatId()));
        }
        body.put("msgKey", msgKey);
        body.put("msgParam", JsonUtils.obj2Json(msgParam));
        return body;
    }

    static String fileType(String fileName) {
        int dot = fileName == null ? -1 : fileName.lastIndexOf('.');
        return dot >= 0 && dot < fileName.length() - 1 ? fileName.substring(dot + 1).toLowerCase(Locale.ROOT) : "file";
    }

    private static String uploadViaSdk(String accessToken, boolean image, String fileName, byte[] data) {
        try {
            DingTalkClient client = new DefaultDingTalkClient(MEDIA_UPLOAD_URL);
            OapiMediaUploadRequest request = new OapiMediaUploadRequest();
            request.setType(image ? "image" : "file");
            request.setMedia(new FileItem(fileName, data));
            OapiMediaUploadResponse response = client.execute(request, accessToken);
            if (response == null) {
                throw new IllegalStateException("钉钉媒体上传返回空响应");
            }
            if (!response.isSuccess() || blank(response.getMediaId())) {
                throw new IllegalStateException("钉钉媒体上传失败: errcode=" + response.getErrcode()
                        + ", " + response.getErrmsg());
            }
            return response.getMediaId();
        } catch (ApiException e) {
            throw new IllegalStateException("钉钉媒体上传异常: " + e.getMessage(), e);
        }
    }

    private static Result postJson(String accessToken, String url, String bodyJson) {
        Map<String, String> headers = new LinkedHashMap<>();
        headers.put(HttpHeaders.CONTENT_TYPE, FileMimeTypes.JSON);
        headers.put(HEADER_ACCESS_TOKEN, accessToken);
        return interpretSend(HttpCallUtil.execute(HttpMethod.POST, url, bodyJson, headers, null,
                TimeoutOptions.DEFAULT));
    }

    /**
     * 钉钉对无效接收人也返回 200，只在 invalidStaffIdList 里体现；不看这个字段会把失败当成功。
     */
    static Result interpretSend(HttpCallResult result) {
        Map<?, ?> json = result.getJsonBody();
        if (!result.is2xx()) {
            String code = json == null ? null : text(json.get("code"));
            String message = json == null ? null : text(json.get("message"));
            return Result.fail("钉钉消息发送失败: HTTP " + result.getStatusCode()
                    + (blank(code) ? "" : ", code=" + code)
                    + (blank(message) ? "" : ", " + message));
        }
        Object invalid = json == null ? null : json.get("invalidStaffIdList");
        if (invalid instanceof List<?> list && !list.isEmpty()) {
            return Result.fail("钉钉返回无效接收人: " + list);
        }
        return Result.ok();
    }

    private static boolean blank(String value) {
        return value == null || value.isBlank();
    }

    private static String text(Object value) {
        return value == null ? null : String.valueOf(value);
    }

    /**
     * 上传与发送缝隙：生产实现走钉钉接口，测试注入假实现，不触碰真实网络。
     */
    @FunctionalInterface
    interface UploadClient {
        String upload(String accessToken, boolean image, String fileName, byte[] data);
    }

    @FunctionalInterface
    interface SendClient {
        Result send(String accessToken, String url, String bodyJson);
    }

    public record Result(boolean success, String error) {

        static Result ok() {
            return new Result(true, null);
        }

        static Result fail(String error) {
            return new Result(false, error);
        }
    }
}
