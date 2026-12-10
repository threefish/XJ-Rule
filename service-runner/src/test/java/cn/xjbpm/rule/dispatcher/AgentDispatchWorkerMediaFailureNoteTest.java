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

package cn.xjbpm.rule.dispatcher;

import cn.xjbpm.rule.channel.ChannelInboundMediaService;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 入站媒体失败提示：原因和处理办法必须进入本轮提示词并转述给聊天用户。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
class AgentDispatchWorkerMediaFailureNoteTest {

    @Test
    void failureReasonAndFixPathReachTheConversation() {
        String reason = "钉钉媒体下载地址获取失败: HTTP 403, code=Forbidden.AccessDenied.IpNotInWhiteList"
                + "。处理办法：在钉钉开放平台「应用开发 → 企业内部应用 → 你的应用 → 开发管理/安全设置 → "
                + "服务器出口 IP（IP 白名单）」把错误信息中的 request ip 加入白名单；不需要白名单时也可以直接关闭";

        String note = AgentDispatchWorker.describeMediaFailures(List.of(
                new ChannelInboundMediaService.MediaFailure("图片", reason)));

        assertThat(note)
                .contains("1 个媒体下载失败")
                .contains("图片：" + reason)
                .contains("把原因中给出的处理办法一并告诉用户");
    }

    @Test
    void aFailureWithoutReasonStillNamesTheMediaType() {
        String note = AgentDispatchWorker.describeMediaFailures(List.of(
                new ChannelInboundMediaService.MediaFailure("文件", null)));

        assertThat(note).contains("文件").doesNotContain("文件：");
    }
}
