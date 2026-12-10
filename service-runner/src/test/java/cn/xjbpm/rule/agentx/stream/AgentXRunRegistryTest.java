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
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 运行占用语义：同一会话串行、实例级并发上限、释放幂等。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
class AgentXRunRegistryTest {

    @Test
    void sameSessionIsSerialized() {
        AgentXRunRegistry registry = registry(4);
        registry.acquire("s1", "u1", "t1");

        AgentXException error = assertThrows(AgentXException.class,
                () -> registry.acquire("s1", "u1", "t2"));
        assertEquals(AgentXException.CODE_BUSY, error.getCode());
        assertTrue(registry.isRunning("s1"));
    }

    @Test
    void releaseAllowsNextRun() {
        AgentXRunRegistry registry = registry(4);
        AgentXRunRegistry.RunLease lease = registry.acquire("s1", "u1", "t1");

        lease.release();

        assertFalse(registry.isRunning("s1"));
        registry.acquire("s1", "u1", "t2");
    }

    @Test
    void globalConcurrencyIsCapped() {
        AgentXRunRegistry registry = registry(1);
        AgentXRunRegistry.RunLease first = registry.acquire("s1", "u1", "t1");

        AgentXException error = assertThrows(AgentXException.class,
                () -> registry.acquire("s2", "u2", "t2"));
        assertEquals(AgentXException.CODE_GLOBAL_BUSY, error.getCode());
        assertFalse(registry.isRunning("s2"), "全局满时不应残留会话占用");

        first.release();
        registry.acquire("s2", "u2", "t2");
    }

    @Test
    void doubleReleaseIsIdempotent() {
        AgentXRunRegistry registry = registry(1);
        AgentXRunRegistry.RunLease lease = registry.acquire("s1", "u1", "t1");
        lease.release();
        lease.release();

        // 二次释放不能多归还信号量：容量仍为 1，只允许一个会话
        registry.acquire("s2", "u2", "t2");
        assertThrows(AgentXException.class, () -> registry.acquire("s3", "u3", "t3"));
    }

    @Test
    void cancelBeforeBindIsRemembered() {
        AgentXRunRegistry registry = registry(4);
        AgentXRunRegistry.RunLease lease = registry.acquire("s1", "u1", "t1");

        lease.cancel();

        assertTrue(lease.isCancelRequested());
    }

    private AgentXRunRegistry registry(int maxConcurrentRuns) {
        AgentXProperties properties = new AgentXProperties();
        properties.setMaxConcurrentRuns(maxConcurrentRuns);
        return new AgentXRunRegistry(properties);
    }
}
