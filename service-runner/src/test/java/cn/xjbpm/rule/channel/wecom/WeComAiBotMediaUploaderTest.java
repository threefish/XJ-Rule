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

package cn.xjbpm.rule.channel.wecom;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 素材上传的分片算术与回执判定：init → chunk × N → finish。
 * <p>
 * 常量与字段名来自官方 {@code @wecom/aibot-node-sdk} 的实现，用例验证的是我们算得对、
 * 认得出错误；真实网络行为仍需企微账号联调。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
class WeComAiBotMediaUploaderTest {

    private final List<String> cmds = new ArrayList<>();
    private final List<Map<String, Object>> bodies = new ArrayList<>();
    private final Map<String, Map<String, Object>> acks = new HashMap<>();

    @BeforeEach
    void setUp() {
        acks.put(WeComAiBotFrames.CMD_UPLOAD_MEDIA_INIT, Map.of("upload_id", "up_1"));
        acks.put(WeComAiBotFrames.CMD_UPLOAD_MEDIA_CHUNK, Map.of());
        acks.put(WeComAiBotFrames.CMD_UPLOAD_MEDIA_FINISH, Map.of("media_id", "media_1"));
    }

    @Test
    void singleChunkUploadReturnsTheMediaId() {
        byte[] data = "hello".getBytes(StandardCharsets.UTF_8);

        String mediaId = uploader().upload(WeComAiBotFrames.MEDIA_TYPE_FILE, "a.txt", data);

        assertThat(mediaId).isEqualTo("media_1");
        assertThat(cmds).containsExactly(WeComAiBotFrames.CMD_UPLOAD_MEDIA_INIT,
                WeComAiBotFrames.CMD_UPLOAD_MEDIA_CHUNK, WeComAiBotFrames.CMD_UPLOAD_MEDIA_FINISH);
        assertThat(bodies.get(0)).containsEntry("type", "file")
                .containsEntry("filename", "a.txt")
                .containsEntry("total_size", 5L)
                .containsEntry("total_chunks", 1)
                // hello 的 MD5，服务端用它校验整文件
                .containsEntry("md5", "5d41402abc4b2a76b9719d911017c592");
        assertThat(bodies.get(1)).containsEntry("upload_id", "up_1").containsEntry("chunk_index", 0);
        assertThat(new String(Base64.getDecoder().decode(String.valueOf(bodies.get(1).get("base64_data"))),
                StandardCharsets.UTF_8)).isEqualTo("hello");
        assertThat(bodies.get(2)).containsEntry("upload_id", "up_1");
    }

    @Test
    void payloadLargerThanOneChunkIsSplitAt512KbWithZeroBasedIndexes() {
        byte[] data = new byte[WeComAiBotMediaUploader.CHUNK_SIZE_BYTES * 2 + 10];

        uploader().upload(WeComAiBotFrames.MEDIA_TYPE_FILE, "big.bin", data);

        assertThat(bodies.get(0)).containsEntry("total_chunks", 3)
                .containsEntry("total_size", (long) data.length);
        assertThat(chunkIndexes()).containsExactly(0, 1, 2);
        List<Integer> sizes = decodedChunkSizes();
        assertThat(sizes).containsExactly(WeComAiBotMediaUploader.CHUNK_SIZE_BYTES,
                WeComAiBotMediaUploader.CHUNK_SIZE_BYTES, 10);
    }

    @Test
    void oversizedMediaIsRejectedBeforeAnyFrameIsSent() {
        byte[] tooBig = new byte[(int) WeComAiBotMediaUploader.MAX_IMAGE_BYTES + 1];

        assertThatThrownBy(() -> uploader().upload(WeComAiBotFrames.MEDIA_TYPE_IMAGE, "huge.png", tooBig))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("过大");
        assertThat(cmds).isEmpty();
    }

    @Test
    void anAckErrcodeFailsTheUploadWithTheStepName() {
        WeComAiBotMediaUploader failing = new WeComAiBotMediaUploader((cmd, body, timeout) -> {
            cmds.add(cmd);
            return CompletableFuture.completedFuture(new WeComAiBotFrames.Frame(cmd, "r",
                    Map.of("errcode", 40001, "errmsg", "bad request"), "{}"));
        });

        assertThatThrownBy(() -> failing.upload(WeComAiBotFrames.MEDIA_TYPE_IMAGE, "a.png", new byte[]{1}))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining(WeComAiBotFrames.CMD_UPLOAD_MEDIA_INIT)
                .hasMessageContaining("40001");
        assertThat(cmds).containsExactly(WeComAiBotFrames.CMD_UPLOAD_MEDIA_INIT);
    }

    @Test
    void unknownMediaTypeIsRejected() {
        assertThatThrownBy(() -> uploader().upload("voice", "a.amr", new byte[]{1}))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("voice");
    }

    @Test
    void limitsFollowTheChannelSpecificCaps() {
        assertThat(WeComAiBotMediaUploader.withinLimit("image", WeComAiBotMediaUploader.MAX_IMAGE_BYTES)).isTrue();
        assertThat(WeComAiBotMediaUploader.withinLimit("image", WeComAiBotMediaUploader.MAX_IMAGE_BYTES + 1)).isFalse();
        // 图片类型按文件发送时享受文件上限
        assertThat(WeComAiBotMediaUploader.withinLimit("file", WeComAiBotMediaUploader.MAX_FILE_BYTES)).isTrue();
        assertThat(WeComAiBotMediaUploader.withinLimit("file", WeComAiBotMediaUploader.MAX_FILE_BYTES + 1)).isFalse();
        assertThat(WeComAiBotMediaUploader.withinLimit("file", 0)).isFalse();
    }

    private WeComAiBotMediaUploader uploader() {
        return new WeComAiBotMediaUploader((cmd, body, timeout) -> {
            cmds.add(cmd);
            bodies.add(body);
            return CompletableFuture.completedFuture(
                    new WeComAiBotFrames.Frame(cmd, "r", acks.getOrDefault(cmd, Map.of()), "{}"));
        });
    }

    private List<Integer> chunkIndexes() {
        List<Integer> indexes = new ArrayList<>();
        for (int i = 0; i < cmds.size(); i++) {
            if (WeComAiBotFrames.CMD_UPLOAD_MEDIA_CHUNK.equals(cmds.get(i))) {
                indexes.add((Integer) bodies.get(i).get("chunk_index"));
            }
        }
        return indexes;
    }

    private List<Integer> decodedChunkSizes() {
        List<Integer> sizes = new ArrayList<>();
        for (int i = 0; i < cmds.size(); i++) {
            if (WeComAiBotFrames.CMD_UPLOAD_MEDIA_CHUNK.equals(cmds.get(i))) {
                sizes.add(Base64.getDecoder().decode(String.valueOf(bodies.get(i).get("base64_data"))).length);
            }
        }
        return sizes;
    }
}
