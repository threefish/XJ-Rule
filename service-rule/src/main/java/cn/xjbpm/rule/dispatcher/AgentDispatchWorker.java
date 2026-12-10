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

import cn.xjbpm.rule.channel.ChannelAgentTurnsPort;
import cn.xjbpm.rule.channel.ChannelInboundMediaService;
import cn.xjbpm.rule.channel.ChannelReplyPort;
import cn.xjbpm.rule.channel.ChannelTurnContext;
import cn.xjbpm.rule.channel.MediaFailureNotes;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.List;

/**
 * 入站路由的执行入口，实际跑在 service-agent 提供的轮次实现上。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
@Component
@RequiredArgsConstructor
public class AgentDispatchWorker {

    private final ChannelAgentTurnsPort turns;

    /**
     * 开一轮。本方法立刻返回：入站回调线程不能抱着长连接等几分钟。
     *
     * @param onFinish 轮次结束时执行的动作（释放会话轮次占位）；挂起时也会执行一次
     */
    public void start(ChannelTurnContext context, RouteSubscriber route, ChannelReplyPort port, Runnable onFinish) {
        turns.start(context, route, port, onFinish);
    }

    /** 通道侧停止：按会话直接取消。 */
    public void stopSession(String sessionId) {
        turns.stopSession(sessionId);
    }

    public boolean isBusy(String sessionId) {
        return turns.isBusy(sessionId);
    }

    static String describeMediaFailures(List<ChannelInboundMediaService.MediaFailure> failures) {
        return MediaFailureNotes.note(failures);
    }
}
