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

import cn.xjbpm.rule.consumer.ProcessMessageHelper;
import lombok.AllArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Component;

/**
 * 消息分发异步执行器。
 * <p>
 * 独立成 Bean，确保 {@code @Async} 经过 Spring 代理生效（同一 Bean 内自调用会退化为同步）。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
@Slf4j
@Component
@AllArgsConstructor
public class MessageDispatchWorker {

    private final ProcessMessageHelper processMessageHelper;

    /**
     * 触发单个流程执行
     *
     * @param ruleFlowKey  规则流标识
     * @param message      消息内容
     * @param connectionId 来源连接ID（仅用于日志）
     */
    @Async
    public void execute(String ruleFlowKey, String message, Long connectionId) {
        if (ruleFlowKey == null) {
            log.warn("流程标识为空，跳过分发");
            return;
        }
        log.info("触发流程执行: connectionId={}, ruleFlowKey={}", connectionId, ruleFlowKey);
        processMessageHelper.processMessage(ruleFlowKey, message);
    }
}
