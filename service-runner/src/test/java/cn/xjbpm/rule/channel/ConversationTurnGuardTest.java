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

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 会话轮次互斥：一轮跑几分钟，所以按会话精确建锁而不是用分片短临界区锁。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
class ConversationTurnGuardTest {

    private final ConversationTurnGuard guard = new ConversationTurnGuard();

    @Test
    void secondTurnOnSameConversationIsRejected() {
        assertThat(guard.tryAcquire("c1", 60_000L)).isTrue();

        // 上一轮还在跑时，新消息只能得到「正在处理中」的提示，不能另开一条转轮
        assertThat(guard.tryAcquire("c1", 60_000L)).isFalse();
        assertThat(guard.runningCount()).isEqualTo(1);
    }

    @Test
    void differentConversationsDoNotBlockEachOther() {
        assertThat(guard.tryAcquire("c1", 60_000L)).isTrue();

        assertThat(guard.tryAcquire("c2", 60_000L)).isTrue();
        assertThat(guard.runningCount()).isEqualTo(2);
    }

    @Test
    void releasedConversationCanStartAgain() {
        assertThat(guard.tryAcquire("c1", 60_000L)).isTrue();

        guard.release("c1");

        assertThat(guard.isRunning("c1")).isFalse();
        assertThat(guard.tryAcquire("c1", 60_000L)).isTrue();
    }

    @Test
    void stalePlaceholderIsTakenOverInsteadOfLockingTheConversationForever() {
        assertThat(guard.tryAcquire("c1", -1L)).isTrue();

        // 异常路径留下的占位不能永久封住会话：超过失效时间就允许新消息接管
        assertThat(guard.tryAcquire("c1", -1L)).isTrue();
        assertThat(guard.runningCount()).isEqualTo(1);
    }

    @Test
    void releaseOfUnknownConversationIsHarmless() {
        guard.release("never-acquired");

        assertThat(guard.runningCount()).isZero();
    }
}
