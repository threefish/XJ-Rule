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

import lombok.Data;

/**
 * 图片处理选项，由 AI 工具 write_site_file 的 imageOptions 参数传入
 */
@Data
public class ImageOptions {

    /** 最大输出宽度（px），0 或 null 表示不限 */
    private Integer maxWidth;

    /** 最大输出高度（px），0 或 null 表示不限 */
    private Integer maxHeight;

    /** 缩放模式：fit（等比适配）/ cover（填充裁剪）/ contain（适配留白） */
    private String resizeMode;

    /** JPEG/WebP 压缩质量（1-100），null 使用默认值 */
    private Integer quality;

    /** 强制输出格式（jpg/png/webp），null 保持原格式 */
    private String outputFormat;

    public boolean isNoOp() {
        return (maxWidth == null || maxWidth <= 0)
                && (maxHeight == null || maxHeight <= 0)
                && quality == null
                && outputFormat == null;
    }

    public String effectiveResizeMode() {
        return resizeMode == null || resizeMode.isBlank() ? "fit" : resizeMode.toLowerCase();
    }
}
