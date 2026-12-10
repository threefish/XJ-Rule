/**
 * Copyright 2025 threefish.
 * <p>
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 * <p>
 * http://www.apache.org/licenses/LICENSE-2.0
 */
package cn.xjbpm.rule.service.llm;

import org.springframework.stereotype.Service;

import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 每用户 LLM 并发计数（进程内）。
 * <p>
 * 单实例下计数准确；多实例部署时各实例独立计数，属于已知的近似（见部署约束）。
 * 上限为 0 表示不限制，此时不写入任何计数，避免无意义的 map 增长。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
@Service
public class LlmConcurrencyLimiter {

    public enum Scope {
        CHAT, AUTOMATION
    }

    private final ConcurrentHashMap<Key, AtomicInteger> counters = new ConcurrentHashMap<>();

    /**
     * 尝试占用一个并发名额
     *
     * @param limit 上限；<=0 表示不限制
     */
    public boolean tryAcquire(Scope scope, String userId, int limit) {
        if (limit <= 0) {
            return true;
        }
        AtomicInteger counter = counters.computeIfAbsent(key(scope, userId), k -> new AtomicInteger());
        while (true) {
            int current = counter.get();
            if (current >= limit) {
                return false;
            }
            if (counter.compareAndSet(current, current + 1)) {
                return true;
            }
        }
    }

    public void release(Scope scope, String userId) {
        Key key = key(scope, userId);
        AtomicInteger counter = counters.get(key);
        if (counter == null) {
            return;
        }
        int remaining = counter.updateAndGet(v -> Math.max(0, v - 1));
        if (remaining == 0) {
            counters.remove(key, counter);
        }
    }

    /**
     * 当前占用量，仅用于测试与排障
     */
    public int current(Scope scope, String userId) {
        AtomicInteger counter = counters.get(key(scope, userId));
        return counter == null ? 0 : counter.get();
    }

    private Key key(Scope scope, String userId) {
        String user = userId == null || userId.isBlank() ? "system" : userId;
        return new Key(scope, user);
    }

    private record Key(Scope scope, String userId) {
    }
}
