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

package cn.xjbpm.rule.channel.wecom;

import cn.xjbpm.rule.common.utils.JsonUtils;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 企业微信智能机器人长连接帧的编解码，cmd 常量与字段名的唯一来源。
 * <p>
 * 帧形如 {@code {"cmd":"...","headers":{"req_id":"..."},"body":{...}}}。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
public final class WeComAiBotFrames {

    /** 建连后订阅，body 携带 bot_id 与 secret */
    public static final String CMD_SUBSCRIBE = "aibot_subscribe";
    /** 心跳 */
    public static final String CMD_PING = "ping";
    /** 消息回调 */
    public static final String CMD_MSG_CALLBACK = "aibot_msg_callback";
    /** 事件回调（首次进入会话、模板卡片、反馈、被顶号） */
    public static final String CMD_EVENT_CALLBACK = "aibot_event_callback";
    /** 事件回调中表示本机器人已有新连接完成订阅，服务端正在断开当前连接 */
    public static final String EVENT_DISCONNECTED = "disconnected_event";
    /** 用回调帧的 req_id 回复本轮消息；流式内容按 stream.id 全量替换同一条气泡 */
    public static final String CMD_RESPOND_MSG = "aibot_respond_msg";
    /** 主动推送：按会话寻址，不需要回调帧，因此也不受流式窗口限制 */
    public static final String CMD_SEND_MSG = "aibot_send_msg";
    /** 临时素材上传：初始化，返回 upload_id */
    public static final String CMD_UPLOAD_MEDIA_INIT = "aibot_upload_media_init";
    /** 临时素材上传：逐片发送，单片（Base64 前）不超过 512KB */
    public static final String CMD_UPLOAD_MEDIA_CHUNK = "aibot_upload_media_chunk";
    /** 临时素材上传：合并分片，返回 media_id（3 天有效） */
    public static final String CMD_UPLOAD_MEDIA_FINISH = "aibot_upload_media_finish";

    public static final String FIELD_BOT_ID = "bot_id";
    public static final String FIELD_SECRET = "secret";
    public static final String FIELD_REQ_ID = "req_id";
    public static final String FIELD_ERRCODE = "errcode";
    public static final String FIELD_ERRMSG = "errmsg";

    /** 媒体字段：入站 image/file 体、下载地址与密钥，出站素材上传与媒体消息 */
    public static final String FIELD_IMAGE = "image";
    public static final String FIELD_FILE = "file";
    public static final String FIELD_URL = "url";
    public static final String FIELD_AES_KEY = "aeskey";
    public static final String FIELD_MEDIA_TYPE = "type";
    public static final String FIELD_FILENAME = "filename";
    public static final String FIELD_TOTAL_SIZE = "total_size";
    public static final String FIELD_TOTAL_CHUNKS = "total_chunks";
    public static final String FIELD_MD5 = "md5";
    public static final String FIELD_UPLOAD_ID = "upload_id";
    public static final String FIELD_CHUNK_INDEX = "chunk_index";
    public static final String FIELD_BASE64_DATA = "base64_data";
    public static final String FIELD_MEDIA_ID = "media_id";
    /** 素材类型取值：上传与媒体消息共用 */
    public static final String MEDIA_TYPE_IMAGE = "image";
    public static final String MEDIA_TYPE_FILE = "file";

    /** 入站字段：只在这里出现一次，适配器不再散落字符串字面量 */
    public static final String FIELD_CHAT_ID = "chatid";
    public static final String FIELD_CHAT_TYPE = "chattype";
    public static final String FIELD_MSG_ID = "msgid";
    public static final String FIELD_MSG_TYPE = "msgtype";
    public static final String FIELD_FROM = "from";
    public static final String FIELD_USER_ID = "userid";
    public static final String FIELD_TEXT = "text";
    public static final String FIELD_CONTENT = "content";
    /** 会话类型取值：官方为 single / group，长连接主动推送另用数字 chat_type 1=单聊 2=群聊 */
    public static final String CHAT_VALUE_SINGLE = "single";
    public static final String CHAT_VALUE_GROUP = "group";
    public static final int CHAT_TYPE_DM = 1;
    public static final int CHAT_TYPE_GROUP = 2;

    private WeComAiBotFrames() {
    }

    /**
     * 组装一帧出站消息。
     *
     * @param cmd    命令
     * @param reqId  请求标识，回调回复需复用同一 req_id
     * @param body   业务体，可为 null
     * @return 帧 JSON
     */
    public static String encode(String cmd, String reqId, Map<String, Object> body) {
        Map<String, Object> frame = new LinkedHashMap<>();
        frame.put("cmd", cmd);
        Map<String, Object> headers = new LinkedHashMap<>();
        if (reqId != null && !reqId.isBlank()) {
            headers.put(FIELD_REQ_ID, reqId);
        }
        frame.put("headers", headers);
        frame.put("body", body == null ? Map.of() : body);
        return JsonUtils.obj2Json(frame);
    }

    /**
     * 解析一帧入站消息，字段未知一律忽略，只取本通道用得到的部分。
     *
     * @param raw 帧 JSON
     * @return 解析结果，非 JSON 时返回 null
     */
    public static Frame parse(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        Map<String, Object> map;
        try {
            map = JsonUtils.json2Obj(raw, Map.class);
        } catch (Exception e) {
            return null;
        }
        if (map == null) {
            return null;
        }
        String cmd = str(map.get("cmd"));
        // 回执帧的 errcode/errmsg 在顶层，不在 body 里；拷进 body 让 Frame 的读取方式唯一
        Map<String, Object> body = new LinkedHashMap<>(asMap(map.get("body")));
        if (!body.containsKey(FIELD_ERRCODE) && map.containsKey(FIELD_ERRCODE)) {
            body.put(FIELD_ERRCODE, map.get(FIELD_ERRCODE));
        }
        if (!body.containsKey(FIELD_ERRMSG) && map.containsKey(FIELD_ERRMSG)) {
            body.put(FIELD_ERRMSG, map.get(FIELD_ERRMSG));
        }
        Map<String, Object> headers = asMap(map.get("headers"));
        String reqId = str(headers.get(FIELD_REQ_ID));
        return new Frame(cmd, reqId, body, raw);
    }

