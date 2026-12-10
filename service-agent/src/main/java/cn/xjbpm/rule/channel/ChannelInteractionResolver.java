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

import cn.xjbpm.rule.agentx.AgentXException;
import cn.xjbpm.rule.agentx.chat.AgentXChatService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.annotation.Lazy;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 把微信里的一条文本答复翻译成 AgentX 侧的交互结果。
 * <p>
 * IM 没有按钮，只有文字，所以「回复 1」等价于前端点第一个选项。审批与提问都直接落到
 * 挂起中的轮次上（{@link AgentXChatService#approve} / {@link AgentXChatService#answer}），
 * 恢复后的结论照常由会话事件出口推回聊天窗口。
 * <p>
 * 谁能答这个问题由会话键决定：单聊的会话键就是发送者本人，别人的消息落在另一个会话上；
 * 群聊的会话键是群标识，因此群内任意成员都能代答——这是「整群共享一条上下文」的既定语义。
 * <p>
 * 会话正卡在交互上时，这条消息一律按答复消费、不再另起对话轮次：解释不了的文本（比如越界编号）
 * 也照样吞掉并回一句提示，否则它会被当成新问题交给模型，问题和答案就错开了。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
@Slf4j
@Component
public class ChannelInteractionResolver implements ChannelInteractionHandler {

    private final AgentXChatService chatService;
    private final PendingInteractionRegistry registry;

    /**
     * 聊天服务要连带建出整个 Agent 工具栈（含规则流），而规则流又依赖消息路由与 MQ 消费者，
     * 直接注入会和入站链路形成环；IM 侧只在真正有人作答时才需要它，因此用懒代理断开。
     */
    public ChannelInteractionResolver(@Lazy AgentXChatService chatService,
                                      PendingInteractionRegistry registry) {
        this.chatService = chatService;
        this.registry = registry;
    }

    /**
     * 等待方已经不在了（超时、被停止、进程重启）时的回复。
     */
    private static final String GONE_HINT = "上一个问题已经结束（超时或已停止），这条消息我不再当作回答。";

    private static final String STOP_ANSWER = "用户要求停止本轮，请直接结束并给出简短结论。";

    private static final String PLAN_SHELVE_REASON = "暂存计划，请暂停执行";

    /**
     * 把这条消息解释成对 {@code pending} 的答复。
     *
     * @return 需要回到 IM 的话；null 表示本条消息已安静地答完，等 Agent 后续给结论
     */
    @Override
    public String resolve(PendingInteraction pending, String text) {
        if (text == null || text.isBlank()) {
            // 图片/文件这类消息没法充当答复，说清楚等什么，别让人以为已经回答了
            return pending.kind() == PendingInteraction.Kind.QUESTION
                    ? "这个问题请用文字回答。"
                    : decisionHint(pending);
        }
        return pending.kind() == PendingInteraction.Kind.QUESTION
                ? resolveQuestion(pending, text)
                : resolveDecision(pending, text);
    }

    /**
     * 用户明确要求停止本轮：审批改为拒绝、提问回填停止指令，让挂起的轮次自行收尾。
     * 这里不产生用户可见文本，路由侧统一回「已停止本轮」。
     */
    @Override
    public void stop(PendingInteraction pending) {
        if (pending == null) {
            return;
        }
        try {
            if (pending.turnId() == null) {
                stopSession(pending);
                return;
            }
            switch (pending.kind()) {
                case APPROVAL -> chatService.approve(pending.ownerId(), pending.sessionId(), pending.turnId(),
                        false, STOP_ANSWER);
                case PLAN_CONFIRM -> chatService.approve(pending.ownerId(), pending.sessionId(), pending.turnId(),
                        false, PLAN_SHELVE_REASON);
                case QUESTION -> chatService.answer(pending.ownerId(), pending.sessionId(), pending.turnId(),
                        STOP_ANSWER);
                case MODEL_SWITCH -> stopSession(pending);
            }
        } catch (AgentXException e) {
            log.info("停止时交互已不在等待中: conversation={}, kind={}, reason={}",
                    pending.conversationKey(), pending.kind(), e.getMessage());
        } finally {
            registry.clear(pending.conversationKey(), pending.kind());
        }
    }

    private void stopSession(PendingInteraction pending) {
        try {
            chatService.stopBySession(pending.sessionId());
        } catch (AgentXException e) {
            log.info("停止会话未生效: conversation={}, reason={}",
                    pending.conversationKey(), e.getMessage());
        }
    }

    private String resolveDecision(PendingInteraction pending, String text) {
        List<String> decisions = pending.kind().decisions();
        Selection selection = parseSelection(text);
        int number;
        String note;
        if (selection != null && selection.numbers().size() == 1) {
            number = selection.numbers().get(0);
            note = selection.note();
        } else {
            // IM 里用户更习惯直接回选项文字，而不是回编号
            number = decisionIndex(decisions, text);
            note = null;
        }
        if (number < 1 || number > decisions.size()) {
            return decisionHint(pending);
        }
        if (pending.kind() == PendingInteraction.Kind.MODEL_SWITCH) {
            registry.clear(pending.conversationKey(), pending.kind());
            if (number == 1) {
                return "继续等待。";
            }
            stopSession(pending);
            return "已停止本轮。";
        }
        Runnable action = switch (pending.kind()) {
            case APPROVAL -> () -> chatService.approve(pending.ownerId(), pending.sessionId(), pending.turnId(),
                    number == 1, noteFor(number == 1, note));
            case PLAN_CONFIRM -> () -> chatService.approve(pending.ownerId(), pending.sessionId(), pending.turnId(),
                    number == 1, planReason(number, note));
            case MODEL_SWITCH, QUESTION -> throw new IllegalStateException("不可达");
        };
        return submit(pending, action, "已收到你的选择：" + decisions.get(number - 1));
    }

    private int decisionIndex(List<String> decisions, String text) {
        String normalized = text == null ? "" : text.strip();
        for (int i = 0; i < decisions.size(); i++) {
            if (decisions.get(i).equals(normalized)) {
                return i + 1;
            }
        }
        return -1;
    }

    /**
     * 审批被拒时把用户随手写的原因一起回灌给模型，比孤零零一句「用户拒绝」有用得多。
     */
    private String noteFor(boolean approved, String note) {
        if (note == null || note.isBlank()) {
            return approved ? "微信侧确认执行" : "微信侧拒绝";
        }
        return note;
    }

    /**
     * 计划确认只有「同意」会执行；拒绝时区分「需要调整」与「暂存计划」，
     * 后者与网页端 {@code shelve} 的语义保持一致。
     */
    private String planReason(int number, String note) {
        if (number == 1) {
            return note;
        }
        if (note != null && !note.isBlank()) {
            return note;
        }
        return number == 3 ? PLAN_SHELVE_REASON : "需要调整";
    }

    private String resolveQuestion(PendingInteraction pending, String text) {
        Selection selection = parseSelection(text);
        if (selection == null) {
            if (!pending.acceptsFreeText()) {
                return "这个问题请按编号回复；回复「停止」可以结束本轮。";
            }
            return submit(pending, () -> chatService.answer(pending.ownerId(), pending.sessionId(),
                    pending.turnId(), text.strip()), null);
        }
        Map<Integer, List<String>> byQuestion = new LinkedHashMap<>();
        for (int number : selection.numbers()) {
            PendingInteraction.OptionRef ref = pending.optionByNumber(number);
            if (ref == null) {
                return "没有编号 " + number + " 这一项，请按上一条消息里的编号回复。";
            }
            byQuestion.computeIfAbsent(ref.questionIndex(), k -> new ArrayList<>()).add(ref.label());
        }
        List<AgentXChatService.QuestionAnswer> answers = new ArrayList<>();
        for (Map.Entry<Integer, List<String>> entry : byQuestion.entrySet()) {
            int questionIndex = entry.getKey();
            List<String> selected = entry.getValue();
            if (selected.size() > 1 && !pending.isMultiSelect(questionIndex)) {
                return "其中一个问题只能选一项，请只回复一个编号。";
            }
            answers.add(new AgentXChatService.QuestionAnswer(questionIndex, selected, null));
        }
        // 编号之外还写了字：一并作为自定义补充带上，不然用户以为已经说清楚了、模型却只收到选项
        String custom = selection.note();
        if (custom != null && !custom.isBlank() && pending.acceptsFreeText()) {
            answers.add(new AgentXChatService.QuestionAnswer(0, List.of(), custom));
        }
        return submit(pending, () -> chatService.answer(pending.ownerId(), pending.sessionId(),
                pending.turnId(), null, answers), null);
    }

    /**
     * 解除挂起并恢复轮次。等待方已经不在了（超时/被停止/进程重启）时如实告知，
     * 绝不能假装答复成功——那样用户会一直等一个没人接收的回答。
     */
    private String submit(PendingInteraction pending, Runnable action, String reply) {
        if (pending.turnId() == null) {
            registry.clear(pending.conversationKey(), pending.kind());
            return GONE_HINT;
        }
        try {
            action.run();
        } catch (AgentXException e) {
            log.info("交互已不在等待中: conversation={}, kind={}, reason={}",
                    pending.conversationKey(), pending.kind(), e.getMessage());
            registry.clear(pending.conversationKey(), pending.kind());
            return GONE_HINT;
        }
        registry.clear(pending.conversationKey(), pending.kind());
        log.info("IM 答复已恢复挂起轮次: conversation={}, kind={}, turnId={}",
                pending.conversationKey(), pending.kind(), pending.turnId());
        return reply;
    }

    private String decisionHint(PendingInteraction pending) {
        List<String> decisions = pending.kind().decisions();
        StringBuilder hint = new StringBuilder("请回复编号：");
        for (int i = 0; i < decisions.size(); i++) {
            hint.append(i + 1).append('=').append(decisions.get(i));
            if (i < decisions.size() - 1) {
                hint.append("，");
            }
        }
        return hint.append("。回复「停止」可以结束本轮。").toString();
    }

    /**
     * 解析「编号 [编号…] + 可选附言」。
     *
     * @return 内容不是以编号开头时返回 null（交给调用方按自由文本处理）
     */
    private Selection parseSelection(String text) {
        String[] tokens = text.strip().split("[,，、\\s]+", 0);
        List<Integer> numbers = new ArrayList<>();
        StringBuilder note = new StringBuilder();
        for (String token : tokens) {
            if (token.isEmpty()) {
                continue;
            }
            if (note.isEmpty() && isNumber(token)) {
                numbers.add(Integer.parseInt(token));
                continue;
            }
            // 只有「数字被打断」之后的内容才算附言：中间夹了汉字的编号列表本身就没法解释
            note.append(note.isEmpty() ? "" : " ").append(token);
        }
        return numbers.isEmpty() ? null : new Selection(numbers, note.isEmpty() ? null : note.toString());
    }

    private boolean isNumber(String token) {
        if (token.isEmpty()) {
            return false;
        }
        for (int i = 0; i < token.length(); i++) {
            if (!Character.isDigit(token.charAt(i))) {
                return false;
            }
        }
        return true;
    }

    private record Selection(List<Integer> numbers, String note) {
    }
}
