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

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 待答交互登记表的内存/落库两份标记如何配合，以及按类型清理为什么必要。
 * <p>
 * 内存登记负责「这个会话正卡在哪个交互」，会话行标记负责「重启之后还认不认得这个问题」。
 * 两者对不上就是等待方已经不在了，此时必须如实告知，不能把答案塞进一个没人等的 ID。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
@ExtendWith(MockitoExtension.class)
class PendingInteractionRegistryTest {

    private static final Long CONNECTION_ID = 9L;
    private static final String KEY = "WECOM_AIBOT:dm:zhangsan";

    @Mock
    private ChannelConversationService conversationService;

    private PendingInteractionRegistry registry;

    @BeforeEach
    void setUp() {
        registry = new PendingInteractionRegistry(conversationService);
    }

    @Test
    void registerWritesBothMemoryAndConversationMarker() {
        registry.register(approval("int_1"));

        assertThat(registry.find(KEY)).isPresent();
        assertThat(registry.size()).isEqualTo(1);
        verify(conversationService).markPendingInteraction(CONNECTION_ID, KEY, "int_1|APPROVAL");
    }

    @Test
    void sameConversationKeepsOnlyTheLatestInteraction() {
        registry.register(approval("int_1"));
        registry.register(question("int_2"));

        // Agent 串行阻塞，一个会话同时只会卡在一个交互上
        assertThat(registry.size()).isEqualTo(1);
        assertThat(registry.find(KEY).orElseThrow().kind()).isEqualTo(PendingInteraction.Kind.QUESTION);
    }

    @Test
    void resultEventOfAnotherKindMustNotClearTheCurrentQuestion() {
        registry.register(approval("int_1"));
        registry.register(question("int_2"));

        // 迟到的 approval_result 若无条件清理，就把刚登记的提问抹掉了，答案再也对不上号
        registry.clear(KEY, PendingInteraction.Kind.APPROVAL);

        assertThat(registry.find(KEY)).isPresent();
        verify(conversationService, never()).markPendingInteraction(CONNECTION_ID, KEY, null);
    }

    @Test
    void matchingKindIsClearedFromMemoryAndConversation() {
        registry.register(question("int_2"));

        registry.clear(KEY, PendingInteraction.Kind.QUESTION);

        assertThat(registry.find(KEY)).isEmpty();
        verify(conversationService).markPendingInteraction(CONNECTION_ID, KEY, null);
    }

    @Test
    void orphanMarkerIsDetectedOnlyWhenMemoryHasNoEntry() {
        when(conversationService.pendingInteractionOf(CONNECTION_ID, KEY)).thenReturn(Optional.of("int_1|APPROVAL"));

        assertThat(registry.hasOrphanMarker(CONNECTION_ID, KEY)).isTrue();

        registry.register(approval("int_1"));
        // 内存里有登记说明等待方还在，这条消息应当按答复处理
        assertThat(registry.hasOrphanMarker(CONNECTION_ID, KEY)).isFalse();
    }

    @Test
    void consumeOrphanMarkerClearsTheRowSoNextMessageIsNotBlockedForever() {
        registry.consumeOrphanMarker(CONNECTION_ID, KEY);

        verify(conversationService).markPendingInteraction(CONNECTION_ID, KEY, null);
    }

    @Test
    void nullConversationIsIgnoredInsteadOfThrowing() {
        assertThat(registry.find(null)).isEmpty();
        assertThat(registry.hasOrphanMarker(CONNECTION_ID, null)).isFalse();

        registry.clear(null);
        registry.clear(null, PendingInteraction.Kind.APPROVAL);
    }

    private PendingInteraction approval(String id) {
        return PendingInteraction.ofDecision(PendingInteraction.Kind.APPROVAL, id, CONNECTION_ID, KEY,
                "zhangsan", "im:wecom_aibot:9:abc", "turn-1");
    }

    private PendingInteraction question(String id) {
        return new PendingInteraction(id, PendingInteraction.Kind.QUESTION, CONNECTION_ID, KEY,
                "zhangsan", "im:wecom_aibot:9:abc", "turn-1", System.currentTimeMillis(),
                List.of(new PendingInteraction.OptionRef(1, 0, "选项一")),
                List.of(new PendingInteraction.QuestionShape(0, false, false)));
    }
}
