/**
 * Copyright 2025 threefish.
 * <p>
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 * <p>
 * http://www.apache.org/licenses/LICENSE-2.0
 */
package cn.xjbpm.rule.utils;

import cn.xjbpm.rule.constant.FileTypes;
import lombok.experimental.UtilityClass;

import java.util.HashMap;
import java.util.Map;

/**
 * MIME 与扩展名互查的统一映射，聊天附件注册与文件下载共用，避免各处维护私有表
 *
 * @author 黄川 huchuc@vip.qq.com
 */
@UtilityClass
public class FileMimeTypes {

    public static final String JSON = "application/json";
    public static final String TEXT_PLAIN = "text/plain";
    public static final String TEXT_CSV = "text/csv";
    public static final String TEXT_HTML = "text/html";
    public static final String TEXT_MARKDOWN = "text/markdown";
    public static final String PDF = "application/pdf";
    public static final String OCTET_STREAM = "application/octet-stream";
    public static final String IMAGE_JPEG = "image/jpeg";
    public static final String IMAGE_PNG = "image/png";
    public static final String IMAGE_GIF = "image/gif";
    public static final String IMAGE_WEBP = "image/webp";
    public static final String IMAGE_PREFIX = "image/";
    public static final String TEXT_XML = "text/xml";
    public static final String ZIP = "application/zip";
    public static final String DOCX = "application/vnd.openxmlformats-officedocument.wordprocessingml.document";
    public static final String XLSX = "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet";
    public static final String PPTX = "application/vnd.openxmlformats-officedocument.presentationml.presentation";

    private static final Map<String, String> MIME_TO_EXT = new HashMap<>();
    private static final Map<String, String> EXT_TO_MIME = new HashMap<>();

    static {
        put(IMAGE_PNG, FileTypes.PNG);
        put(IMAGE_JPEG, FileTypes.JPG);
        put(IMAGE_JPEG, FileTypes.JPEG);
        put(IMAGE_GIF, FileTypes.GIF);
        put(IMAGE_WEBP, FileTypes.WEBP);
        put("image/bmp", FileTypes.BMP);
        put("image/svg+xml", FileTypes.SVG);
        put("image/tiff", "tiff");
        put("image/tiff", "tif");
        put(PDF, FileTypes.PDF);
        put(ZIP, "zip");
        put("application/vnd.rar", "rar");
        put("application/x-7z-compressed", "7z");
        put("application/gzip", "gz");
        put("application/x-tar", "tar");
        put(XLSX, FileTypes.XLSX);
        put(DOCX, FileTypes.DOCX);
        put(PPTX, FileTypes.PPTX);
        put("application/msword", "doc");
        put(TEXT_PLAIN, FileTypes.TXT);
        put(TEXT_MARKDOWN, FileTypes.MD);
        put(TEXT_CSV, FileTypes.CSV);
        put(TEXT_HTML, FileTypes.HTML);
        put(TEXT_HTML, FileTypes.HTM);
        put("text/css", FileTypes.CSS);
        put("application/javascript", FileTypes.JS);
        put(JSON, FileTypes.JSON);
        put("application/xml", FileTypes.XML);
        put(TEXT_XML, FileTypes.XML);
        put("audio/mpeg", FileTypes.MP3);
        put("audio/wav", FileTypes.WAV);
        put("audio/ogg", FileTypes.OGG);
        put("audio/flac", "flac");
        put("audio/mp4", "m4a");
        put("video/mp4", FileTypes.MP4);
        put("video/webm", FileTypes.WEBM);
        put("video/x-msvideo", "avi");
        put("video/x-matroska", "mkv");
        put("font/woff", FileTypes.WOFF);
        put("font/woff2", "woff2");
        put("font/ttf", "ttf");
    }

    private static void put(String mime, String ext) {
        MIME_TO_EXT.put(mime, ext);
        EXT_TO_MIME.put(ext, mime);
    }

    /** 扩展名 → MIME，未知返回 application/octet-stream */
    public String mimeOf(String extension) {
        if (extension == null || extension.isBlank()) {
            return OCTET_STREAM;
        }
        return EXT_TO_MIME.getOrDefault(extension.toLowerCase(), OCTET_STREAM);
    }

    /** MIME → 扩展名（不含点，忽略参数段），未知返回空串 */
    public String extensionOf(String mimeType) {
        if (mimeType == null || mimeType.isBlank()) {
            return "";
        }
        int semicolon = mimeType.indexOf(';');
        String ct = semicolon > 0 ? mimeType.substring(0, semicolon).trim() : mimeType.trim();
        return MIME_TO_EXT.getOrDefault(ct.toLowerCase(), "");
    }
}
