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

package cn.xjbpm.rule.utils;

/**
 * 按 sessionId 分片的会话写锁。
 * <p>
 * 此前各写入方用 {@code ("session_save_" + sessionId).intern()} 做互斥，
 * 每个会话都会在 JVM 常量池留下一条永久字符串，长时间运行后只增不减。
 * 这里改为固定数量的锁对象，内存有界；不同会话可能落到同一分片，
 * 只会让极少数无关会话短暂串行，不影响正确性。
 */
public final class SessionLocks {

    private static final Object[] LOCKS = new Object[1024];

    static {
        for (int i = 0; i < LOCKS.length; i++) {
            LOCKS[i] = new Object();
        }
    }

    private SessionLocks() {
    }

    public static Object forSession(String sessionId) {
        int hash = sessionId == null ? 0 : sessionId.hashCode();
        return LOCKS[Math.floorMod(hash, LOCKS.length)];
    }
}
