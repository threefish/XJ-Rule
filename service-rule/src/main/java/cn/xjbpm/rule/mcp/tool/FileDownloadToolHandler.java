/**
 * Copyright 2025 threefish.
 * <p>
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 * <p>
 * http://www.apache.org/licenses/LICENSE-2.0
 */
package cn.xjbpm.rule.mcp.tool;

import cn.xjbpm.rule.common.utils.LogMaskUtils;
import cn.xjbpm.rule.common.utils.http.HttpCallResult;
import cn.xjbpm.rule.common.utils.http.HttpCallUtil;
import cn.xjbpm.rule.common.utils.http.HttpCallException;
import cn.xjbpm.rule.common.utils.http.TimeoutOptions;
import cn.xjbpm.rule.error.NotFoundException;
import cn.xjbpm.rule.mcp.converter.McpResponseConverter;
import cn.xjbpm.rule.properties.SiteProperties;
import cn.xjbpm.rule.repository.entity.ChatAttachmentEntity;
import cn.xjbpm.rule.repository.entity.SiteEntity;
import cn.xjbpm.rule.service.*;
import cn.xjbpm.rule.utils.FileNameUtil;
import cn.xjbpm.rule.utils.FileMimeTypes;
import cn.xjbpm.rule.vo.SiteVO;
import cn.xjbpm.rule.constant.HttpHeaders;
import io.modelcontextprotocol.server.McpSyncServerExchange;
import io.modelcontextprotocol.spec.McpSchema;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.core.io.Resource;
import org.springframework.http.HttpMethod;
import org.springframework.http.ResponseEntity;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 文件下载工具处理器
 * <p>
 * 从外部 URL 下载文件并保存到系统中。支持两种存储目标：
 * site 类型保存到站点文件目录，chat 类型保存为聊天附件。
 * 下载前进行安全校验（SSRF 防护、文件大小限制、扩展名白名单）。
 */
@Slf4j
@RequiredArgsConstructor
public class FileDownloadToolHandler {

    private static final long CHAT_MAX_SIZE = 10 * 1024 * 1024;
    private static final int BUFFER_SIZE = 8192;

    private final SiteService siteService;
    private final SiteFileService siteFileService;
    private final ChatFileAttachmentService chatFileAttachmentService;
    private final AttachmentAccessService attachmentAccessService;
    private final FileAccessUrlHelper fileAccessUrlHelper;
    private final SiteProperties siteProperties;

