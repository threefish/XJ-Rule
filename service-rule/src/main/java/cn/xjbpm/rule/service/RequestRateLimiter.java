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

package cn.xjbpm.rule.service;

import org.springframework.stereotype.Component;

import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 进程内固定窗口限速器
 * <p>
 * 只用于挡住在线枚举/爆破，不是分布式限流；单节点部署下足够，多节点需替换为共享存储。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
@Component
public class RequestRateLimiter {

    private static final int MAX_KEYS = 20_000;

    private final Map<String, Window> windows = new ConcurrentHashMap<>();

    /**
     * 尝试获取一次配额；返回 false 表示已超限
     */
    public boolean tryAcquire(String key, int limit, Duration window) {
        if (limit <= 0) {
            return true;
        }
        Instant now = Instant.now();
        if (windows.size() > MAX_KEYS) {
            windows.entrySet().removeIf(entry -> entry.getValue().expiresAt().isBefore(now));
        }
        boolean[] acquired = {false};
        windows.compute(key, (k, old) -> {
            if (old == null || old.expiresAt().isBefore(now)) {
                acquired[0] = true;
                return new Window(1, now.plus(window));
            }
            if (old.count() < limit) {
                acquired[0] = true;
                return new Window(old.count() + 1, old.expiresAt());
            }
            return old;
        });
        return acquired[0];
    }

    public void reset(String key) {
        windows.remove(key);
    }

    private record Window(int count, Instant expiresAt) {
    }
}
