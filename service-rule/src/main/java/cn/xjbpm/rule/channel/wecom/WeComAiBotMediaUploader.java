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

import cn.xjbpm.rule.constant.Messages;

import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;
import java.util.Base64;
import java.util.HexFormat;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;

/**
 * 企微临时素材上传：init → chunk × N → finish，三步都走长连接回执。
 * <p>
 * 分片在 Base64 编码前不超过 512KB、最多 100 片；upload_id 只在 30 分钟内有效，
 * media_id 三天内有效。回执关联交给 {@link Transport}，本类只负责协议步骤与分片算术。
 * <p>
 * 与 {@code MessageSenderStrategy} 的附件发送无关：那条路是 webhook 平台的固定目的地，
 * 这里的素材属于某个具体 IM 会话，media_id 也不允许落到任何可编辑配置里。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
public final class WeComAiBotMediaUploader {

    /** 单片上限（Base64 编码前） */
    public static final int CHUNK_SIZE_BYTES = 512 * 1024;
    /** 分片数上限，超过说明文件超出长连接上传能力 */
    public static final int MAX_CHUNKS = 100;
    public static final long MAX_IMAGE_BYTES = 10L * 1024 * 1024;
    public static final long MAX_FILE_BYTES = 20L * 1024 * 1024;
    /** 单步回执等待上限（秒） */
    public static final int ACK_TIMEOUT_SECONDS = 15;
    /** 分片失败重试次数：企微后端对并发分片偶发 system error，重试一次即可覆盖 */
    private static final int CHUNK_RETRIES = 1;
    private static final long RETRY_DELAY_MILLIS = 500L;

    private final Transport transport;

    public WeComAiBotMediaUploader(Transport transport) {
        this.transport = transport;
    }

    /**
     * 上传并返回临时素材 ID。
     *
     * @param mediaType image / file
     * @param filename  展示用文件名
     * @param data      原始字节
     * @throws IllegalArgumentException 类型、大小或内容不合法
     * @throws IllegalStateException    任一步回执失败或超时
     */
    public String upload(String mediaType, String filename, byte[] data) {
        String type = normalizeType(mediaType);
        if (data == null || data.length == 0) {
            throw new IllegalArgumentException("素材内容为空");
        }
        checkSize(type, data.length);
        int totalChunks = (data.length + CHUNK_SIZE_BYTES - 1) / CHUNK_SIZE_BYTES;
        String uploadId = initUpload(type, filename, data, totalChunks);
        for (int index = 0; index < totalChunks; index++) {
            uploadChunk(uploadId, data, index, totalChunks);
        }
        return finishUpload(uploadId);
    }

    public static String normalizeType(String mediaType) {
        if (WeComAiBotFrames.MEDIA_TYPE_IMAGE.equalsIgnoreCase(mediaType)) {
            return WeComAiBotFrames.MEDIA_TYPE_IMAGE;
        }
        if (WeComAiBotFrames.MEDIA_TYPE_FILE.equalsIgnoreCase(mediaType)) {
            return WeComAiBotFrames.MEDIA_TYPE_FILE;
        }
        throw new IllegalArgumentException("不支持的素材类型: " + mediaType);
    }

    public static boolean withinLimit(String mediaType, long size) {
        return WeComAiBotFrames.MEDIA_TYPE_IMAGE.equalsIgnoreCase(mediaType)
                ? size > 0 && size <= MAX_IMAGE_BYTES
                : size > 0 && size <= MAX_FILE_BYTES;
    }

    private static void checkSize(String type, long size) {
        long limit = WeComAiBotFrames.MEDIA_TYPE_IMAGE.equals(type) ? MAX_IMAGE_BYTES : MAX_FILE_BYTES;
        if (size > limit) {
            throw new IllegalArgumentException("素材过大: " + size + " 字节，上限 " + limit);
        }
        if ((size + CHUNK_SIZE_BYTES - 1) / CHUNK_SIZE_BYTES > MAX_CHUNKS) {
            throw new IllegalArgumentException("素材分片数超过上限 " + MAX_CHUNKS);
        }
    }

    private String initUpload(String type, String filename, byte[] data, int totalChunks) {
        Map<String, Object> body = WeComAiBotFrames.uploadInitBody(type, safeFilename(filename),
                data.length, totalChunks, md5Hex(data));
        WeComAiBotFrames.Frame ack = await(WeComAiBotFrames.CMD_UPLOAD_MEDIA_INIT, body);
        String uploadId = str(ack.body().get(WeComAiBotFrames.FIELD_UPLOAD_ID));
        if (uploadId == null || uploadId.isBlank()) {
            throw new IllegalStateException("素材上传初始化回执缺少 upload_id");
        }
        return uploadId;
    }

    private void uploadChunk(String uploadId, byte[] data, int index, int totalChunks) {
        int from = index * CHUNK_SIZE_BYTES;
        int to = Math.min(from + CHUNK_SIZE_BYTES, data.length);
        String base64Data = Base64.getEncoder().encodeToString(Arrays.copyOfRange(data, from, to));
        Map<String, Object> body = WeComAiBotFrames.uploadChunkBody(uploadId, index, base64Data);
        RuntimeException last = null;
        for (int attempt = 0; attempt <= CHUNK_RETRIES; attempt++) {
            try {
                await(WeComAiBotFrames.CMD_UPLOAD_MEDIA_CHUNK, body);
                return;
            } catch (RuntimeException e) {
                last = e;
                if (attempt < CHUNK_RETRIES) {
                    sleepQuietly();
                }
            }
        }
        throw new IllegalStateException("素材分片 " + (index + 1) + "/" + totalChunks + " 上传失败: "
                + (last == null ? Messages.UNKNOWN_ERROR : last.getMessage()), last);
    }

    private String finishUpload(String uploadId) {
        WeComAiBotFrames.Frame ack = await(WeComAiBotFrames.CMD_UPLOAD_MEDIA_FINISH,
                WeComAiBotFrames.uploadFinishBody(uploadId));
        String mediaId = str(ack.body().get(WeComAiBotFrames.FIELD_MEDIA_ID));
        if (mediaId == null || mediaId.isBlank()) {
            throw new IllegalStateException("素材上传收尾回执缺少 media_id");
        }
        return mediaId;
    }

    private WeComAiBotFrames.Frame await(String cmd, Map<String, Object> body) {
        WeComAiBotFrames.Frame ack;
        try {
            ack = transport.request(cmd, body, ACK_TIMEOUT_SECONDS).join();
        } catch (CompletionException e) {
            Throwable cause = e.getCause() == null ? e : e.getCause();
            throw new IllegalStateException(cmd + " 回执等待失败: " + cause.getMessage(), cause);
        }
        Integer errcode = ack.errcode();
        if (errcode != null && errcode != 0) {
            throw new IllegalStateException(cmd + " 被拒绝: errcode=" + errcode + ", errmsg=" + ack.errmsg());
        }
        return ack;
    }

    private static String safeFilename(String filename) {
        if (filename == null || filename.isBlank()) {
            return "file";
        }
        return filename.replaceAll("[\\\\/\\r\\n\\t]", "_");
    }

    private static String md5Hex(byte[] data) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("MD5").digest(data));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("当前运行环境缺少 MD5 摘要算法", e);
        }
    }

    private static void sleepQuietly() {
        try {
            Thread.sleep(RETRY_DELAY_MILLIS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private static String str(Object value) {
        return value == null ? null : String.valueOf(value);
    }

    /**
     * 请求/回执通道：把一帧发出去，并等回执帧。
     */
    @FunctionalInterface
    public interface Transport {
        CompletableFuture<WeComAiBotFrames.Frame> request(String cmd, Map<String, Object> body, int timeoutSeconds);
    }
}
