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

import lombok.experimental.UtilityClass;
import org.springframework.util.StringUtils;

import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 文件名工具：上传文件名清洗与扩展名提取
 *
 * @author 黄川 huchuc@vip.qq.com
 */
@UtilityClass
public class FileNameUtil {

    private static final Pattern FILENAME_PATTERN = Pattern.compile(
            "filename\\s*=\\s*\"?([^\";]+)\"?", Pattern.CASE_INSENSITIVE);
    private static final Pattern FILENAME_EXT_PATTERN = Pattern.compile(
            "filename\\*\\s*=\\s*(?:UTF-8|utf-8)''(.+)", Pattern.CASE_INSENSITIVE);

    /** 从 Content-Disposition 头解析文件名，支持 filename*=UTF-8'' 转义形式，解析不出返回空串 */
    public String fromContentDisposition(String disposition) {
        if (!StringUtils.hasText(disposition)) {
            return "";
        }
        Matcher extMatcher = FILENAME_EXT_PATTERN.matcher(disposition);
        if (extMatcher.find()) {
            try {
                String decoded = URLDecoder.decode(extMatcher.group(1), StandardCharsets.UTF_8);
                if (StringUtils.hasText(decoded)) {
                    return decoded.trim();
                }
            } catch (Exception ignored) {
            }
        }
        Matcher matcher = FILENAME_PATTERN.matcher(disposition);
        if (matcher.find()) {
            String name = matcher.group(1).trim();
            if (StringUtils.hasText(name)) {
                try {
                    return URLDecoder.decode(name, StandardCharsets.UTF_8).trim();
                } catch (Exception e) {
                    return name;
                }
            }
        }
        return "";
    }

    /**
     * 只保留字母、数字、点、下划线、短横线与中文，其余替换为下划线，避免路径分隔符与非法字符进入磁盘名
     */
    public String sanitize(String fileName) {
        if (!StringUtils.hasText(fileName)) {
            return "";
        }
        return fileName.trim().replaceAll("[^a-zA-Z0-9._\\-\\u4e00-\\u9fff]", "_");
    }

    /**
     * 小写扩展名（不含点），无扩展名返回空串
     */
    public String extension(String fileName) {
        if (!StringUtils.hasText(fileName)) {
            return "";
        }
        String name = fileName;
        int slash = Math.max(name.lastIndexOf('/'), name.lastIndexOf('\\'));
        if (slash >= 0) {
            name = name.substring(slash + 1);
        }
        int dot = name.lastIndexOf('.');
        if (dot < 0 || dot == name.length() - 1) {
            return "";
        }
        return name.substring(dot + 1).toLowerCase();
    }

    /**
     * 去掉扩展名后的文件名主体
     */
    public String baseName(String fileName) {
        if (!StringUtils.hasText(fileName)) {
            return "";
        }
        int dot = fileName.lastIndexOf('.');
        return dot <= 0 ? fileName : fileName.substring(0, dot);
    }
}
