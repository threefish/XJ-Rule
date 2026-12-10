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

import cn.xjbpm.rule.common.utils.JsonUtils;
import cn.xjbpm.rule.properties.WeChatProperties;
import cn.xjbpm.rule.security.EgressPolicy;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.lang.reflect.Field;
import java.net.http.HttpClient;
import java.net.http.HttpHeaders;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.concurrent.Flow;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class WeChatILinkApiMediaTest {

    private static final String BASE_URL = "https://ilinkai.weixin.qq.com";

    @Mock
    private EgressPolicy egressPolicy;
    @Mock
    private HttpClient httpClient;
    @Mock
    private HttpResponse<String> jsonResponse;
    @Mock
    private HttpResponse<byte[]> cdnResponse;

    private WeChatILinkApi api;

    @BeforeEach
    void setUp() throws Exception {
        api = new WeChatILinkApi(new WeChatProperties(), egressPolicy);
        Field field = WeChatILinkApi.class.getDeclaredField("httpClient");
        field.setAccessible(true);
        field.set(api, httpClient);
    }

    @Test
    void malformedResponseDoesNotKeepSensitiveSourceAsItsCause() throws Exception {
        when(httpClient.send(any(HttpRequest.class), any(HttpResponse.BodyHandler.class))).thenReturn(jsonResponse);
        when(jsonResponse.statusCode()).thenReturn(200);
        when(jsonResponse.body()).thenReturn("{\"bot_token\":\"sensitive-token\",\"msgs\":[");

        assertThatThrownBy(() -> api.getUpdates(BASE_URL, "bot-token", "", 10_000))
                .isInstanceOf(WeChatApiException.class)
                .hasMessage("微信接口响应无法解析")
                .satisfies(error -> assertThat(error.getCause()).isNull());
    }

    @Test
    void uploadUrlAndMediaMessagesUseTheExpectedProtocolFields() throws Exception {
        when(httpClient.send(any(HttpRequest.class), any(HttpResponse.BodyHandler.class))).thenReturn(jsonResponse);
        when(jsonResponse.statusCode()).thenReturn(200);
        when(jsonResponse.body()).thenReturn("{\"ret\":0,\"upload_full_url\":\"https://cdn.example/upload\"}");

        WeChatILinkApi.UploadUrl upload = api.getUploadUrl(BASE_URL, "token", "a".repeat(32), 1,
                "wx-user", 7, "d41d8cd98f00b204e9800998ecf8427e", 16, "b".repeat(32));
        assertThat(upload.uploadFullUrl()).isEqualTo("https://cdn.example/upload");

        when(jsonResponse.body()).thenReturn("{\"ret\":0}");
        api.sendMedia(BASE_URL, "token", "wx-user", "ctx", true, "photo.png",
                new WeChatILinkApi.UploadedMedia("download-param", "aes-key", 7, 16));
        api.sendMedia(BASE_URL, "token", "wx-user", "ctx", false, "report.pdf",
                new WeChatILinkApi.UploadedMedia("download-param", "aes-key", 7, 16));

        ArgumentCaptor<HttpRequest> requests = ArgumentCaptor.forClass(HttpRequest.class);
        verify(httpClient, times(3)).send(requests.capture(), any(HttpResponse.BodyHandler.class));
        Map<String, Object> uploadBody = JsonUtils.json2Obj(body(requests.getAllValues().get(0)), Map.class);
        assertThat(uploadBody).containsEntry("filekey", "a".repeat(32))
                .containsEntry("media_type", 1)
                .containsEntry("to_user_id", "wx-user")
                .containsEntry("rawsize", 7)
                .containsEntry("filesize", 16)
                .containsEntry("no_need_thumb", true)
                .containsEntry("aeskey", "b".repeat(32));
        Map<String, Object> image = onlyItem(requests.getAllValues().get(1));
        assertThat(image).containsEntry("type", 2);
        Map<?, ?> imageItem = (Map<?, ?>) image.get("image_item");
        assertThat(imageItem.get("mid_size")).isEqualTo(16);
        assertThat(((Map<?, ?>) imageItem.get("media")).get("encrypt_type")).isEqualTo(1);
        Map<String, Object> file = onlyItem(requests.getAllValues().get(2));
        assertThat(file).containsEntry("type", 4);
        Map<?, ?> fileItem = (Map<?, ?>) file.get("file_item");
        assertThat(fileItem.get("file_name")).isEqualTo("report.pdf");
        assertThat(fileItem.get("len")).isEqualTo("7");
    }

    @Test
    void missingCdnDownloadParameterIsRetriedThreeTimes() throws Exception {
        when(httpClient.send(any(HttpRequest.class), any(HttpResponse.BodyHandler.class))).thenReturn(cdnResponse);
        when(cdnResponse.statusCode()).thenReturn(200);
        when(cdnResponse.headers()).thenReturn(HttpHeaders.of(Map.of(), (a, b) -> true));

        assertThatThrownBy(() -> api.uploadToCdn(
                new WeChatILinkApi.UploadUrl("https://cdn.example/upload", null),
                "https://cdn.example/c2c", "a".repeat(32), new byte[16], new byte[]{1, 2, 3}))
                .isInstanceOf(java.io.IOException.class)
                .hasMessageContaining("x-encrypted-param");

        verify(httpClient, times(3)).send(any(HttpRequest.class), any(HttpResponse.BodyHandler.class));
    }

    @Test
    void cdnClientErrorIsNotRetried() throws Exception {
        when(httpClient.send(any(HttpRequest.class), any(HttpResponse.BodyHandler.class))).thenReturn(cdnResponse);
        when(cdnResponse.statusCode()).thenReturn(403);

        assertThatThrownBy(() -> api.uploadToCdn(
                new WeChatILinkApi.UploadUrl("https://cdn.example/upload", null),
                "https://cdn.example/c2c", "a".repeat(32), new byte[16], new byte[]{1, 2, 3}))
                .isInstanceOf(WeChatApiException.class)
                .hasMessageContaining("403");

        verify(httpClient).send(any(HttpRequest.class), any(HttpResponse.BodyHandler.class));
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> onlyItem(HttpRequest request) {
        Map<String, Object> body = JsonUtils.json2Obj(body(request), Map.class);
        Map<String, Object> msg = (Map<String, Object>) body.get("msg");
        return ((java.util.List<Map<String, Object>>) msg.get("item_list")).get(0);
    }

    private String body(HttpRequest request) {
        StringBuilder result = new StringBuilder();
        request.bodyPublisher().orElseThrow().subscribe(new Flow.Subscriber<ByteBuffer>() {
            @Override
            public void onSubscribe(Flow.Subscription subscription) {
                subscription.request(Long.MAX_VALUE);
            }

            @Override
            public void onNext(ByteBuffer item) {
                result.append(StandardCharsets.UTF_8.decode(item));
            }

            @Override
            public void onError(Throwable throwable) {
                throw new IllegalStateException(throwable);
            }

            @Override
            public void onComplete() {
            }
        });
        return result.toString();
    }
}
