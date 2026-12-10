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

import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 会话轮次互斥：同一会话同时只允许一轮对话，入站消息与主动推送共用这把锁。
 * <p>
 * 不用 {@code SessionLocks}：那是 1024 个分片的短临界区锁，为「会话保存」这类毫秒级写入设计；
 * 智能助手一轮要跑几分钟，抱着分片锁会把哈希撞上的无关会话一起拖停。
 * 这里按会话精确建锁，并带陈旧判定——进程内异常留下的占位不能永久封住会话。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
@Component
@Slf4j
public class ConversationTurnGuard {

    private final Map<String, Long> running = new ConcurrentHashMap<>();

    /**
     * 尝试占用会话。
     *
     * @param conversationKey 会话键
     * @param staleAfterMillis 占位超过该时长视为泄漏，允许接管
     * @return 占用成功返回 true；已有轮次在跑返回 false
     */
    public boolean tryAcquire(String conversationKey, long staleAfterMillis) {
        long now = System.currentTimeMillis();
        Long previous = running.putIfAbsent(conversationKey, now);
        if (previous == null) {
            return true;
        }
        if (now - previous > staleAfterMillis) {
            log.warn("会话轮次占位已陈旧，强制接管: conversation={}, heldMs={}", conversationKey, now - previous);
            running.put(conversationKey, now);
            return true;
        }
        return false;
    }

    public void release(String conversationKey) {
        running.remove(conversationKey);
    }

    public boolean isRunning(String conversationKey) {
        return running.containsKey(conversationKey);
    }

    public int runningCount() {
        return running.size();
    }
}