    /**
     * 订阅出站消息需要的凭据体。密钥只来自凭据表，不允许从连接的 content 读取。
     */
    public static Map<String, Object> subscribeBody(String botId, String secret) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put(FIELD_BOT_ID, botId);
        body.put(FIELD_SECRET, secret);
        return body;
    }

    /**
     * 流式回复体。
     * <p>
     * 同一个 stream.id 的每一帧都携带<b>全量内容</b>（服务端按整条气泡替换，不是追加），
     * 所以调用方必须自己累加分片；把增量直接转发出去，用户只会看到最后一个碎片。
     *
     * @param streamId 一条气泡的标识，同一气泡的所有帧共用
     * @param content  累计全文
     * @param finish   是否收尾，收尾后不可再编辑
     */
    public static Map<String, Object> streamBody(String streamId, String content, boolean finish) {
        Map<String, Object> stream = new LinkedHashMap<>();
        stream.put("id", streamId);
        stream.put(FIELD_CONTENT, content == null ? "" : content);
        stream.put("finish", finish);
        Map<String, Object> body = new LinkedHashMap<>();
        body.put(FIELD_MSG_TYPE, "stream");
        body.put("stream", stream);
        return body;
    }

    /**
     * 主动推送体：按会话寻址，chatid 单聊填发送者 userid、群聊填回调里的 chatid。
     *
     * @param chatId   会话地址
     * @param group    是否群聊，决定 chat_type 取值
     * @param markdown 正文（企微 markdown 只是通用语法子集，代码块与表格的还原度需实测）
     */
    public static Map<String, Object> sendMarkdownBody(String chatId, boolean group, String markdown) {
        Map<String, Object> content = new LinkedHashMap<>();
        content.put(FIELD_CONTENT, markdown == null ? "" : markdown);
        Map<String, Object> body = new LinkedHashMap<>();
        body.put(FIELD_CHAT_ID, chatId);
        body.put("chat_type", group ? CHAT_TYPE_GROUP : CHAT_TYPE_DM);
        body.put(FIELD_MSG_TYPE, "markdown");
        body.put("markdown", content);
        return body;
    }

    /**
     * 素材上传初始化体。
     *
     * @param mediaType   image / file
     * @param filename    原始文件名
     * @param totalSize   字节数
     * @param totalChunks 分片数，单片（Base64 前）不超过 512KB
     * @param md5         整文件 MD5 十六进制，供服务端校验
     */
    public static Map<String, Object> uploadInitBody(String mediaType, String filename,
                                                     long totalSize, int totalChunks, String md5) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put(FIELD_MEDIA_TYPE, mediaType);
        body.put(FIELD_FILENAME, filename);
        body.put(FIELD_TOTAL_SIZE, totalSize);
        body.put(FIELD_TOTAL_CHUNKS, totalChunks);
        body.put(FIELD_MD5, md5);
        return body;
    }

    /**
     * 素材分片体。chunk_index 从 0 开始，与服务端实现一致。
     */
    public static Map<String, Object> uploadChunkBody(String uploadId, int chunkIndex, String base64Data) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put(FIELD_UPLOAD_ID, uploadId);
        body.put(FIELD_CHUNK_INDEX, chunkIndex);
        body.put(FIELD_BASE64_DATA, base64Data);
        return body;
    }

    /**
     * 素材上传收尾体，回执的 body.media_id 三天内有效。
     */
    public static Map<String, Object> uploadFinishBody(String uploadId) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put(FIELD_UPLOAD_ID, uploadId);
        return body;
    }

    /**
     * 主动推送媒体体：把已上传的临时素材发到会话，chatid/chat_type 与文本推送一致。
     *
     * @param mediaType image / file
     * @param mediaId   上传成功后拿到的临时素材 ID
     */
    public static Map<String, Object> sendMediaBody(String chatId, boolean group, String mediaType, String mediaId) {
        Map<String, Object> media = new LinkedHashMap<>();
        media.put(FIELD_MEDIA_ID, mediaId);
        Map<String, Object> body = new LinkedHashMap<>();
        body.put(FIELD_CHAT_ID, chatId);
        body.put("chat_type", group ? CHAT_TYPE_GROUP : CHAT_TYPE_DM);
        body.put(FIELD_MSG_TYPE, mediaType);
        body.put(mediaType, media);
        return body;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> asMap(Object value) {
        return value instanceof Map ? (Map<String, Object>) value : Map.of();
    }

    private static String str(Object value) {
        return value == null ? null : String.valueOf(value);
    }

    /**
     * 一帧入站消息。
     *
     * @param cmd    命令名
     * @param reqId  headers.req_id，回复时需原样带回
     * @param body   业务体
     * @param raw    原始 JSON，用于未知字段的兜底判断与日志
     */
    public record Frame(String cmd, String reqId, Map<String, Object> body, String raw) {

        /**
         * 请求类命令的回执错误码，无该字段表示不是回执帧
         */
        public Integer errcode() {
            Object value = body.get(FIELD_ERRCODE);
            if (value == null) {
                return null;
            }
            try {
                return value instanceof Number n ? n.intValue() : Integer.parseInt(String.valueOf(value));
            } catch (NumberFormatException e) {
                return null;
            }
        }

        public String errmsg() {
            return str(body.get(FIELD_ERRMSG));
        }
    }
}
