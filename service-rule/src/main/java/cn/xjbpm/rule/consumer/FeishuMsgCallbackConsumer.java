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

import cn.xjbpm.rule.common.utils.JsonUtils;
import cn.xjbpm.rule.dispatcher.MessageDispatcher;
import lombok.extern.slf4j.Slf4j;

import java.util.Map;

/**
 * 飞书消息回调消费者
 * 消息交由 MessageDispatcher 按连接下的路由分发
 *
 * @author 黄川 huchuc@vip.qq.com
 */
@Slf4j
public class FeishuMsgCallbackConsumer {

    private final Long connectionId;
    private final MessageDispatcher messageDispatcher;

    public FeishuMsgCallbackConsumer(Long connectionId, MessageDispatcher messageDispatcher) {
        this.connectionId = connectionId;
        this.messageDispatcher = messageDispatcher;
    }

    /**
     * 处理飞书消息回调
     *
     * @param request 回调请求数据
     */
    public void handleCallback(Map<String, Object> request) {
        try {
            String message = JsonUtils.obj2Json(request);
            log.info("飞书收到消息: connectionId={}", connectionId);
            messageDispatcher.dispatch(connectionId, message);
        } catch (Exception e) {
            log.error("处理飞书消息失败: connectionId={}, error={}", connectionId, e.getMessage(), e);
        }
    }
}