    /**
     * 从外部 URL 下载文件并保存
     */
    public McpSchema.CallToolResult downloadFile(McpSyncServerExchange exchange, Map<String, Object> args) {
        try {
            String url = McpResponseConverter.getStringParam(args, "url");
            if (url == null || url.isBlank()) {
                return McpResponseConverter.error("缺少必填参数 url");
            }
            String type = McpResponseConverter.getStringParam(args, "type");
            if (type == null || type.isBlank()) {
                return McpResponseConverter.error("缺少必填参数 type");
            }
            if (!"site".equals(type) && !"chat".equals(type)) {
                return McpResponseConverter.error("type 必须为 site 或 chat");
            }

            String siteKey = null;
            String filePath = null;
            if ("site".equals(type)) {
                siteKey = McpResponseConverter.getStringParam(args, "siteKey");
                filePath = McpResponseConverter.getStringParam(args, "filePath");
                if (siteKey == null || siteKey.isBlank()) {
                    return McpResponseConverter.error("type=site 时 siteKey 为必填");
                }
                if (filePath == null || filePath.isBlank()) {
                    return McpResponseConverter.error("type=site 时 filePath 为必填");
                }
            }

            if ("chat".equals(type)) {
                String sessionId = SessionContext.getSessionId();
                if (sessionId == null || sessionId.isBlank()) {
                    return McpResponseConverter.error("无法验证会话，拒绝保存文件");
                }
                try {
                    attachmentAccessService.requireOwnerForSession(sessionId);
                } catch (NotFoundException e) {
                    return McpResponseConverter.error("无权访问当前会话");
                }
            }

            Long maxFileSizeParam = McpResponseConverter.getLongParam(args, "maxFileSize");
            String allowedFormatsParam = McpResponseConverter.getStringParam(args, "allowedFormats");
            String fileNameOverride = McpResponseConverter.getStringParam(args, "fileName");

            Set<String> allowedFormats = null;
            if (allowedFormatsParam != null && !allowedFormatsParam.isBlank()) {
                allowedFormats = new HashSet<>();
                for (String fmt : allowedFormatsParam.split(",")) {
                    String trimmed = fmt.trim().toLowerCase();
                    if (!trimmed.isEmpty()) {
                        allowedFormats.add(trimmed);
                    }
                }
                if (allowedFormats.isEmpty()) {
                    allowedFormats = null;
                }
            }

            String preExtension = extractExtensionFromUrl(url);
            if (allowedFormats != null && !preExtension.isEmpty() && !allowedFormats.contains(preExtension)) {
                return McpResponseConverter.error("URL 文件类型 " + preExtension + " 不在允许列表中: " + allowedFormatsParam);
            }

            long systemMaxSize = "chat".equals(type) ? CHAT_MAX_SIZE : resolveSiteMaxSize(filePath);
            long effectiveMaxSize = maxFileSizeParam != null ? Math.min(maxFileSizeParam, systemMaxSize) : systemMaxSize;

            log.info("download_file: url={}, type={}, maxFileSize={}", LogMaskUtils.maskUrl(url), type, effectiveMaxSize);

            Map<String, String> headers = new HashMap<>();
            headers.put("User-Agent", "Mozilla/5.0 (compatible; RuleEngine/1.0)");

            DownloadResult downloadResult = doDownload(url, headers, effectiveMaxSize, allowedFormats, preExtension);

            if (!downloadResult.httpResult.is2xx()) {
                return McpResponseConverter.error("HTTP 请求失败，状态码: " + downloadResult.httpResult.getStatusCode());
            }

            if (downloadResult.data == null || downloadResult.data.length == 0) {
                return McpResponseConverter.error("下载内容为空");
            }

            String finalFileName = fileNameOverride;
            if (finalFileName == null || finalFileName.isBlank()) {
                finalFileName = downloadResult.fileName;
            }
            if ((finalFileName == null || finalFileName.isBlank()) && !downloadResult.extension.isEmpty()) {
                finalFileName = "download_" + System.currentTimeMillis() + "." + downloadResult.extension;
            }
            if (finalFileName == null || finalFileName.isBlank()) {
                finalFileName = "download_" + System.currentTimeMillis();
            }

            String extension = FileNameUtil.extension(finalFileName);
            String mimeType = downloadResult.mimeType;

            if ("chat".equals(type)) {
                return saveAsChatAttachment(finalFileName, mimeType, downloadResult.data, extension);
            } else {
                return saveAsSiteFile(siteKey, filePath, downloadResult.data, mimeType);
            }

        } catch (HttpCallException e) {
            Throwable cause = e.getCause();
            if (cause instanceof FileSizeExceededException || cause instanceof FileFormatException) {
                return McpResponseConverter.error(cause.getMessage());
            }
            log.error("download_file HTTP 异常: url={}", LogMaskUtils.maskUrl(String.valueOf(args.get("url"))), e);
            return McpResponseConverter.error("下载异常: " + e.getMessage());
        } catch (SecurityException e) {
            return McpResponseConverter.error(e.getMessage());
        } catch (IllegalArgumentException e) {
            return McpResponseConverter.error(e.getMessage());
        } catch (Exception e) {
            log.error("download_file 异常: url={}", LogMaskUtils.maskUrl(String.valueOf(args.get("url"))), e);
            return McpResponseConverter.error(e);
        }
    }

