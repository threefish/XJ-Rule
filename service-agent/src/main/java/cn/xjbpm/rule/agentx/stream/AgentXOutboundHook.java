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
package cn.xjbpm.rule.agentx.stream;

import cn.xjbpm.rule.repository.entity.AgentXSessionEntity;

/**
 * 外部出口挂载点：定时触发与恢复运行时，会话可能已经没有在线观察者（IM 回调已结束、
 * 进程重启过），由实现方按需补一个推送出口。
 * <p>
 * 实现方必须自行判重并吞掉全部异常：出口不可用不能影响回合运行。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
public interface AgentXOutboundHook {

    /** @param turnId 已建立、即将运行的轮次 */
    void attachIfAbsent(AgentXSessionEntity session, String turnId);
}
