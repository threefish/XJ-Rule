/**
 * Copyright 2025 threefish.
 * <p>
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 * <p>
 * http://www.apache.org/licenses/LICENSE-2.0
 * <p>
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package cn.xjbpm.rule.channel;

import cn.xjbpm.rule.channel.wechat.WeChatMediaCrypto;
import cn.xjbpm.rule.repository.entity.ChatAttachmentEntity;
import cn.xjbpm.rule.service.ChatFileAttachmentService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.core.io.Resource;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Supplier;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

/**
 * 入站媒体降级：单个媒体坏掉只该少一份附件，不该让整轮回答失败。
 * <p>
 * 下载走注入的内存流，不触碰真实网络；这里守的是下载/解密/限额三条失败路径，
 * 以及失败之后其余媒体仍然继续登记。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
@ExtendWith(MockitoExtension.class)
class ChannelInboundMediaServiceTest {

    private static final String SESSION_ID = "im-session";
    private static final String IMAGE_URL = "https://down.example/img";
    private static final String FILE_URL = "https://down.example/file";
    private static final long IMAGE_MAX_BYTES = 10L * 1024 * 1024;

    @Mock
    private ChatFileAttachmentService attachmentService;

    private final Map<String, Supplier<InputStream>> streams = new HashMap<>();
    private final Map<String, String> contentTypes = new HashMap<>();
    private final List<String> requested = new ArrayList<>();

    private ChannelInboundMediaService service;

    @BeforeEach
    void setUp() throws Exception {
        lenient().when(attachmentService.saveGeneratedFile(anyString(), anyString(), any(byte[].class), anyString()))
                .thenAnswer(invocation -> {
                    ChatAttachmentEntity entity = new ChatAttachmentEntity();
                    entity.setId(1L);
                    entity.setOriginalName(invocation.getArgument(0));
                    entity.setMimeType(invocation.getArgument(1));
                    entity.setFileSize((long) ((byte[]) invocation.getArgument(2)).length);
                    return entity;
                });
        service = new ChannelInboundMediaService(attachmentService, (url, handler) -> {
            requested.add(url);
            Supplier<InputStream> stream = streams.get(url);
            if (stream == null) {
                throw new IllegalStateException("HTTP 连接或超时异常");
            }
            handler.accept(stream.get(), response(contentTypes.get(url)));
        });
    }

    @Test
    void aMediaWithoutAesKeyIsTreatedAsPlainContent() {
        // aeskey 在协议里是可选的；没有它说明通道没有加密，按原样登记而不是判失败
        serve(IMAGE_URL, "plain-image".getBytes(StandardCharsets.UTF_8), "image/png");

        ChannelInboundMediaService.ResolvedMedia result = service.register(SESSION_ID,
                List.of(new InboundMedia("image", IMAGE_URL, null)));

        assertThat(result.failures()).isEmpty();
        assertThat(result.attachments()).hasSize(1);
        assertThat(result.attachments().get(0).mimeType()).isEqualTo("image/png");
    }

    @Test
    void aBrokenAesKeyDegradesOnlyThatMedia() throws Exception {
        serve(IMAGE_URL, new byte[32], "image/png");

        ChannelInboundMediaService.ResolvedMedia result = service.register(SESSION_ID,
                List.of(new InboundMedia("image", IMAGE_URL, "not-a-valid-key")));

        assertThat(result.failures()).extracting(ChannelInboundMediaService.MediaFailure::type)
                .containsExactly("图片");
        assertThat(result.failures().get(0).reason()).isNotBlank();
        assertThat(result.attachments()).isEmpty();
        verify(attachmentService, never())
                .saveGeneratedFile(anyString(), anyString(), any(byte[].class), anyString());
    }

    @Test
    void oneFailedDownloadDoesNotDropTheNextMedia() {
        // IMAGE_URL 没有登记流，等价于下载失败/超时
        serve(FILE_URL, "report".getBytes(StandardCharsets.UTF_8), "application/pdf");

        ChannelInboundMediaService.ResolvedMedia result = service.register(SESSION_ID,
                List.of(new InboundMedia("image", IMAGE_URL, null),
                        new InboundMedia("file", FILE_URL, null)));

        assertThat(result.failures()).extracting(ChannelInboundMediaService.MediaFailure::type)
                .containsExactly("图片");
        assertThat(result.attachments()).hasSize(1);
        assertThat(requested).containsExactly(IMAGE_URL, FILE_URL);
    }

    @Test
    void anOversizedMediaStopsReadingAtTheLimit() throws Exception {
        long totalBytes = 40L * 1024 * 1024;
        AtomicLong consumed = new AtomicLong();
        streams.put(IMAGE_URL, () -> new GeneratedStream(totalBytes, consumed));
        contentTypes.put(IMAGE_URL, "image/png");

        ChannelInboundMediaService.ResolvedMedia result = service.register(SESSION_ID,
                List.of(new InboundMedia("image", IMAGE_URL, null)));

        assertThat(result.failures()).extracting(ChannelInboundMediaService.MediaFailure::type)
                .containsExactly("图片");
        assertThat(consumed.get()).isLessThan(totalBytes);
        // 读到超过上限的那一块就停，不会为了验证超限把 40MB 全读进内存
        assertThat(consumed.get()).isLessThanOrEqualTo(IMAGE_MAX_BYTES + 8192);
        verify(attachmentService, never())
                .saveGeneratedFile(anyString(), anyString(), any(byte[].class), anyString());
    }

    @Test
    void aDeferredUrlIsResolvedOnlyWhenDownloading() {
        // 钉钉这类通道要先用 downloadCode 换链接：换链发生在下载时，而不是构造消息时
        serve(IMAGE_URL, "plain-image".getBytes(StandardCharsets.UTF_8), "image/png");
        AtomicLong resolutions = new AtomicLong();

        ChannelInboundMediaService.ResolvedMedia result = service.register(SESSION_ID,
                List.of(new InboundMedia("image", null, null, null, () -> {
                    resolutions.incrementAndGet();
                    return IMAGE_URL;
                })));

        assertThat(result.failures()).isEmpty();
        assertThat(result.attachments()).hasSize(1);
        assertThat(resolutions.get()).isEqualTo(1);
        assertThat(requested).containsExactly(IMAGE_URL);
    }

    @Test
    void theChannelFileNameWinsOverTheTemporaryUrlName() {
        // 钉钉临时链接本身没有扩展名，原始文件名必须用于命名与 MIME 推断
        serve(FILE_URL, "report".getBytes(StandardCharsets.UTF_8), "application/octet-stream");

        ChannelInboundMediaService.ResolvedMedia result = service.register(SESSION_ID,
                List.of(new InboundMedia("file", FILE_URL, null, "订单报表.pdf", null)));

        assertThat(result.failures()).isEmpty();
        assertThat(result.attachments()).hasSize(1);
        assertThat(result.attachments().get(0).originalName()).isEqualTo("订单报表.pdf");
        assertThat(result.attachments().get(0).mimeType()).isEqualTo("application/pdf");
    }

    @Test
    void wechatEcbMediaIsDecryptedBeforeItIsRegistered() throws Exception {
        byte[] plaintext = "微信图片内容".getBytes(StandardCharsets.UTF_8);
        byte[] key = WeChatMediaCrypto.randomKey();
        serve(IMAGE_URL, WeChatMediaCrypto.encrypt(plaintext, key), "image/png");

        ChannelInboundMediaService.ResolvedMedia result = service.register(SESSION_ID,
                List.of(new InboundMedia("image", IMAGE_URL, java.util.HexFormat.of().formatHex(key), null, null,
                        InboundMedia.CryptoAlgorithm.WECHAT_AES_ECB)));

        assertThat(result.failures()).isEmpty();
        assertThat(result.attachments()).hasSize(1);
        assertThat(result.attachments().get(0).fileSize()).isEqualTo(plaintext.length);
    }

    @Test
    void encryptedPlaintextExactlyAtTheLimitIsNotRejectedForPadding() throws Exception {
        byte[] plaintext = new byte[(int) IMAGE_MAX_BYTES];
        byte[] key = WeChatMediaCrypto.randomKey();
        serve(IMAGE_URL, WeChatMediaCrypto.encrypt(plaintext, key), "image/png");

        ChannelInboundMediaService.ResolvedMedia result = service.register(SESSION_ID,
                List.of(new InboundMedia("image", IMAGE_URL, WeChatMediaCrypto.mediaAesKey(key), null, null,
                        InboundMedia.CryptoAlgorithm.WECHAT_AES_ECB)));

        assertThat(result.failures()).isEmpty();
        assertThat(result.attachments().get(0).fileSize()).isEqualTo(IMAGE_MAX_BYTES);
    }

    @Test
    void ciphertextPaddingAllowanceDoesNotLetOversizedPlaintextThrough() throws Exception {
        byte[] plaintext = new byte[(int) IMAGE_MAX_BYTES + 1];
        byte[] key = WeChatMediaCrypto.randomKey();
        serve(IMAGE_URL, WeChatMediaCrypto.encrypt(plaintext, key), "image/png");

        ChannelInboundMediaService.ResolvedMedia result = service.register(SESSION_ID,
                List.of(new InboundMedia("image", IMAGE_URL, java.util.HexFormat.of().formatHex(key), null, null,
                        InboundMedia.CryptoAlgorithm.WECHAT_AES_ECB)));

        assertThat(result.attachments()).isEmpty();
        assertThat(result.failures()).hasSize(1);
        assertThat(result.failures().get(0).reason()).contains("10MB");
        verify(attachmentService, never())
                .saveGeneratedFile(anyString(), anyString(), any(byte[].class), anyString());
    }

    @Test
    void insecureMediaUrlIsRejectedBeforeDownloading() throws Exception {
        ChannelInboundMediaService.ResolvedMedia result = service.register(SESSION_ID,
                List.of(new InboundMedia("image", "http://down.example/img", null)));

        assertThat(result.attachments()).isEmpty();
        assertThat(result.failures()).hasSize(1);
        assertThat(result.failures().get(0).reason()).contains("媒体下载失败");
        assertThat(requested).isEmpty();
        verify(attachmentService, never())
                .saveGeneratedFile(anyString(), anyString(), any(byte[].class), anyString());
    }

    @Test
    void onlyTheFirstFiveMediaAreDownloadedAndRegistered() throws Exception {
        List<InboundMedia> media = new ArrayList<>();
        List<String> expectedUrls = new ArrayList<>();
        for (int i = 0; i < 6; i++) {
            String url = "https://down.example/img-" + i;
            serve(url, ("image-" + i).getBytes(StandardCharsets.UTF_8), "image/png");
            media.add(new InboundMedia("image", url, null));
            if (i < 5) {
                expectedUrls.add(url);
            }
        }

        ChannelInboundMediaService.ResolvedMedia result = service.register(SESSION_ID, media);

        assertThat(result.attachments()).hasSize(5);
        assertThat(result.failures()).hasSize(1);
        assertThat(result.failures().get(0).reason()).contains("其余 1 个未处理");
        assertThat(requested).containsExactlyElementsOf(expectedUrls);
        verify(attachmentService, times(5))
                .saveGeneratedFile(anyString(), anyString(), any(byte[].class), anyString());
    }

    private void serve(String url, byte[] data, String contentType) {
        streams.put(url, () -> new ByteArrayInputStream(data));
        contentTypes.put(url, contentType);
    }

    private ResponseEntity<Resource> response(String contentType) {
        HttpHeaders headers = new HttpHeaders();
        if (contentType != null) {
            headers.set(HttpHeaders.CONTENT_TYPE, contentType);
        }
        return new ResponseEntity<>(headers, HttpStatus.OK);
    }

    /**
     * 无限接近真实下载的流：按块产出，够大才能验证「超限即停」。
     */
    private static final class GeneratedStream extends InputStream {

        private long remaining;
        private final AtomicLong consumed;

        private GeneratedStream(long totalBytes, AtomicLong consumed) {
            this.remaining = totalBytes;
            this.consumed = consumed;
        }

        @Override
        public int read() {
            if (remaining <= 0) {
                return -1;
            }
            remaining--;
            consumed.incrementAndGet();
            return 0;
        }

        @Override
        public int read(byte[] buffer, int offset, int length) {
            if (remaining <= 0) {
                return -1;
            }
            int size = (int) Math.min(length, remaining);
            Arrays.fill(buffer, offset, offset + size, (byte) 0);
            remaining -= size;
            consumed.addAndGet(size);
            return size;
        }
    }
}
