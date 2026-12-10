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

import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 会话事件观察者注册表。进程内生效，重启后由调用方按需重新挂载。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
@Slf4j
@Component
public class AgentXEventObserverRegistry {

    private final Map<String, AgentXEventObserver> observers = new ConcurrentHashMap<>();

    /** 同会话后注册者覆盖前者，覆盖前通知旧观察者关闭。 */
    public void register(String sessionId, AgentXEventObserver observer) {
        if (sessionId == null || observer == null) {
            return;
        }
        AgentXEventObserver previous = observers.put(sessionId, observer);
        if (previous != null && previous != observer) {
            closeQuietly(previous);
        }
    }

    /** 只有当前注册的观察者才能注销，避免旧实例误删新订阅。 */
    public void unregister(String sessionId, AgentXEventObserver observer) {
        if (sessionId == null || observer == null) {
            return;
        }
        if (observers.remove(sessionId, observer)) {
            closeQuietly(observer);
        }
    }

    public boolean has(String sessionId) {
        return sessionId != null && observers.containsKey(sessionId);
    }

    public void dispatch(AgentXEventRecord record) {
        if (record == null || record.sessionId() == null) {
            return;
        }
        AgentXEventObserver observer = observers.get(record.sessionId());
        if (observer == null) {
            return;
        }
        try {
            observer.onEvent(record);
        } catch (Exception e) {
            log.warn("AgentX 会话事件观察者处理失败: sessionId={}, type={}, error={}",
                    record.sessionId(), record.type(), e.getMessage(), e);
        }
    }

    private void closeQuietly(AgentXEventObserver observer) {
        try {
            observer.onClosed();
        } catch (Exception e) {
            log.debug("AgentX 会话事件观察者关闭异常: {}", e.getMessage());
        }
    }
}
