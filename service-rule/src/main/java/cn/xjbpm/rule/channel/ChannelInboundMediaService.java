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

package cn.xjbpm.rule.channel;

import cn.xjbpm.rule.channel.wechat.WeChatMediaCrypto;
import cn.xjbpm.rule.channel.wecom.WeComMediaCrypto;
import cn.xjbpm.rule.common.utils.http.HttpCallUtil;
import cn.xjbpm.rule.common.utils.http.TimeoutOptions;
import cn.xjbpm.rule.repository.entity.ChatAttachmentEntity;
import cn.xjbpm.rule.service.ChatFileAttachmentService;
import cn.xjbpm.rule.utils.FileMimeTypes;
import cn.xjbpm.rule.utils.FileNameUtil;
import cn.xjbpm.rule.constant.HttpHeaders;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.io.Resource;
import org.springframework.http.HttpMethod;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Service;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.URI;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.function.BiConsumer;

/**
 * 入站媒体落地：下载 → 解密 → 登记为会话附件 → 生成本轮附件信息。
 * <p>
 * 登记走的是与 Web 上传、插件产出同一张 chat_attachment 表，因此 LLM 的附件清单、
 * 图N/附件N 编号、vision 的 dataUri 与 read_uploaded_file 的 fileId 全部自然复用，
 * 不需要为 IM 另造一套「消息里的图片」。
 * <p>
 * 单个媒体失败只降级为一句说明，不拖垮整轮：用户同时发了一段文字和一张坏图时，
 * 文字仍然值得回答。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
@Slf4j
@Service
public class ChannelInboundMediaService {

    private static final int BUFFER_SIZE = 8192;
    private static final int MAX_MEDIA_PER_TURN = 5;
    /** 通道图片上限 10MB、文件上限 20MB；下载阶段就截停，避免把超限内容读进堆 */
    private static final long IMAGE_MAX_BYTES = 10L * 1024 * 1024;
    private static final long FILE_MAX_BYTES = 20L * 1024 * 1024;
    private static final long ENCRYPTED_PADDING_ALLOWANCE = 32L;
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("HHmmss");

    private final ChatFileAttachmentService attachmentService;
    private final MediaFetcher fetcher;

    @Autowired
    public ChannelInboundMediaService(ChatFileAttachmentService attachmentService) {
        this(attachmentService, ChannelInboundMediaService::fetchFromChannel);
    }

    ChannelInboundMediaService(ChatFileAttachmentService attachmentService, MediaFetcher fetcher) {
        this.attachmentService = attachmentService;
        this.fetcher = fetcher;
    }

    /**
     * @param sessionId 会话ID，调用前必须已建会话
     * @param media     入站媒体凭据
     */
    public ResolvedMedia register(String sessionId, List<InboundMedia> media) {
        if (media == null || media.isEmpty()) {
            return ResolvedMedia.EMPTY;
        }
        int accepted = Math.min(media.size(), MAX_MEDIA_PER_TURN);
        int discarded = media.size() - accepted;
        if (discarded > 0) {
            log.warn("入站媒体超过单轮上限，其余不再下载: sessionId={}, 上限={}, 丢弃={}",
                    sessionId, MAX_MEDIA_PER_TURN, discarded);
        }
        List<ResolvedAttachment> attachments = new ArrayList<>(accepted);
        List<MediaFailure> failures = new ArrayList<>();
        for (int i = 0; i < accepted; i++) {
            InboundMedia item = media.get(i);
            try {
                attachments.add(registerOne(sessionId, item, i + 1));
            } catch (Exception e) {
                log.warn("入站媒体登记失败: sessionId={}, type={}, error={}",
                        sessionId, item.mediaType(), e.getMessage());
                failures.add(new MediaFailure(item.isImage() ? "图片" : "文件", e.getMessage()));
            }
        }
        int failed = failures.size();
        if (discarded > 0) {
            failures.add(new MediaFailure("附件", "本轮最多处理 " + MAX_MEDIA_PER_TURN + " 个，其余 " + discarded + " 个未处理"));
        }
        log.info("入站媒体登记完成: sessionId={}, 成功={}, 失败={}, 丢弃={}",
                sessionId, attachments.size(), failed, discarded);
        return new ResolvedMedia(attachments, failures);
    }

    private ResolvedAttachment registerOne(String sessionId, InboundMedia item, int index)
            throws Exception {
        Downloaded download;
        try {
            download = download(item, index);
        } catch (Exception e) {
            // 下载异常可能携带签名 URL；只把可安全展示的类别传给日志与模型
            throw new IllegalStateException("媒体下载失败", e);
        }
        byte[] data = decrypt(item, download.data);
        long plaintextLimit = item.isImage() ? IMAGE_MAX_BYTES : FILE_MAX_BYTES;
        if (data.length > plaintextLimit) {
            throw new IllegalStateException("媒体超过大小限制 " + (plaintextLimit / 1024 / 1024) + "MB");
        }
        if (data.length == 0) {
            throw new IllegalStateException("解密后的媒体内容为空");
        }
        String mimeType = resolveMimeType(item, download);
        String fileName = resolveFileName(item, download, mimeType, index);
        ChatAttachmentEntity entity = attachmentService.saveGeneratedFile(fileName, mimeType, data, sessionId);
        log.info("入站媒体已登记为会话附件: fileId={}, name={}, mime={}, size={}",
                entity.getId(), entity.getOriginalName(), entity.getMimeType(), entity.getFileSize());
        // 图片不内联 Base64：AgentX 侧统一用 vision_understand(fileId) 服务端读取
        return new ResolvedAttachment(entity.getId(), entity.getOriginalName(), entity.getMimeType(),
                entity.getFileSize() == null ? 0 : entity.getFileSize());
    }

    private byte[] decrypt(InboundMedia item, byte[] encrypted) {
        if (item.aesKey() == null || item.aesKey().isBlank()) {
            return encrypted;
        }
        return switch (item.cryptoAlgorithm()) {
            case WECOM_AES_CBC -> WeComMediaCrypto.decrypt(encrypted, item.aesKey());
            case WECHAT_AES_ECB -> WeChatMediaCrypto.decrypt(encrypted, item.aesKey());
        };
    }

    /**
     * 下载到内存。地址是通道给的临时地址，由平台侧转发下载，不暴露给模型。
     */
    private Downloaded download(InboundMedia item, int index) {
        long cap = item.isImage() ? IMAGE_MAX_BYTES : FILE_MAX_BYTES;
        final long downloadLimit = cap + (item.aesKey() != null && !item.aesKey().isBlank()
                ? ENCRYPTED_PADDING_ALLOWANCE : 0);
        String url = item.resolveUrl();
        if (url == null || url.isBlank()) {
            throw new IllegalStateException("通道未提供媒体下载地址");
        }
        URI uri;
        try {
            uri = URI.create(url.trim());
        } catch (IllegalArgumentException e) {
            throw new IllegalStateException("媒体下载地址格式不正确");
        }
        if (!"https".equalsIgnoreCase(uri.getScheme()) || uri.getHost() == null) {
            throw new IllegalStateException("媒体下载地址必须使用 https");
        }
        url = uri.toString();
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        String[] disposition = {null};
        String[] contentType = {null};
        fetcher.fetch(url, (inputStream, response) -> {
            disposition[0] = header(response, "Content-Disposition");
            contentType[0] = header(response, HttpHeaders.CONTENT_TYPE);
            try {
                byte[] buffer = new byte[BUFFER_SIZE];
                int read;
                long total = 0;
                while ((read = inputStream.read(buffer)) != -1) {
                    total += read;
                    if (total > downloadLimit) {
                        throw new IllegalStateException("媒体超过大小限制 " + (downloadLimit / 1024 / 1024) + "MB");
                    }
                    out.write(buffer, 0, read);
                }
            } catch (java.io.IOException e) {
                throw new IllegalStateException("读取媒体内容失败: " + e.getMessage(), e);
            }
        });
        byte[] data = out.toByteArray();
        if (data.length == 0) {
            throw new IllegalStateException("下载到的媒体内容为空");
        }
        Downloaded download = new Downloaded();
        download.data = data;
        // 通道给了原始文件名就用它：钉钉文件下载链接本身是一串无扩展名的临时地址
        download.fileName = item.fileName() == null || item.fileName().isBlank()
                ? FileNameUtil.fromContentDisposition(disposition[0])
                : item.fileName();
        download.contentType = contentType[0];
        return download;
    }

    /**
     * 真实下载：HttpCallUtil 内部做 SSRF 校验（私网与云元数据地址默认拒绝）。
     */
    private static void fetchFromChannel(String url,
                                         BiConsumer<InputStream, ResponseEntity<Resource>> handler) {
        HttpCallUtil.executeStreaming(HttpMethod.GET, url, null, null, null, TimeoutOptions.SLOW, handler);
    }

    /**
     * 下载函数缝隙：生产实现走 HttpCallUtil；测试注入内存流，不触碰真实网络。
     */
    @FunctionalInterface
    interface MediaFetcher {
        void fetch(String url, BiConsumer<InputStream, ResponseEntity<Resource>> handler);
    }

    private String resolveMimeType(InboundMedia item, Downloaded download) {
        String header = normalizeContentType(download.contentType);
        String ext = FileNameUtil.extension(download.fileName);
        if (header != null && (header.startsWith(FileMimeTypes.IMAGE_PREFIX) || !FileMimeTypes.OCTET_STREAM.equals(header))) {
            return header;
        }
        String byExt = FileMimeTypes.mimeOf(ext);
        if (!FileMimeTypes.OCTET_STREAM.equals(byExt)) {
            return byExt;
        }
        // 图片消息没有可用头信息时按 jpeg 处理：企微图片消息默认就是 jpeg
        return item.isImage() ? FileMimeTypes.IMAGE_JPEG : FileMimeTypes.OCTET_STREAM;
    }

    private String resolveFileName(InboundMedia item, Downloaded download, String mimeType, int index) {
        String name = download.fileName;
        if (name == null || name.isBlank()) {
            String stamp = LocalDateTime.now().format(TIME);
            name = (item.isImage() ? "image" : "file") + "-" + stamp + "-" + index;
        }
        if (FileNameUtil.extension(name).isEmpty()) {
            String ext = FileMimeTypes.extensionOf(mimeType);
            name = name + "." + (ext.isEmpty() ? "bin" : ext);
        }
        return name;
    }

    private static String normalizeContentType(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        int semicolon = raw.indexOf(';');
        String value = (semicolon > 0 ? raw.substring(0, semicolon) : raw).trim().toLowerCase();
        return value.isEmpty() ? null : value;
    }

    private static String header(ResponseEntity<Resource> response, String name) {
        for (var entry : response.getHeaders().entrySet()) {
            if (entry.getKey() != null && entry.getKey().equalsIgnoreCase(name)) {
                List<String> values = entry.getValue();
                return values == null || values.isEmpty() ? null : values.get(0);
            }
        }
        return null;
    }

    private static final class Downloaded {
        private byte[] data;
        private String fileName;
        private String contentType;
    }

    /**
     * 本轮媒体落地结果：成功登记的附件 + 失败项（类型与可读原因）。
     */
    public record ResolvedMedia(List<ResolvedAttachment> attachments, List<MediaFailure> failures) {

        public static final ResolvedMedia EMPTY = new ResolvedMedia(List.of(), List.of());
    }

    /**
     * 已登记的会话附件：只带定位信息，正文读取交给平台工具（read_uploaded_file / vision_understand）。
     */
    public record ResolvedAttachment(Long fileId, String originalName, String mimeType, long fileSize) {

        public boolean isImage() {
            return mimeType != null && mimeType.startsWith(FileMimeTypes.IMAGE_PREFIX);
        }
    }

    /**
     * 失败原因会进入本轮提示词，由智能助手转述给聊天用户；不得包含密钥或下载凭据。
     */
    public record MediaFailure(String type, String reason) {

        public String describe() {
            return reason == null || reason.isBlank() ? type : type + "：" + reason;
        }
    }
}
