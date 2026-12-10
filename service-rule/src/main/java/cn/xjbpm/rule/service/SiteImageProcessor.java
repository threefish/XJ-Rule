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

import cn.xjbpm.rule.constant.FileTypes;
import cn.xjbpm.rule.properties.SiteProperties;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import javax.imageio.IIOImage;
import javax.imageio.ImageIO;
import javax.imageio.ImageReader;
import javax.imageio.ImageWriteParam;
import javax.imageio.ImageWriter;
import javax.imageio.stream.ImageInputStream;
import javax.imageio.stream.ImageOutputStream;
import java.awt.*;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.Iterator;
import java.util.Set;

/**
 * 图片处理组件，使用纯 JDK ImageIO + Graphics2D 实现缩放、裁剪、压缩。
 * <p>
 * GIF/ICO/SVG 不做处理直接返回原始字节（GIF 会丢动画帧、ICO 是特殊容器格式、SVG 是矢量）。
 * WebP 标准 JDK 不支持读写，ImageIO.read() 返回 null 时跳过处理原样存储。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class SiteImageProcessor {

    private static final Set<String> PASSTHROUGH_EXTENSIONS = Set.of(FileTypes.GIF, FileTypes.ICO, FileTypes.SVG);
    private static final int DEFAULT_QUALITY = 85;

    private final SiteProperties siteProperties;

    /**
     * 处理图片。对 gif/ico/svg/webp 等无法或不宜处理的格式直接返回原始字节。
     *
     * @param bytes          原始图片字节
     * @param extension      文件扩展名（小写，不含点）
     * @param options        处理选项（为 null 或 noOp 时不处理）
     * @param defaultQuality 默认压缩质量（1-100）
     * @return 处理后的字节
     */
    public byte[] process(byte[] bytes, String extension, ImageOptions options, int defaultQuality) {
        if (PASSTHROUGH_EXTENSIONS.contains(extension)) {
            return bytes;
        }
        if (options == null || options.isNoOp()) {
            return bytes;
        }

        // 先只读文件头拿尺寸：几 KB 的 PNG 也能声明上亿像素，解码后按 4 字节/像素吃堆，
        // 直接 ImageIO.read 等于把内存交给上传方控制
        ImageSize size = readSize(bytes);
        if (size != null) {
            long pixels = (long) size.width * size.height;
            long limit = siteProperties.getMaxImagePixels();
            if (size.width <= 0 || size.height <= 0 || (limit > 0 && pixels > limit)) {
                log.warn("图片尺寸 {}x{} 超出处理上限（{} 像素），跳过缩放/压缩原样存储",
                        size.width, size.height, limit);
                return bytes;
            }
        }

        BufferedImage image;
        try {
            image = ImageIO.read(new ByteArrayInputStream(bytes));
        } catch (IOException e) {
            log.warn("图片读取失败，原样存储: {}", e.getMessage());
            return bytes;
        }
        if (image == null) {
            log.warn("ImageIO 不支持该图片格式（{}），原样存储", extension);
            return bytes;
        }

        int originalWidth = image.getWidth();
        int originalHeight = image.getHeight();
        String mode = options.effectiveResizeMode();
        int maxW = options.getMaxWidth() != null && options.getMaxWidth() > 0 ? options.getMaxWidth() : originalWidth;
        int maxH = options.getMaxHeight() != null && options.getMaxHeight() > 0 ? options.getMaxHeight() : originalHeight;

        BufferedImage result = switch (mode) {
            case "cover" -> resizeCover(image, originalWidth, originalHeight, maxW, maxH);
            case "contain" -> resizeContain(image, originalWidth, originalHeight, maxW, maxH);
            default -> resizeFit(image, originalWidth, originalHeight, maxW, maxH);
        };

        String outFormat = resolveOutputFormat(extension, options.getOutputFormat());
        int quality = options.getQuality() != null ? options.getQuality() : defaultQuality;
        if (quality <= 0) {
            quality = DEFAULT_QUALITY;
        }

        try {
            return encodeImage(result, outFormat, quality);
        } catch (IOException e) {
            log.warn("图片编码失败（format={}），返回原图: {}", outFormat, e.getMessage());
            return bytes;
        }
    }

    /**
     * 只解文件头读宽高，失败返回 null（交给后续 ImageIO.read 决定是否原样存储）
     */
    private ImageSize readSize(byte[] bytes) {
        try (ImageInputStream input = ImageIO.createImageInputStream(new ByteArrayInputStream(bytes))) {
            if (input == null) {
                return null;
            }
            Iterator<ImageReader> readers = ImageIO.getImageReaders(input);
            if (!readers.hasNext()) {
                return null;
            }
            ImageReader reader = readers.next();
            try {
                reader.setInput(input, true, true);
                return new ImageSize(reader.getWidth(0), reader.getHeight(0));
            } finally {
                reader.dispose();
            }
        } catch (IOException | RuntimeException e) {
            log.debug("图片头解析失败，跳过尺寸预检: {}", e.getMessage());
            return null;
        }
    }

    private record ImageSize(int width, int height) {
    }

    /**
     * fit：等比缩小到 maxWidth × maxHeight 以内，不放大
     */
    private BufferedImage resizeFit(BufferedImage src, int srcW, int srcH, int maxW, int maxH) {
        double scaleX = (double) maxW / srcW;
        double scaleY = (double) maxH / srcH;
        double scale = Math.min(scaleX, scaleY);
        if (scale >= 1.0) {
            return src;
        }
        int targetW = (int) Math.round(srcW * scale);
        int targetH = (int) Math.round(srcH * scale);
        return drawScaled(src, targetW, targetH);
    }

    /**
     * cover：等比缩放使图片完全覆盖目标区域，然后居中裁剪
     */
    private BufferedImage resizeCover(BufferedImage src, int srcW, int srcH, int maxW, int maxH) {
        double scaleX = (double) maxW / srcW;
        double scaleY = (double) maxH / srcH;
        double scale = Math.max(scaleX, scaleY);
        if (scale >= 1.0 && srcW <= maxW && srcH <= maxH) {
            return src;
        }
        int scaledW = (int) Math.round(srcW * scale);
        int scaledH = (int) Math.round(srcH * scale);
        BufferedImage scaled = drawScaled(src, scaledW, scaledH);
        int cropX = Math.max(0, (scaledW - maxW) / 2);
        int cropY = Math.max(0, (scaledH - maxH) / 2);
        int cropW = Math.min(maxW, scaledW - cropX);
        int cropH = Math.min(maxH, scaledH - cropY);
        if (cropX == 0 && cropY == 0 && cropW == scaledW && cropH == scaledH) {
            return scaled;
        }
        return scaled.getSubimage(cropX, cropY, cropW, cropH);
    }

    /**
     * contain：等比适配到目标区域内，空白区域填透明（PNG）或白色（JPEG）
     */
    private BufferedImage resizeContain(BufferedImage src, int srcW, int srcH, int maxW, int maxH) {
        double scaleX = (double) maxW / srcW;
        double scaleY = (double) maxH / srcH;
        double scale = Math.min(scaleX, scaleY);
        if (scale >= 1.0 && srcW <= maxW && srcH <= maxH) {
            return src;
        }
        int scaledW = (int) Math.round(srcW * scale);
        int scaledH = (int) Math.round(srcH * scale);
        BufferedImage canvas = new BufferedImage(maxW, maxH, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = canvas.createGraphics();
        g.setColor(Color.WHITE);
        g.fillRect(0, 0, maxW, maxH);
        int offsetX = (maxW - scaledW) / 2;
        int offsetY = (maxH - scaledH) / 2;
        g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
        g.drawImage(src, offsetX, offsetY, scaledW, scaledH, null);
        g.dispose();
        return canvas;
    }

    private BufferedImage drawScaled(BufferedImage src, int targetW, int targetH) {
        BufferedImage result = new BufferedImage(targetW, targetH, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = result.createGraphics();
        g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
        g.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY);
        g.drawImage(src, 0, 0, targetW, targetH, null);
        g.dispose();
        return result;
    }

    private byte[] encodeImage(BufferedImage image, String format, int quality) throws IOException {
        ByteArrayOutputStream baos = new ByteArrayOutputStream();

        if (FileTypes.JPG.equalsIgnoreCase(format) || FileTypes.JPEG.equalsIgnoreCase(format)) {
            if (image.getType() != BufferedImage.TYPE_INT_RGB) {
                BufferedImage rgb = new BufferedImage(image.getWidth(), image.getHeight(), BufferedImage.TYPE_INT_RGB);
                Graphics2D g = rgb.createGraphics();
                g.setColor(Color.WHITE);
                g.fillRect(0, 0, rgb.getWidth(), rgb.getHeight());
                g.drawImage(image, 0, 0, null);
                g.dispose();
                image = rgb;
            }
            Iterator<ImageWriter> writers = ImageIO.getImageWritersByFormatName(FileTypes.JPEG);
            if (!writers.hasNext()) {
                throw new IOException("未找到 JPEG 编码器");
            }
            ImageWriter writer = writers.next();
            ImageWriteParam param = writer.getDefaultWriteParam();
            param.setCompressionMode(ImageWriteParam.MODE_EXPLICIT);
            param.setCompressionQuality(quality / 100f);
            try (ImageOutputStream ios = ImageIO.createImageOutputStream(baos)) {
                writer.setOutput(ios);
                writer.write(null, new IIOImage(image, null, null), param);
            } finally {
                writer.dispose();
            }
        } else {
            String ioFormat = FileTypes.PNG.equalsIgnoreCase(format) ? FileTypes.PNG : format;
            ImageIO.write(image, ioFormat, baos);
        }
        return baos.toByteArray();
    }

    private String resolveOutputFormat(String originalExtension, String requestedFormat) {
        if (requestedFormat != null && !requestedFormat.isBlank()) {
            return requestedFormat.toLowerCase().replace(FileTypes.JPEG, FileTypes.JPG);
        }
        if (FileTypes.JPG.equalsIgnoreCase(originalExtension) || FileTypes.JPEG.equalsIgnoreCase(originalExtension)) {
            return FileTypes.JPG;
        }
        return FileTypes.PNG;
    }
}
