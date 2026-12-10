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

/**
 * 会话内事件旁路观察者，供消息通道等进程内消费者订阅 AgentX 事件。
 * <p>
 * 回调运行在事件发布线程上，实现必须快速返回并自行吞掉异常；同一会话只保留一个观察者。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
public interface AgentXEventObserver {

    void onEvent(AgentXEventRecord record);

    /** 被替换或注销时回调，便于释放资源；不得抛异常。 */
    default void onClosed() {
    }
}
