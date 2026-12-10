/**
 * Copyright 2025 threefish.
 * <p>
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 * <p>
 * http://www.apache.org/licenses/LICENSE-2.0
 */
package cn.xjbpm.rule.service;

import cn.xjbpm.rule.common.utils.LogMaskUtils;
import cn.xjbpm.rule.common.utils.http.HttpCallUtil;
import cn.xjbpm.rule.common.utils.http.TimeoutOptions;
import cn.xjbpm.rule.constant.FileTypes;
import cn.xjbpm.rule.properties.RuleProperties;
import cn.xjbpm.rule.repository.ChatAttachmentRepository;
import cn.xjbpm.rule.repository.entity.ChatAttachmentEntity;
import cn.xjbpm.rule.utils.FileNameUtil;
import cn.xjbpm.rule.utils.FileMimeTypes;
import cn.xjbpm.rule.utils.PathSafety;
import cn.xjbpm.rule.constant.HttpHeaders;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.core.io.Resource;
import org.springframework.http.HttpMethod;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Service;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * 插件产出文件附件注册器
 * <p>
 * 插件工具生成的文件最初只是远程 URL（会过期、不在 chat_attachment 表内），而 vision_understand 与
 * 前端「资料-产出」都只认 chat_attachment 的 fileId。这里把插件结果中的产出文件 URL 下载后注册为
 * 会话附件，让插件产出与上传/规则流文件统一到同一个 fileId 命名空间，并把真实 fileId 回写进工具结果。
 * <p>
 * 插件侧契约（二选一）：
 * <ul>
 *   <li>URL：把产出文件的下载地址放在结果 Map 的顶层字段 imageUrl / imageUrls / fileUrl / fileUrls /
 *       audioUrl / audioUrls / videoUrl / videoUrls 之一（单数放一个 URL 字符串，复数放列表）。
 *       只扫顶层字段，嵌套在结果列表里的搜索类数据不会被误下载。</li>
 *   <li>本地文件：把文件写进宿主注入的 {@code __artifactDir} 目录，执行器会在返回前调用
 *       {@link #attachGeneratedArtifacts} 登记目录顶层的普通文件（FTP/WebDAV 等无法提供 HTTP URL 的插件用）。</li>
 * </ul>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class ChatFileAttachmentService {

    private static final long IMAGE_MAX_SIZE = 10 * 1024 * 1024;
    private static final long FILE_MAX_SIZE = 50 * 1024 * 1024;
    private static final int BUFFER_SIZE = 8192;

    /** 一次插件调用最多登记多少个产出文件 */
    private static final int MAX_ARTIFACT_FILES = 20;

    private static final String IMAGE_HINT = "图片已注册为当前会话附件。如确需图片中的视觉信息，调用 vision_understand 并传入上面的 fileId / fileIds（服务端自行读本地文件），"
            + "不要用 imageUrl —— 远程预签名 URL 会过期。该接口按次计费，非必要不调用。";

    /** 结果 Map 顶层字段名：产出文件 URL 的取值来源 */
    private static final List<String> URL_FIELDS = List.of(
            "imageUrl", "imageUrls", "fileUrl", "fileUrls",
            "audioUrl", "audioUrls", "videoUrl", "videoUrls");

    /** 允许注册的扩展名白名单，image/* 类型不受此限 */
    private static final Set<String> REGISTRABLE_EXTS = Set.of(
            FileTypes.PNG, FileTypes.JPG, FileTypes.JPEG, FileTypes.WEBP, FileTypes.GIF, FileTypes.BMP, FileTypes.SVG, "tiff", "tif",
            FileTypes.PDF, "doc", FileTypes.DOCX, "xls", FileTypes.XLSX, "ppt", FileTypes.PPTX, FileTypes.CSV, FileTypes.TXT, FileTypes.MD, FileTypes.JSON, FileTypes.XML,
            FileTypes.HTML, FileTypes.HTM, "zip", "rar", "7z", "gz", "tar",
            FileTypes.MP3, FileTypes.WAV, "m4a", FileTypes.OGG, "flac",
            FileTypes.MP4, "mov", FileTypes.WEBM, "avi", "mkv");

    private final RuleProperties ruleProperties;
    private final ChatAttachmentRepository attachmentRepository;
    private final AttachmentAccessCodeService accessCodeService;
    private final FileAccessUrlHelper fileAccessUrlHelper;
    private final AttachmentAccessService attachmentAccessService;

    /**
     * 从插件工具结果 Map 中收集产出文件 URL，下载注册为会话附件，并把真实 fileId / fileIds
     * 及附件明细回写进该 Map。原地修改，调用方无需处理返回值。
     * <p>
     * 文件名优先级：工具入参 fileName/title/name/subject（平台在 AgentX 插件工具目录统一注入）
     * → 结果顶层 fileName/title → Content-Disposition → generated-HHmmss。
     * <p>
     * 结果里已带 fileId/fileIds 时跳过，避免重复注册；sessionId 为空（如插件测试页调用）时也跳过。
     */
    public void attachGeneratedFiles(Map<String, Object> result, Map<String, Object> args, String sessionId) {
        if (result == null || result.isEmpty()) return;
        if (sessionId == null || sessionId.isBlank()) return;
        // 已经是附件（如规则流 generatedFiles），不重复注册
        if (result.containsKey("fileId") || result.containsKey("fileIds")) return;

        List<String> urls = collectArtifactUrls(result);
        if (urls.isEmpty()) return;

        List<Map<String, Object>> attachments = new ArrayList<>();
        int index = 0;
        for (String url : urls) {
            index++;
            try {
                DownloadedFile file = downloadFile(url);
                if (file == null) {
                    continue;
                }
                String fileName = resolveFileName(result, args, file, sessionId, index, urls.size());
                ChatAttachmentEntity entity = saveAttachment(fileName, file, sessionId);
                attachments.add(attachmentInfo(entity, url));
                log.info("插件产出文件已注册为会话附件: fileId={}, name={}, mime={}, size={}",
                        entity.getId(), entity.getOriginalName(), entity.getMimeType(), entity.getFileSize());
            } catch (Exception e) {
                log.warn("注册插件产出文件失败, url={}: {}", LogMaskUtils.maskAndAbbreviate(url, 300), e.getMessage());
            }
        }

        injectAttachments(result, attachments);
    }

    /**
     * 把插件写入产出目录的文件注册为会话附件。
     * <p>
     * 插件每次执行都会拿到 {@code __artifactDir}（由 PluginToolExecutor 注入），把下载/生成的文件直接写进去即可；
     * 这里只登记目录顶层的普通文件（跳过符号链接与子目录），单文件 50MB、单次 20 个，
     * 登记后回写 fileId / fileIds / fileAttachments。
     */
    public void attachGeneratedArtifacts(Map<String, Object> result, Path artifactDir, String sessionId) {
        if (result == null || artifactDir == null) return;
        if (sessionId == null || sessionId.isBlank()) return;
        if (result.containsKey("fileId") || result.containsKey("fileIds")) return;
        if (!Files.isDirectory(artifactDir)) return;

        List<Path> files = new ArrayList<>();
        try (var stream = Files.list(artifactDir)) {
            stream.filter(path -> Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS))
                    .sorted(Comparator.comparing(path -> path.getFileName().toString()))
                    .limit(MAX_ARTIFACT_FILES)
                    .forEach(files::add);
        } catch (Exception e) {
            log.warn("读取插件产出目录失败: {}", e.getMessage());
            return;
        }
        if (files.isEmpty()) return;

        List<Map<String, Object>> attachments = new ArrayList<>();
        for (Path file : files) {
            try {
                long size = Files.size(file);
                if (size <= 0) {
                    continue;
                }
                String name = file.getFileName().toString();
                String ext = FileNameUtil.extension(name).toLowerCase(Locale.ROOT);
                String mime = FileMimeTypes.mimeOf(ext);
                boolean image = mime != null && mime.startsWith(FileMimeTypes.IMAGE_PREFIX);
                long cap = image ? IMAGE_MAX_SIZE : FILE_MAX_SIZE;
                if (size > cap) {
                    log.warn("插件产出文件超过大小限制 {}MB，跳过注册: {} ({}B)", cap / 1024 / 1024, name, size);
                    continue;
                }
                ChatAttachmentEntity entity = saveGeneratedFile(name, mime, file, sessionId);
                attachments.add(attachmentInfo(entity, null));
                log.info("插件产出文件已注册为会话附件: fileId={}, name={}, mime={}, size={}",
                        entity.getId(), entity.getOriginalName(), entity.getMimeType(), entity.getFileSize());
            } catch (Exception e) {
                log.warn("登记插件产出文件失败: {}: {}", file.getFileName(), e.getMessage());
            }
        }

        injectAttachments(result, attachments);
    }

    private Map<String, Object> attachmentInfo(ChatAttachmentEntity entity, String sourceUrl) {
        Map<String, Object> info = new java.util.LinkedHashMap<>();
        info.put("fileId", entity.getId());
        info.put("fileName", entity.getOriginalName());
        info.put("mimeType", entity.getMimeType());
        info.put("fileSize", entity.getFileSize());
        info.put("accessCode", entity.getAccessCode());
        info.put("downloadUrl", fileAccessUrlHelper.buildAccessUrl(entity.getAccessCode()));
        if (sourceUrl != null) {
            info.put("sourceUrl", sourceUrl);
        }
        return info;
    }

    private void injectAttachments(Map<String, Object> result, List<Map<String, Object>> attachments) {
        if (attachments.isEmpty()) return;
        boolean hasImage = false;
        List<Long> fileIds = new ArrayList<>();
        for (Map<String, Object> att : attachments) {
            fileIds.add((Long) att.get("fileId"));
            Object mime = att.get("mimeType");
            if (mime instanceof String text && text.startsWith(FileMimeTypes.IMAGE_PREFIX)) {
                hasImage = true;
            }
        }
        try {
            result.put("fileIds", fileIds);
            result.put("fileAttachments", attachments);
            if (fileIds.size() == 1) {
                result.put("fileId", fileIds.get(0));
            }
            if (hasImage) {
                result.put("visionHint", IMAGE_HINT);
            }
        } catch (UnsupportedOperationException e) {
            log.warn("插件结果 Map 不可变，无法注入 fileId: {}", e.getMessage());
        }
    }

    /** 从结果 Map 顶层字段收集去重后的 http(s) URL，保持顺序 */
    private List<String> collectArtifactUrls(Map<String, Object> result) {
        Set<String> urls = new LinkedHashSet<>();
        for (String field : URL_FIELDS) {
            Object value = result.get(field);
            if (value instanceof String s && isHttp(s)) {
                urls.add(s.trim());
            } else if (value instanceof List<?> raw) {
                for (Object o : raw) {
                    if (o instanceof String s && isHttp(s)) {
                        urls.add(s.trim());
                    }
                }
            }
        }
        return new ArrayList<>(urls);
    }

    private boolean isHttp(String url) {
        if (url == null || url.isBlank()) return false;
        String lower = url.trim().toLowerCase();
        return lower.startsWith("http://") || lower.startsWith("https://");
    }

    /**
     * 下载文件字节。图片按 Content-Type/URL 扩展名识别，非图片要求扩展名在白名单内；
     * 图片上限 10MB、其他 50MB。校验不通过返回 null 并记录原因。
     */
    private DownloadedFile downloadFile(String url) {
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        final String[] contentType = {null};
        final String[] disposition = {null};
        // HttpCallUtil 内部已做 SSRF 校验
        HttpCallUtil.executeStreaming(HttpMethod.GET, url, null, null, null, TimeoutOptions.SLOW,
                (InputStream inputStream, ResponseEntity<Resource> resp) -> {
                    try {
                        contentType[0] = getHeader(resp, HttpHeaders.CONTENT_TYPE);
                        disposition[0] = getHeader(resp, "Content-Disposition");
                        byte[] buffer = new byte[BUFFER_SIZE];
                        int read;
                        long total = 0;
                        while ((read = inputStream.read(buffer)) != -1) {
                            total += read;
                            if (total > FILE_MAX_SIZE) {
                                throw new IllegalStateException("文件超过大小限制 " + (FILE_MAX_SIZE / 1024 / 1024) + "MB");
                            }
                            baos.write(buffer, 0, read);
                        }
                    } catch (RuntimeException e) {
                        throw e;
                    } catch (Exception e) {
                        throw new RuntimeException("下载异常: " + e.getMessage(), e);
                    }
                });

        byte[] data = baos.toByteArray();
        if (data.length == 0) return null;

        String cdName = FileNameUtil.fromContentDisposition(disposition[0]);
        String ext = !FileNameUtil.extension(cdName).isEmpty()
                ? FileNameUtil.extension(cdName)
                : urlExtension(url);
        String mime = resolveMimeType(contentType[0], ext);
        boolean image = mime != null && mime.startsWith(FileMimeTypes.IMAGE_PREFIX);
        long cap = image ? IMAGE_MAX_SIZE : FILE_MAX_SIZE;
        if (data.length > cap) {
            log.warn("插件产出文件超过大小限制 {}MB，跳过注册: {}", cap / 1024 / 1024, LogMaskUtils.maskAndAbbreviate(url, 300));
            return null;
        }
        if (!image && !REGISTRABLE_EXTS.contains(ext)) {
            log.warn("插件产出文件类型不在白名单（ext={}, content-type={}），跳过注册: {}",
                    ext, contentType[0], abbreviate(url));
            return null;
        }

        DownloadedFile file = new DownloadedFile();
        file.data = data;
        file.mimeType = mime != null ? mime : FileMimeTypes.mimeOf(ext);
        file.sourceName = cdName;
        return file;
    }

    /**
     * 优先信任响应 Content-Type（image/* 或已知类型，忽略 octet-stream 以便落回扩展名推断），
     * 否则按扩展名推断；均无法判定返回 null
     */
    private String resolveMimeType(String headerContentType, String ext) {
        if (headerContentType != null) {
            String ct = headerContentType.toLowerCase();
            int semicolon = ct.indexOf(';');
            if (semicolon > 0) ct = ct.substring(0, semicolon).trim();
            if (ct.startsWith(FileMimeTypes.IMAGE_PREFIX)) {
                return ct;
            }
            if (!ct.isEmpty() && !FileMimeTypes.OCTET_STREAM.equals(ct) && !FileMimeTypes.extensionOf(ct).isEmpty()) {
                return ct;
            }
        }
        String mime = FileMimeTypes.mimeOf(ext);
        return FileMimeTypes.OCTET_STREAM.equals(mime) ? null : mime;
    }

    /** 取 URL 路径最后一段的扩展名（忽略 query），小写、无扩展名返回空串 */
    private String urlExtension(String url) {
        try {
            String path = URI.create(url).getPath();
            int slash = path.lastIndexOf('/');
            String name = slash >= 0 ? path.substring(slash + 1) : path;
            int dot = name.lastIndexOf('.');
            if (dot < 0 || dot == name.length() - 1) return "";
            return name.substring(dot + 1).toLowerCase();
        } catch (Exception e) {
            return "";
        }
    }

    /**
     * 文件名优先级：工具入参 fileName/title/name/subject（平台在 AgentX 插件工具目录统一注入）
     * → 结果顶层 fileName/title → 响应 Content-Disposition → generated-HHmmss[-序号]。
     * 缺扩展名按 mime 补齐；同会话重名追加 -N 序号，避免不同产物被前端误判为同一文件的版本。
     */
    private String resolveFileName(Map<String, Object> result, Map<String, Object> args,
                                   DownloadedFile file, String sessionId, int index, int total) {
        String base = firstText(args, "fileName", "title", "name", "subject");
        if (base == null) base = firstText(result, "fileName", "title");
        if (base == null || base.isBlank()) base = file.sourceName;
        if (base == null || base.isBlank()) {
            base = "generated-" + LocalDateTime.now().format(DateTimeFormatter.ofPattern("HHmmss"))
                    + (total > 1 ? "-" + index : "");
        }
        if (base.length() > 40) {
            base = base.substring(0, 40);
        }
        if (FileNameUtil.extension(base).isEmpty()) {
            String ext = FileMimeTypes.extensionOf(file.mimeType);
            base = base + "." + (ext.isEmpty() ? "bin" : ext);
        }
        String candidate = FileNameUtil.sanitize(base);
        if (total > 1 && index > 1) {
            String stem = FileNameUtil.baseName(candidate);
            String ext = FileNameUtil.extension(candidate);
            candidate = stem + "-" + index + "." + ext;
        }
        return uniqueName(sessionId, candidate);
    }

    private String firstText(Map<String, Object> map, String... keys) {
        if (map == null) return null;
        for (String key : keys) {
            if (map.get(key) instanceof String s && !s.isBlank()) {
                return s.trim();
            }
        }
        return null;
    }

    /** 同会话内重名时追加 -N 序号（-2、-3…），不同产物不共享文件名 */
    private String uniqueName(String sessionId, String candidate) {
        if (!attachmentRepository.existsBySessionIdAndOriginalName(sessionId, candidate)) {
            return candidate;
        }
        String stem = FileNameUtil.baseName(candidate);
        String ext = FileNameUtil.extension(candidate);
        for (int n = 2; ; n++) {
            String next = stem + "-" + n + "." + ext;
            if (!attachmentRepository.existsBySessionIdAndOriginalName(sessionId, next)) {
                return next;
            }
        }
    }

    private ChatAttachmentEntity saveAttachment(String fileName, DownloadedFile file, String sessionId) throws Exception {
        return saveGeneratedFile(fileName, file.mimeType, file.data, sessionId);
    }

    /**
     * 把内存中的字节保存为会话附件，供内置工具直接落盘产出文件。
     * 文件名会做非法字符清洗与同会话重名去重（追加 -2、-3…）。
     */
    public ChatAttachmentEntity saveGeneratedFile(String fileName, String mimeType, byte[] data, String sessionId) throws Exception {
        return saveGeneratedFile(fileName, mimeType, sessionId, target -> Files.write(target, data));
    }

    /**
     * 把本地文件（插件产出目录中的文件）复制为会话附件，避免大文件整体读入内存。
     */
    public ChatAttachmentEntity saveGeneratedFile(String fileName, String mimeType, Path source, String sessionId) throws Exception {
        return saveGeneratedFile(fileName, mimeType, sessionId, target -> Files.copy(source, target));
    }

    /**
     * 读取会话附件的字节：只允许读属于指定会话的文件。
     * <p>
     * 供 IM 侧把本轮工具产出的附件推回聊天窗口。会话校验放在这里，
     * 调用方不需要也不应该自己拼路径——路径解析与目录穿越校验只有这一个入口。
     *
     * @param fileId    附件ID
     * @param sessionId 会话ID
     * @return 文件字节
     * @throws IOException              读取失败
     * @throws IllegalArgumentException 附件不存在或不属于该会话
     */
    public byte[] readForSession(Long fileId, String sessionId) throws IOException {
        ChatAttachmentEntity entity = fileId == null ? null : attachmentRepository.findById(fileId).orElse(null);
        if (entity == null) {
            throw new IllegalArgumentException("附件不存在: " + fileId);
        }
        if (sessionId == null || !sessionId.equals(entity.getSessionId())) {
            throw new IllegalArgumentException("附件不属于当前会话: " + fileId);
        }
        Path path = PathSafety.resolveWithin(ruleProperties.getAttachmentPath(), entity.getStoragePath());
        return Files.readAllBytes(path);
    }

    /**
     * 会话附件的公开下载地址（带访问码），供只能发链接的通道使用。
     * <p>
     * 访问码仍有效时复用；过期或已吊销时重新分配，避免发出去的链接打不开。
     * 会话校验与 {@link #readForSession} 一致。
     */
    public String accessUrlFor(Long fileId, String sessionId) {
        ChatAttachmentEntity entity = fileId == null ? null : attachmentRepository.findById(fileId).orElse(null);
        if (entity == null) {
            throw new IllegalArgumentException("附件不存在: " + fileId);
        }
        if (sessionId == null || !sessionId.equals(entity.getSessionId())) {
            throw new IllegalArgumentException("附件不属于当前会话: " + fileId);
        }
        if (!accessCodeService.usable(entity)) {
            accessCodeService.assign(entity);
            attachmentRepository.save(entity);
        }
        return fileAccessUrlHelper.buildAccessUrl(entity.getAccessCode());
    }

    @FunctionalInterface
    private interface TargetWriter {
        void write(Path target) throws Exception;
    }

    private ChatAttachmentEntity saveGeneratedFile(String fileName, String mimeType, String sessionId,
                                                   TargetWriter writer) throws Exception {
        String sanitized = FileNameUtil.sanitize(fileName);
        String unique = uniqueName(sessionId, sanitized);
        String uuid = UUID.randomUUID().toString().replace("-", "");
        String storageKey = uuid + "_" + unique;
        String dateDir = LocalDate.now().format(DateTimeFormatter.BASIC_ISO_DATE);
        Path chatDir = Paths.get(ruleProperties.getAttachmentPath(), "chat", dateDir);
        Files.createDirectories(chatDir);
        Path targetPath = chatDir.resolve(storageKey);
        writer.write(targetPath);

        String relativePath = "chat/" + dateDir + "/" + storageKey;

        ChatAttachmentEntity entity = new ChatAttachmentEntity();
        entity.setSessionId(sessionId);
        entity.setOwnerId(attachmentAccessService.ownerForSession(sessionId));
        entity.setOriginalName(unique);
        entity.setStoragePath(relativePath);
        entity.setMimeType(mimeType);
        entity.setFileSize(Files.size(targetPath));
        accessCodeService.assign(entity);
        return attachmentRepository.save(entity);
    }

    private String getHeader(ResponseEntity<Resource> resp, String name) {
        if (resp.getHeaders() == null) return null;
        for (var entry : resp.getHeaders().entrySet()) {
            if (entry.getKey() != null && entry.getKey().equalsIgnoreCase(name)) {
                return entry.getValue() != null && !entry.getValue().isEmpty() ? entry.getValue().get(0) : null;
            }
        }
        return null;
    }

    private String abbreviate(String s) {
        if (s == null) return "";
        return s.length() <= 120 ? s : s.substring(0, 120) + "...";
    }

    private static final class DownloadedFile {
        byte[] data;
        String mimeType;
        /** 响应 Content-Disposition 中的文件名，可为空 */
        String sourceName;
    }
}
