/**
 * Copyright 2025 threefish.
 * <p>
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 * <p>
 * http://www.apache.org/licenses/LICENSE-2.0
 */

package cn.xjbpm.rule.channel.wechat;

import cn.xjbpm.rule.channel.ChannelReplyPort.MediaSource;
import cn.xjbpm.rule.properties.WeChatProperties;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.util.HexFormat;
import java.util.Locale;

/**
 * 微信媒体出站编排：读取 → 申请上传地址 → 加密上传 → 生成消息引用。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
@Component
@RequiredArgsConstructor
@Slf4j
public class WeChatMediaUploader {

    private final WeChatILinkApi iLinkApi;
    private final WeChatProperties properties;

    public WeChatILinkApi.UploadedMedia upload(String baseUrl, String token, String toUserId,
                                                String mimeType, MediaSource source)
            throws IOException, InterruptedException {
        boolean image = mimeType != null && mimeType.toLowerCase(Locale.ROOT).startsWith("image/");
        byte[] plaintext;
        try {
            plaintext = source.read();
        } catch (Exception e) {
            throw new IOException("读取待发送媒体失败", e);
        }
        if (plaintext == null || plaintext.length == 0) {
            throw new IOException("待发送媒体内容为空");
        }
        long limit = image ? properties.getMaxImageBytes() : properties.getMaxFileBytes();
        if (plaintext.length > limit) {
            throw new IOException("媒体超过大小限制 " + (limit / 1024 / 1024) + "MB");
        }
        byte[] key = WeChatMediaCrypto.randomKey();
        long ciphertextSize = WeChatMediaCrypto.paddedSize(plaintext.length);
        String filekey = WeChatMediaCrypto.randomHex(16);
        WeChatILinkApi.UploadUrl uploadUrl = iLinkApi.getUploadUrl(baseUrl, token, filekey,
                image ? 1 : 3, toUserId, plaintext.length, WeChatMediaCrypto.md5Hex(plaintext),
                ciphertextSize, HexFormat.of().formatHex(key));
        String encryptedParam = iLinkApi.uploadToCdn(uploadUrl, properties.getCdnBaseUrl(), filekey, key, plaintext);
        log.info("微信媒体上传完成: type={}, size={}", image ? "image" : "file", plaintext.length);
        return new WeChatILinkApi.UploadedMedia(encryptedParam, WeChatMediaCrypto.mediaAesKey(key),
                plaintext.length, ciphertextSize);
    }
}
