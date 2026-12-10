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

import cn.xjbpm.rule.node.enums.TriggerMode;
import cn.xjbpm.rule.repository.ChannelConversationRepository;
import cn.xjbpm.rule.repository.entity.ChannelConversationEntity;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.lang.reflect.Field;
import java.time.LocalDateTime;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;

/**
 * 会话状态的持久化边界：只有可长期复用的字段能落库，且观察时间决定谁能覆盖。
 * <p>
 * 一次性回复凭据一旦被持久化，就得到一个「看着还能用其实已失效」的地址，
 * 这是最难排查的一类故障，所以这里连表结构都一起守住。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
@ExtendWith(MockitoExtension.class)
class ChannelConversationServiceTest {

    private static final Long CONNECTION_ID = 9L;

    @Mock
    private ChannelConversationRepository conversationRepository;

    private ChannelConversationService service;

    @BeforeEach
    void setUp() {
        service = new ChannelConversationService(conversationRepository);
    }

    @Test
    void conversationRowHasNoPlaceForOneShotCredentials() {
        // 结构约束：新增 req/stream/response_url 一类字段就等于把一次性句柄持久化了
        assertThat(Arrays.stream(ChannelConversationEntity.class.getDeclaredFields())
                .map(Field::getName))
                .noneMatch(name -> name.toLowerCase().contains("req")
                        || name.toLowerCase().contains("stream")
                        || name.toLowerCase().contains("url"));
    }

    @Test
    void firstObservationCreatesConversationWithDeterministicSessionId() {
        when(conversationRepository.findByConnectionIdAndConversationKey(CONNECTION_ID, "WECOM_AIBOT:group:wr_a"))
                .thenReturn(Optional.empty());
        when(conversationRepository.save(any(ChannelConversationEntity.class))).thenAnswer(inv -> inv.getArgument(0));

        ChannelConversationEntity saved = service.upsert(message("wr_a", "group", null), "zhangsan",
                LocalDateTime.now());

        assertThat(saved.getConnectionId()).isEqualTo(CONNECTION_ID);
        assertThat(saved.getChatType()).isEqualTo(ConversationKey.CHAT_TYPE_GROUP);
        assertThat(saved.getDurableChatId()).isEqualTo("wr_a");
        assertThat(saved.getOwnerId()).isEqualTo("zhangsan");
        assertThat(saved.getSessionId()).isEqualTo(new ConversationKey(
                TriggerMode.WECOM_AIBOT.name(), ConversationKey.CHAT_TYPE_GROUP, "wr_a").sessionId(CONNECTION_ID));
        assertThat(saved.getTitle()).isNotBlank();
    }

    @Test
    void olderObservationMustNotOverwriteInUseConversationAddress() {
        LocalDateTime now = LocalDateTime.now();
        ChannelConversationEntity existing = existing("wr_new", now);
        when(conversationRepository.findByConnectionIdAndConversationKey(any(), any())).thenReturn(Optional.of(existing));
        when(conversationRepository.save(any(ChannelConversationEntity.class))).thenAnswer(inv -> inv.getArgument(0));

        // 迟到的旧消息（断线重连后补投）不能把在用的群地址刷成它自己
        ChannelConversationEntity saved = service.upsert(message("wr_old", "group", null), "zhangsan",
                now.minusHours(1));

        assertThat(saved.getDurableChatId()).isEqualTo("wr_new");
        assertThat(saved.getDurableChatIdAt()).isEqualTo(now);
    }

    @Test
    void newerObservationWins() {
        LocalDateTime now = LocalDateTime.now();
        ChannelConversationEntity existing = existing("wr_old", now.minusHours(2));
        when(conversationRepository.findByConnectionIdAndConversationKey(any(), any())).thenReturn(Optional.of(existing));
        when(conversationRepository.save(any(ChannelConversationEntity.class))).thenAnswer(inv -> inv.getArgument(0));

        ChannelConversationEntity saved = service.upsert(message("wr_new", "group", null), "zhangsan",
                now.plusMinutes(1));

        assertThat(saved.getDurableChatId()).isEqualTo("wr_new");
        assertThat(saved.getDurableChatIdAt()).isEqualTo(now.plusMinutes(1));
    }

    @Test
    void pendingMarkerIsWrittenThroughTheConversationRowSoRestartCanDetectIt() {
        ChannelConversationEntity entity = existing("wr_new", LocalDateTime.now());
        when(conversationRepository.findByConnectionIdAndConversationKey(any(), any()))
                .thenReturn(Optional.of(entity));

        service.markPendingInteraction(CONNECTION_ID, "WECOM_AIBOT:group:wr_a", "int_1|APPROVAL");

        assertThat(entity.getPendingInteraction()).isEqualTo("int_1|APPROVAL");
        assertThat(service.pendingInteractionOf(CONNECTION_ID, "WECOM_AIBOT:group:wr_a"))
                .contains("int_1|APPROVAL");

        service.markPendingInteraction(CONNECTION_ID, "WECOM_AIBOT:group:wr_a", null);

        assertThat(service.pendingInteractionOf(CONNECTION_ID, "WECOM_AIBOT:group:wr_a")).isEmpty();
    }

    @Test
    void sessionIdComesFromTheRowInsteadOfBeingReDerived() {
        ChannelConversationEntity entity = existing("wr_new", LocalDateTime.now());
        // 派生规则调整后，重新派生会指向另一条转轮，推送就写进了别人的历史
        entity.setSessionId("im:legacy:9:abcd");
        when(conversationRepository.findByConnectionIdAndConversationKey(any(), any())).thenReturn(Optional.of(entity));

        assertThat(service.sessionIdOf(CONNECTION_ID, "WECOM_AIBOT:group:wr_a")).contains("im:legacy:9:abcd");
    }

    @Test
    void concurrentCreateReusesTheRowThatWonTheUniqueKey() {
        ChannelConversationEntity winner = existing("wr_new", LocalDateTime.now());
        when(conversationRepository.findByConnectionIdAndConversationKey(any(), any()))
                .thenReturn(Optional.empty(), Optional.of(winner));
        when(conversationRepository.save(any(ChannelConversationEntity.class)))
                .thenThrow(new org.springframework.dao.DataIntegrityViolationException("duplicate"))
                .thenAnswer(inv -> inv.getArgument(0));

        ChannelConversationEntity saved = service.upsert(message("wr_a", "group", null), "zhangsan",
                LocalDateTime.now());

        assertThat(saved).isSameAs(winner);
    }

    @Test
    void proactiveAddressComesFromTheStoredSessionIdAndCarriesNoOneShotToken() {
        ChannelConversationEntity entity = existing("wr_new", LocalDateTime.now());
        entity.setSessionId("im:legacy:9:abcd");
        when(conversationRepository.findBySessionId("im:legacy:9:abcd")).thenReturn(Optional.of(entity));

        ChannelConversationService.ProactiveAddress address =
                service.proactiveAddressBySession("im:legacy:9:abcd").orElseThrow();

        // 会话键按落库的通道类型/形态/主体重建，与入站时是同一个键；句柄只有长期地址
        assertThat(address.conversation().key()).isEqualTo("WECOM_AIBOT:group:wr_a");
        assertThat(address.handle().reqId()).isNull();
        assertThat(address.handle().durableChatId()).isEqualTo("wr_new");
        assertThat(address.handle().canStreamReply()).isFalse();
    }

    @Test
    void sessionWithoutAnObservableAddressIsNotPushable() {
        ChannelConversationEntity entity = existing("wr_new", LocalDateTime.now());
        entity.setDurableChatId(null);
        when(conversationRepository.findBySessionId("im:legacy:9:abcd")).thenReturn(Optional.of(entity));

        assertThat(service.proactiveAddressBySession("im:legacy:9:abcd")).isEmpty();
        assertThat(service.proactiveAddressBySession(null)).isEmpty();
    }

    private ChannelConversationEntity existing(String durableChatId, LocalDateTime observedAt) {
        ChannelConversationEntity entity = new ChannelConversationEntity();
        entity.setId(1L);
        entity.setConnectionId(CONNECTION_ID);
        entity.setChannelType(TriggerMode.WECOM_AIBOT.name());
        entity.setConversationKey("WECOM_AIBOT:group:wr_a");
        entity.setChatType(ConversationKey.CHAT_TYPE_GROUP);
        entity.setChannelSubjectId("wr_a");
        entity.setDurableChatId(durableChatId);
        entity.setDurableChatIdAt(observedAt);
        return entity;
    }

    private InboundMessage message(String chatId, String chatType, String reqId) {
        ConversationKey key = new ConversationKey(TriggerMode.WECOM_AIBOT.name(), chatType, chatId);
        ReplyHandle handle = new ReplyHandle(CONNECTION_ID, TriggerMode.WECOM_AIBOT.name(), chatId, chatType, reqId);
        return new InboundMessage(CONNECTION_ID, TriggerMode.WECOM_AIBOT, key,
                new ChannelSender("zhangsan", "张三"), handle, "问题", "text", List.of(), "msg_1", "{}",
                LocalDateTime.now());
    }
}