    private DownloadResult doDownload(String url, Map<String, String> headers,
                                       long maxSize, Set<String> allowedFormats,
                                       String preExtension) {
        DownloadResult result = new DownloadResult();
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        final String[] extractedFileName = {null};
        final String[] extractedMimeType = {null};

        HttpCallResult httpResult = HttpCallUtil.executeStreaming(
                HttpMethod.GET, url, null, headers, null, TimeoutOptions.SLOW,
                (InputStream inputStream, ResponseEntity<Resource> resp) -> {
                    try {
                        String contentLengthStr = getHeader(resp, "Content-Length");
                        if (contentLengthStr != null) {
                            try {
                                long contentLength = Long.parseLong(contentLengthStr);
                                if (contentLength > maxSize) {
                                    throw new FileSizeExceededException(
                                            "文件大小 " + formatSize(contentLength) + " 超过限制 " + formatSize(maxSize));
                                }
                            } catch (NumberFormatException ignored) {
                            }
                        }

                        String fileName = extractFileNameFromResponse(resp, url);
                        extractedFileName[0] = fileName;

                        String contentType = getHeader(resp, HttpHeaders.CONTENT_TYPE);
                        if (contentType != null) {
                            int semicolon = contentType.indexOf(';');
                            extractedMimeType[0] = semicolon > 0 ? contentType.substring(0, semicolon).trim() : contentType.trim();
                        }

                        String respExtension = "";
                        if (extractedFileName[0] != null) {
                            respExtension = FileNameUtil.extension(extractedFileName[0]);
                        }
                        if (respExtension.isEmpty() && extractedMimeType[0] != null) {
                            respExtension = FileMimeTypes.extensionOf(extractedMimeType[0]);
                        }
                        if (respExtension.isEmpty()) {
                            respExtension = preExtension;
                        }

                        if (allowedFormats != null && !respExtension.isEmpty() && !allowedFormats.contains(respExtension)) {
                            throw new FileFormatException(
                                    "文件类型 " + respExtension + " 不在允许列表中: " + String.join(",", allowedFormats));
                        }

                        byte[] buffer = new byte[BUFFER_SIZE];
                        int bytesRead;
                        long totalRead = 0;
                        while ((bytesRead = inputStream.read(buffer)) != -1) {
                            totalRead += bytesRead;
                            if (totalRead > maxSize) {
                                throw new FileSizeExceededException(
                                        "下载过程中文件大小超过限制 " + formatSize(maxSize) + "，已中止");
                            }
                            baos.write(buffer, 0, bytesRead);
                        }

                        log.info("download_file 下载完成: size={}, fileName={}, mimeType={}",
                                totalRead, extractedFileName[0], extractedMimeType[0]);

                    } catch (FileSizeExceededException | FileFormatException e) {
                        throw e;
                    } catch (RuntimeException e) {
                        throw e;
                    } catch (Exception e) {
                        throw new RuntimeException("下载处理异常: " + e.getMessage(), e);
                    }
                });

        result.httpResult = httpResult;
        result.data = baos.toByteArray();
        result.fileName = extractedFileName[0];
        result.mimeType = extractedMimeType[0];

        String ext = "";
        if (result.fileName != null) {
            ext = FileNameUtil.extension(result.fileName);
        }
        if (ext.isEmpty() && result.mimeType != null) {
            ext = FileMimeTypes.extensionOf(result.mimeType);
        }
        if (ext.isEmpty()) {
            ext = preExtension;
        }
        result.extension = ext;

        return result;
    }

    private McpSchema.CallToolResult saveAsChatAttachment(String fileName, String mimeType,
                                                           byte[] data, String extension) {
        try {
            String sessionId = SessionContext.getSessionId();
            if (mimeType == null || mimeType.isBlank()) {
                mimeType = guessMimeType(extension);
            }
            ChatAttachmentEntity entity = chatFileAttachmentService.saveGeneratedFile(
                    fileName, mimeType, data, sessionId);

            String downloadUrl = fileAccessUrlHelper.buildAccessUrl(entity.getAccessCode());

            log.info("download_file 保存为聊天附件: id={}, name={}, size={}", entity.getId(), fileName, data.length);

            Map<String, Object> result = new LinkedHashMap<>();
            result.put("fileId", entity.getId());
            result.put("fileName", entity.getOriginalName());
            result.put("mimeType", entity.getMimeType());
            result.put("fileSize", entity.getFileSize());
            result.put("accessCode", entity.getAccessCode());
            result.put("downloadUrl", downloadUrl);
            return McpResponseConverter.success(result);

        } catch (Exception e) {
            log.error("保存聊天附件异常", e);
            return McpResponseConverter.error("保存附件失败: " + e.getMessage());
        }
    }

