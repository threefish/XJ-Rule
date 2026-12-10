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

import cn.xjbpm.rule.agentx.AgentXException;
import cn.xjbpm.rule.agentx.config.AgentXProperties;
import cn.xjbpm.rule.service.config.SysConfigChangedEvent;
import io.agentscope.harness.agent.HarnessAgent;
import lombok.Getter;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Semaphore;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 运行占用登记：同一会话串行、实例级并发上限、可显式取消。
 * <p>
 * 框架把会话状态写在 {@code (userId, sessionId)} 维度，两个回合并行运行时后写入的状态会覆盖
 * 前一回合；因此新消息不抢占，必须先由前端调用停止或等待当前回合结束。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
@Slf4j
@Component
public class AgentXRunRegistry {

    private final Map<String, RunLease> runs = new ConcurrentHashMap<>();
    private final AgentXProperties properties;
    private final ResizableSemaphore globalSlots;

    public AgentXRunRegistry(AgentXProperties properties) {
        this.properties = properties;
        this.globalSlots = new ResizableSemaphore(Math.max(1, properties.getMaxConcurrentRuns()));
    }

    /** 并发上限变更：已运行轮次不打断，新容量立即生效。 */
    @EventListener
    public void onConfigChanged(SysConfigChangedEvent event) {
        if (!event.keys().contains("rule.agentx.max-concurrent-runs")) {
            return;
        }
        int target = Math.max(1, properties.getMaxConcurrentRuns());
        globalSlots.resize(target);
        log.info("AgentX 全局并发上限变更: maxConcurrentRuns={}", target);
    }

    /** 占用会话槽位；被占用或实例已满时抛业务异常。 */
    public RunLease acquire(String sessionId, String ownerId, String turnId) {
        RunLease lease = new RunLease(sessionId, ownerId, turnId);
        RunLease existing = runs.putIfAbsent(sessionId, lease);
        if (existing != null) {
            throw new AgentXException(AgentXException.CODE_BUSY, "当前会话正在运行，请先停止或等待完成");
        }
        if (!globalSlots.tryAcquire()) {
            runs.remove(sessionId, lease);
            throw new AgentXException(AgentXException.CODE_GLOBAL_BUSY, "智能助手繁忙，请稍后重试");
        }
        return lease;
    }

    public RunLease find(String sessionId) {
        return runs.get(sessionId);
    }

    public boolean isRunning(String sessionId) {
        return runs.containsKey(sessionId);
    }

    /** 单轮运行句柄。 */
    @Getter
    public final class RunLease {

        private final String sessionId;
        private final String ownerId;
        private final String turnId;
        private final AtomicBoolean released = new AtomicBoolean(false);
        private volatile HarnessAgent agent;
        private volatile AgentXRunContext runContext;
        private volatile boolean cancelRequested;

        private RunLease(String sessionId, String ownerId, String turnId) {
            this.sessionId = sessionId;
            this.ownerId = ownerId;
            this.turnId = turnId;
        }

        public void bindAgent(HarnessAgent agent) {
            this.agent = agent;
            if (cancelRequested) {
                agent.interrupt();
            }
        }

        /** 绑定本轮的运行上下文，插话接口据此入队。 */
        public void bindRunContext(AgentXRunContext runContext) {
            this.runContext = runContext;
        }

        /** 请求取消：中断模型流并让收尾逻辑按 CANCELLED 记录。 */
        public void cancel() {
            cancelRequested = true;
            HarnessAgent bound = agent;
            if (bound != null) {
                bound.interrupt();
            }
            log.info("AgentX 请求取消运行: sessionId={}, turnId={}", sessionId, turnId);
        }

        public void release() {
            if (!released.compareAndSet(false, true)) {
                return;
            }
            runs.remove(sessionId, this);
            globalSlots.release();
        }
    }

    /**
     * 支持热调整容量的信号量；缩减时允许 availablePermits 为负，已在运行的轮次自然结束后再放行新请求。
     */
    private static final class ResizableSemaphore extends Semaphore {

        private int capacity;

        private ResizableSemaphore(int permits) {
            super(permits);
            this.capacity = permits;
        }

        private synchronized void resize(int permits) {
            int delta = permits - capacity;
            if (delta > 0) {
                release(delta);
            } else if (delta < 0) {
                reducePermits(-delta);
            }
            capacity = permits;
        }
    }
}
