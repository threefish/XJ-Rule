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

import java.util.List;

/**
 * 一次待用户在 IM 侧回答的交互。
 * <p>
 * 这里注册的是「会话 → 交互」这层映射：Agent 工作线程正阻塞在通道交互登记表上，
 * 微信里来的下一条消息必须先被认成这个回答，而不是当成新问题另起一轮。
 * <p>
 * 编号表放在本对象上，是因为发问题的一方（ChannelAgentXTurns）和收答案的一方
 * （ChannelInteractionResolver）必须对「回复 2 是什么意思」有一致的理解；
 * 两处各自硬编码迟早漂移。
 *
 * @param interactionId   Agent 侧交互 ID（审批 ID / 提问 ID / 计划确认 ID / 模型切换 ID）
 * @param kind            交互类型，决定这条消息该怎么解释
 * @param connectionId    连接ID
 * @param conversationKey 会话键
 * @param ownerId         本轮转发的平台账号
 * @param sessionId       Agent 会话 ID，停止本轮时要用
 * @param turnId          AgentX 轮次 ID，审批/回答必须落到这一轮上
 * @param createdAt       登记时间（毫秒），用于识别进程内残留
 * @param options         提问的候选项编号表，非提问类型为空
 * @param questions       提问的结构（是否多选、是否可自由作答），非提问类型为空
 * @author 黄川 huchuc@vip.qq.com
 */
public record PendingInteraction(String interactionId, Kind kind, Long connectionId, String conversationKey,
                                 String ownerId, String sessionId, String turnId, long createdAt,
                                 List<OptionRef> options, List<QuestionShape> questions) {

    /**
     * 交互类型。{@link #decisions()} 是「非提问类交互」编号的唯一来源：文案按它生成，答复按它解释。
     */
    public enum Kind {
        APPROVAL(List.of("允许执行", "拒绝")),
        PLAN_CONFIRM(List.of("按计划执行", "需要调整", "暂存不执行")),
        MODEL_SWITCH(List.of("继续等待", "停止本轮")),
        QUESTION(List.of());

        private final List<String> decisions;

        Kind(List<String> decisions) {
            this.decisions = decisions;
        }

        public List<String> decisions() {
            return decisions;
        }
    }

    /**
     * 候选项编号表的一行：微信里回复这个数字，就等价于前端点选该选项。
     *
     * @param number        全局编号（多问题时跨问题连续编号，避免「第2题的2」这种歧义）
     * @param questionIndex 属于第几个问题
     * @param label         选项原文，回灌给模型时必须逐字一致
     */
    public record OptionRef(int number, int questionIndex, String label) {
    }

    /**
     * 单个问题的作答规则。
     *
     * @param index            问题下标
     * @param multiSelect      是否允许多选
     * @param allowCustomInput 是否允许不选编号、直接用这条消息的内容作答
     */
    public record QuestionShape(int index, boolean multiSelect, boolean allowCustomInput) {
    }

    public PendingInteraction {
        options = options == null ? List.of() : List.copyOf(options);
        questions = questions == null ? List.of() : List.copyOf(questions);
    }

    /**
     * 非提问类交互：只有编号决策，没有候选项表。
     */
    public static PendingInteraction ofDecision(Kind kind, String interactionId, Long connectionId,
                                                String conversationKey, String ownerId, String sessionId,
                                                String turnId) {
        return new PendingInteraction(interactionId, kind, connectionId, conversationKey, ownerId, sessionId,
                turnId, System.currentTimeMillis(), List.of(), List.of());
    }

    /**
     * 按编号取候选项，编号不存在时返回 null（由调用方决定怎么提示用户）
     */
    public OptionRef optionByNumber(int number) {
        return options.stream().filter(o -> o.number() == number).findFirst().orElse(null);
    }

    public List<OptionRef> optionsOf(int questionIndex) {
        return options.stream().filter(o -> o.questionIndex() == questionIndex).toList();
    }

    public boolean isMultiSelect(int questionIndex) {
        QuestionShape shape = shapeOf(questionIndex);
        return shape != null && shape.multiSelect();
    }

    /**
     * 是否可以直接用消息原文作答。
     * <p>
     * 只放开「单问题且允许自由输入」：多问题时自由文本无法判定落在哪一题，硬猜会把答案塞给错误的
     * 问题，此时要求按编号回复才是诚实的做法。
     */
    public boolean acceptsFreeText() {
        return questions.size() == 1 && questions.get(0).allowCustomInput();
    }

    private QuestionShape shapeOf(int questionIndex) {
        return questions.stream().filter(q -> q.index() == questionIndex).findFirst().orElse(null);
    }
}