    private McpSchema.CallToolResult saveAsSiteFile(String siteKey, String filePath,
                                                     byte[] data, String mimeType) {
        try {
            SiteEntity site = siteService.findByKey(siteKey.trim())
                    .orElseThrow(() -> new IllegalArgumentException(
                            "站点不存在: " + siteKey + "，用 list_sites 核对站点标识"));
            String owner = UserContext.getUsername();
            if (owner == null || !owner.equals(site.getOwnerId())) {
                throw new IllegalArgumentException(
                        "站点不存在: " + siteKey + "，用 list_sites 核对站点标识");
            }

            SiteVO.FileItem item = siteFileService.writeBinary(site, filePath.trim(), data, null);

            String fileUrl = fileAccessUrlHelper.buildSiteUrl(siteKey) + filePath.trim();

            log.info("download_file 保存到站点: siteKey={}, path={}, size={}", siteKey, filePath, data.length);

            Map<String, Object> result = new LinkedHashMap<>();
            result.put("siteKey", siteKey);
            result.put("filePath", item.getPath());
            result.put("fileSize", item.getSize());
            result.put("fileUrl", fileUrl);
            return McpResponseConverter.success(result);

        } catch (IllegalArgumentException e) {
            return McpResponseConverter.error(e.getMessage());
        } catch (Exception e) {
            log.error("保存站点文件异常", e);
            return McpResponseConverter.error("保存站点文件失败: " + e.getMessage());
        }
    }

    private long resolveSiteMaxSize(String filePath) {
        String ext = FileNameUtil.extension(filePath != null ? filePath : "");
        if (ext.isEmpty()) {
            return (long) siteProperties.getMaxFileSizeKb() * 1024;
        }
        SiteProperties.BinaryCategory category = siteProperties.binaryCategory(ext);
        if (category != null) {
            return (long) siteProperties.maxBinarySizeKb(ext) * 1024;
        }
        return (long) siteProperties.getMaxFileSizeKb() * 1024;
    }

    private String extractExtensionFromUrl(String urlStr) {
        try {
            String path = URI.create(urlStr).getPath();
            if (path != null && path.contains("/")) {
                String name = path.substring(path.lastIndexOf('/') + 1);
                if (!name.isBlank() && name.contains(".")) {
                    String query = URI.create(urlStr).getQuery();
                    String ext = FileNameUtil.extension(name);
                    return ext;
                }
            }
        } catch (Exception ignored) {
        }
        return "";
    }

    private String extractFileNameFromResponse(ResponseEntity<Resource> resp, String url) {
        if (resp.getHeaders() != null) {
            List<String> dispositions = resp.getHeaders().get("Content-Disposition");
            if (dispositions != null && !dispositions.isEmpty()) {
                String fileName = extractFromContentDisposition(dispositions.get(0));
                if (fileName != null) {
                    return fileName;
                }
            }
        }
        return extractFileNameFromUrl(url);
    }

    private String extractFromContentDisposition(String disposition) {
        return FileNameUtil.fromContentDisposition(disposition);
    }

    private String extractFileNameFromUrl(String url) {
        try {
            String path = URI.create(url).getPath();
            if (path != null && path.contains("/")) {
                String name = path.substring(path.lastIndexOf('/') + 1);
                if (!name.isBlank() && name.contains(".")) {
                    return URLDecoder.decode(name, StandardCharsets.UTF_8);
                }
            }
        } catch (Exception ignored) {
        }
        return null;
    }

    private String getHeader(ResponseEntity<Resource> resp, String name) {
        if (resp.getHeaders() == null) return null;
        for (var entry : resp.getHeaders().entrySet()) {
            if (entry.getKey() != null && entry.getKey().equalsIgnoreCase(name)) {
                return entry.getValue() != null && !entry.getValue().isEmpty()
                        ? entry.getValue().get(0) : null;
            }
        }
        return null;
    }

    private String guessMimeType(String extension) {
        return FileMimeTypes.mimeOf(extension);
    }

    private String formatSize(long bytes) {
        if (bytes < 1024) return bytes + " B";
        if (bytes < 1024 * 1024) return String.format("%.1f KB", bytes / 1024.0);
        return String.format("%.1f MB", bytes / (1024.0 * 1024));
    }

    private static class DownloadResult {
        HttpCallResult httpResult;
        byte[] data;
        String fileName;
        String mimeType;
        String extension;
    }

    private static class FileSizeExceededException extends RuntimeException {
        FileSizeExceededException(String message) {
            super(message);
        }
    }

    private static class FileFormatException extends RuntimeException {
        FileFormatException(String message) {
            super(message);
        }
    }
}
