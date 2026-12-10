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
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.HexFormat;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class WeChatMediaUploaderTest {

    private static final String BASE_URL = "https://ilinkai.weixin.qq.com";
    private static final String TOKEN = "token";
    private static final String USER = "wx-user";

    @Mock
    private WeChatILinkApi api;
    @Mock
    private MediaSource source;

    private WeChatProperties properties;
    private WeChatMediaUploader uploader;

    @BeforeEach
    void setUp() {
        properties = new WeChatProperties();
        uploader = new WeChatMediaUploader(api, properties);
    }

    @Test
    void imageUploadUsesPlaintextHashAndPaddedSize() throws Exception {
        byte[] data = "png-data".getBytes(StandardCharsets.UTF_8);
        when(source.read()).thenReturn(data);
        when(api.getUploadUrl(anyString(), anyString(), anyString(), eq(1), eq(USER), eq((long) data.length),
                eq(WeChatMediaCrypto.md5Hex(data)), eq(16L), anyString()))
                .thenReturn(new WeChatILinkApi.UploadUrl("https://cdn.example/upload", null));
        when(api.uploadToCdn(any(), eq(properties.getCdnBaseUrl()), anyString(), any(byte[].class), eq(data)))
                .thenReturn("download-param");

        WeChatILinkApi.UploadedMedia result = uploader.upload(BASE_URL, TOKEN, USER, "image/png", source);

        assertThat(result.encryptedQueryParam()).isEqualTo("download-param");
        assertThat(result.plaintextSize()).isEqualTo(data.length);
        assertThat(result.ciphertextSize()).isEqualTo(16);
        String keyHex = new String(Base64.getDecoder().decode(result.aesKey()), StandardCharsets.US_ASCII);
        assertThat(keyHex).matches("[0-9a-f]{32}");
        assertThat(HexFormat.of().parseHex(keyHex)).hasSize(16);
        ArgumentCaptor<String> filekey = ArgumentCaptor.forClass(String.class);
        verify(api).getUploadUrl(eq(BASE_URL), eq(TOKEN), filekey.capture(), eq(1), eq(USER), eq((long) data.length),
                eq(WeChatMediaCrypto.md5Hex(data)), eq(16L), anyString());
        assertThat(filekey.getValue()).matches("[0-9a-f]{32}");
    }

    @Test
    void nonImageUploadUsesFileMediaType() throws Exception {
        byte[] data = new byte[]{1, 2, 3, 4};
        when(source.read()).thenReturn(data);
        when(api.getUploadUrl(anyString(), anyString(), anyString(), eq(3), eq(USER), eq(4L),
                anyString(), eq(16L), anyString()))
                .thenReturn(new WeChatILinkApi.UploadUrl(null, "upload-param"));
        when(api.uploadToCdn(any(), anyString(), anyString(), any(byte[].class), eq(data)))
                .thenReturn("download-param");

        WeChatILinkApi.UploadedMedia result = uploader.upload(BASE_URL, TOKEN, USER, "application/pdf", source);

        assertThat(result.plaintextSize()).isEqualTo(4);
        verify(api).getUploadUrl(eq(BASE_URL), eq(TOKEN), anyString(), eq(3), eq(USER), eq(4L),
                anyString(), eq(16L), anyString());
    }

    @Test
    void actualBytesAboveTheDeclaredLimitAreRejectedBeforeUpload() throws Exception {
        properties.setMaxFileBytes(3);
        when(source.read()).thenReturn(new byte[]{1, 2, 3, 4});

        assertThatThrownBy(() -> uploader.upload(BASE_URL, TOKEN, USER, "application/pdf", source))
                .isInstanceOf(IOException.class)
                .hasMessageContaining("超过大小限制");

        verify(api, never()).getUploadUrl(anyString(), anyString(), anyString(), anyInt(), anyString(),
                anyLong(), anyString(), anyLong(), anyString());
    }

    @Test
    void aReadFailureIsReducedToASafeProtocolError() throws Exception {
        when(source.read()).thenThrow(new IllegalStateException("secret local path"));

        assertThatThrownBy(() -> uploader.upload(BASE_URL, TOKEN, USER, "application/pdf", source))
                .isInstanceOf(IOException.class)
                .hasMessage("读取待发送媒体失败")
                .hasCauseInstanceOf(IllegalStateException.class);
    }
}
