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
package cn.xjbpm.rule.consumer;

import cn.xjbpm.rule.channel.ChannelInboundRouter;
import cn.xjbpm.rule.channel.InboundMessage;
import cn.xjbpm.rule.channel.dingtalk.DingTalkImChannelAdapter;
import cn.xjbpm.rule.channel.dingtalk.DingTalkMediaResolver;
import cn.xjbpm.rule.common.utils.JsonUtils;
import com.dingtalk.open.app.api.callback.OpenDingTalkCallbackListener;
import lombok.extern.slf4j.Slf4j;

import java.util.Map;

/**
 * 钉钉消息回调消费者。
 * <p>
 * 回调体先归一化成 {@link InboundMessage}，再交给通道入站入口：规则流仍以原始 JSON 作为流程变量，
 * 智能助手目标则复用企微同一套会话、身份绑定与轮次互斥。回复地址是本条回调下发的 sessionWebhook。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
@Slf4j
public class DingtalkMsgCallbackConsumer implements OpenDingTalkCallbackListener<Map, Map> {

    private final Long connectionId;
    private final ChannelInboundRouter inboundRouter;
    private final String clientId;
    private final String clientSecret;
    private final DingTalkMediaResolver mediaResolver;

    public DingtalkMsgCallbackConsumer(Long connectionId, ChannelInboundRouter inboundRouter,
                                       String clientId, String clientSecret,
                                       DingTalkMediaResolver mediaResolver) {
        this.connectionId = connectionId;
        this.inboundRouter = inboundRouter;
        this.clientId = clientId;
        this.clientSecret = clientSecret;
        this.mediaResolver = mediaResolver;
    }

    @Override
    public Map execute(Map request) {
        try {
            log.info("钉钉收到消息: connectionId={}, message={}", connectionId, JsonUtils.obj2Json(request));
            InboundMessage message = DingTalkImChannelAdapter.toInbound(connectionId, request,
                    mediaResolver == null ? null
                            : (robotCode, downloadCode) -> mediaResolver.downloadUrl(
                            clientId, clientSecret, robotCode, downloadCode));
            if (message != null) {
                log.info("钉钉入站消息: connectionId={}, conversation={}, msgId={}, msgtype={}, media={}",
                        connectionId, message.conversation().key(), message.messageId(), message.msgType(),
                        message.media().size());
                inboundRouter.route(message);
            }
        } catch (Exception e) {
            log.error("处理钉钉消息失败: connectionId={}, error={}", connectionId, e.getMessage(), e);
        }
        return request;
    }
}
