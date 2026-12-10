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

import cn.xjbpm.rule.properties.SiteProperties;
import org.junit.jupiter.api.Test;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 图片处理：解码前的尺寸/像素上限
 */
class SiteImageProcessorTest {

    private SiteImageProcessor processor(long maxPixels) {
        SiteProperties properties = new SiteProperties();
        properties.setMaxImagePixels(maxPixels);
        return new SiteImageProcessor(properties);
    }

    private byte[] png(int width, int height) throws IOException {
        BufferedImage image = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ImageIO.write(image, "png", out);
        return out.toByteArray();
    }

    @Test
    void oversizedPixelsAreStoredAsIs() throws IOException {
        byte[] original = png(10, 10);
        ImageOptions options = new ImageOptions();
        options.setMaxWidth(5);

        byte[] result = processor(50).process(original, "png", options, 85);

        assertThat(result).isSameAs(original);
    }

    @Test
    void imageWithinLimitIsResized() throws IOException {
        byte[] original = png(10, 10);
        ImageOptions options = new ImageOptions();
        options.setMaxWidth(5);

        byte[] result = processor(10_000).process(original, "png", options, 85);

        assertThat(result).isNotSameAs(original);
        BufferedImage processed = ImageIO.read(new ByteArrayInputStream(result));
        assertThat(processed.getWidth()).isEqualTo(5);
        assertThat(processed.getHeight()).isEqualTo(5);
    }

    @Test
    void nonPositiveLimitDisablesPixelGuard() throws IOException {
        byte[] original = png(10, 10);
        ImageOptions options = new ImageOptions();
        options.setMaxWidth(5);

        byte[] result = processor(0).process(original, "png", options, 85);

        assertThat(ImageIO.read(new ByteArrayInputStream(result)).getWidth()).isEqualTo(5);
    }

    @Test
    void brokenImageIsStoredAsIs() {
        byte[] garbage = new byte[]{1, 2, 3, 4, 5};
        ImageOptions options = new ImageOptions();
        options.setMaxWidth(5);

        assertThat(processor(10_000).process(garbage, "png", options, 85)).isSameAs(garbage);
    }
}
