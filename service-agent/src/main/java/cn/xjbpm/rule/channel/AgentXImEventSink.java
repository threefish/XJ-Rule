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

import cn.xjbpm.rule.agentx.stream.AgentXEventObserver;
import cn.xjbpm.rule.agentx.stream.AgentXEventObserverRegistry;
import cn.xjbpm.rule.agentx.stream.AgentXEventRecord;
import cn.xjbpm.rule.agentx.stream.AgentXEventType;
import cn.xjbpm.rule.common.utils.JsonUtils;
import cn.xjbpm.rule.constant.Messages;
import cn.xjbpm.rule.constant.ToolNames;
import cn.xjbpm.rule.properties.ChannelProperties;
import cn.xjbpm.rule.repository.entity.AgentXTurnEntity;
import cn.xjbpm.rule.service.ChatFileAttachmentService;
import cn.xjbpm.rule.utils.FileMimeTypes;
import lombok.extern.slf4j.Slf4j;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * AgentX 事件 → IM 消息出口。
 * <p>
 * 与 Web 端共用同一条事件流，但只把结论发到聊天软件：思考过程与工具调用不进 IM；
 * 模型在工具调用之前的那段话会被丢弃（{@code tool_call} 分支），因为 IM 消息发出去收不回来，
 * 「让我帮你查一下…」最后没下文就是永久留在群里的垃圾。
 * <p>
 * 需要用户确认时（审批、提问、计划确认），把问题作为当前气泡的收尾帧发出，并登记
 * {@link PendingInteraction}；之后的一切改走主动推送——收尾后的气泡不可再编辑。
 * 等待类挂起（wait_for）不登记交互，由作业扫描器恢复后继续在本出口输出。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
@Slf4j
public class AgentXImEventSink implements AgentXEventObserver {

    private static final int ARGUMENT_PREVIEW_LENGTH = 300;

    /** 本轮工具产出的媒体：fileId 去重，超过上限的后续产出不再推送 */
    private static final int MAX_OUTBOUND_MEDIA = 5;

    private final AgentXEventObserverRegistry observerRegistry;
    private final PendingInteractionRegistry interactionRegistry;
    private final ChannelReplyPort port;
    private final ReplyHandle handle;
    private final String sessionId;
    private final String conversationKey;
    private final Long connectionId;
    private final String ownerId;
    private final ChannelProperties properties;
    private final ChatFileAttachmentService attachmentService;
    private final boolean openBubbleOnStart;
    private final Runnable onSuspended;
    private final Runnable onFinish;

    /** 尚未定性的正文块：blockId → 累计文本，被工具调用打断即作废 */
    private final Map<String, StringBuilder> pending = new LinkedHashMap<>();

    private final Map<Long, ProducedMedia> producedMedia = new LinkedHashMap<>();

    private volatile String currentTurnId;
    private volatile PendingInteraction.Kind pendingKind;
    private volatile String suspendedNote;
    private boolean bubbleOpened;
    private boolean bubbleClosed;
    private boolean answerDelivered;
    private boolean finished;

    public AgentXImEventSink(AgentXEventObserverRegistry observerRegistry,
                             PendingInteractionRegistry interactionRegistry,
                             ChannelReplyPort port, ReplyHandle handle,
                             Long connectionId, String conversationKey, String ownerId, String sessionId,
                             ChannelProperties properties, ChatFileAttachmentService attachmentService,
                             boolean openBubbleOnStart, Runnable onSuspended, Runnable onFinish) {
        this.observerRegistry = observerRegistry;
        this.interactionRegistry = interactionRegistry;
        this.port = port;
        this.handle = handle;
        this.connectionId = connectionId;
        this.conversationKey = conversationKey;
        this.ownerId = ownerId;
        this.sessionId = sessionId;
        this.properties = properties;
        this.attachmentService = attachmentService;
        this.openBubbleOnStart = openBubbleOnStart;
        this.onSuspended = onSuspended;
        this.onFinish = onFinish;
    }

    @Override
    public void onEvent(AgentXEventRecord record) {
        if (record == null || !sessionId.equals(record.sessionId())) {
            return;
        }
        currentTurnId = record.turnId();
        Map<String, Object> payload = asMap(record.payloadJson());
        try {
            switch (record.type()) {
                case AgentXEventType.RUN_STARTED -> beginSegment();
                case AgentXEventType.TEXT_DELTA -> collectText(payload);
                case AgentXEventType.TOOL_CALL_START -> {
                    if (payload.get("source") == null) {
                        pending.clear();
                    }
                }
                case AgentXEventType.TOOL_RESULT_END -> {
                    if (payload.get("source") == null) {
                        collectArtifacts(payload.get("result"));
                    }
                }
                case AgentXEventType.APPROVAL_REQUIRED -> askApproval(payload);
                case AgentXEventType.APPROVAL_RESULT -> clearByResultKind(payload);
                case AgentXEventType.QUESTION_ASKED -> onQuestionAsked(payload);
                case AgentXEventType.QUESTION_ANSWERED ->
                        interactionRegistry.clear(conversationKey, PendingInteraction.Kind.QUESTION);
                case AgentXEventType.RUN_SUSPENDED -> onSuspended();
                case AgentXEventType.RUN_FINISHED -> onFinished(payload);
                case AgentXEventType.RUN_ERROR -> onError(payload);
                default -> {
                    // thinking / 计量 / 待办 / 插话等事件不打扰聊天窗口
                }
            }
        } catch (Exception e) {
            log.warn("IM 事件处理失败: sessionId={}, turnId={}, type={}, error={}",
                    sessionId, record.turnId(), record.type(), e.getMessage(), e);
        }
    }

    @Override
    public void onClosed() {
        // 新出口接管旧出口：旧问题已经无处作答，别让下一条消息被它吞掉
        if (pendingKind != null) {
            interactionRegistry.clear(conversationKey, pendingKind);
            pendingKind = null;
        }
    }

    private void beginSegment() {
        pending.clear();
        suspendedNote = null;
        answerDelivered = false;
        bubbleClosed = false;
        bubbleOpened = false;
        if (openBubbleOnStart) {
            openBubble();
        }
    }

    /**
     * 本轮开始：先占位，让 IM 侧知道消息收到了、正在处理。
     */
    private void openBubble() {
        if (handle == null || !handle.canStreamReply()) {
            return;
        }
        bubbleOpened = port.replyStream(handle, properties.getPlaceholderText(), false);
    }

    private void collectText(Map<String, Object> payload) {
        if (payload.get("source") != null) {
            return;
        }
        Object delta = payload.get("delta");
        if (delta == null) {
            return;
        }
        String blockId = payload.get("blockId") == null ? "" : String.valueOf(payload.get("blockId"));
        pending.computeIfAbsent(blockId, key -> new StringBuilder()).append(delta);
    }

    private void askApproval(Map<String, Object> payload) {
        String replyId = str(payload.get("replyId"));
        if (replyId == null) {
            return;
        }
        String kind = str(payload.get("kind"));
        if (ToolNames.PLAN_EXIT.equals(kind)) {
            String fileName = str(payload.get("planFileName"));
            String body = "计划待确认" + (fileName == null || fileName.isBlank() ? "" : "：" + fileName);
            registerDecision(PendingInteraction.Kind.PLAN_CONFIRM, replyId, body);
            return;
        }
        String body = "需要你的确认\n操作：" + toolNames(payload.get("toolCalls")) + "\n内容：" + toolInputPreview(payload.get("toolCalls"));
        registerDecision(PendingInteraction.Kind.APPROVAL, replyId, body);
    }

    private void onQuestionAsked(Map<String, Object> payload) {
        String kind = str(payload.get("kind"));
        if ("wait".equals(kind)) {
            suspendedNote = describeWait(payload);
            return;
        }
        String replyId = str(payload.get("replyId"));
        if (replyId == null) {
            return;
        }
        List<Map<String, Object>> questions = questionsOf(payload.get("toolCalls"));
        if (questions.isEmpty()) {
            log.warn("提问事件里没有可渲染的问题，跳过 IM 提问: conversation={}", conversationKey);
            return;
        }
        List<PendingInteraction.OptionRef> refs = new ArrayList<>();
        List<PendingInteraction.QuestionShape> shapes = new ArrayList<>();
        StringBuilder text = new StringBuilder("需要你回答\n");
        int number = 1;
        for (int i = 0; i < questions.size(); i++) {
            Map<String, Object> question = questions.get(i);
            String title = str(question.get("question"));
            text.append(i + 1).append("）").append(title == null ? "请补充信息" : title).append('\n');
            List<String> options = optionTexts(question.get("options"));
            for (String option : options) {
                text.append(number).append(". ").append(option).append('\n');
                refs.add(new PendingInteraction.OptionRef(number, i, option));
                number++;
            }
            shapes.add(new PendingInteraction.QuestionShape(i, boolValue(question.get("multiSelect")),
                    allowFreeText(question)));
        }
        text.append("\n").append(answerHint(shapes));
        register(PendingInteraction.Kind.QUESTION, replyId, refs, shapes, text.toString());
    }

    private void registerDecision(PendingInteraction.Kind kind, String interactionId, String body) {
        List<String> decisions = kind.decisions();
        StringBuilder text = new StringBuilder();
        if (body != null && !body.isBlank()) {
            text.append(body).append("\n\n");
        }
        for (int i = 0; i < decisions.size(); i++) {
            text.append("回复 ").append(i + 1).append(" ").append(decisions.get(i));
            if (i < decisions.size() - 1) {
                text.append("，");
            }
        }
        register(kind, interactionId, List.of(), List.of(), text.toString());
    }

    /**
     * 先登记再发送：等待方可能在发消息的当口就被答复，顺序反过来会留下已答复却仍在等的问题。
     */
    private void register(PendingInteraction.Kind kind, String interactionId,
                          List<PendingInteraction.OptionRef> options,
                          List<PendingInteraction.QuestionShape> questions, String text) {
        interactionRegistry.register(new PendingInteraction(interactionId, kind, connectionId, conversationKey,
                ownerId, sessionId, currentTurnId, System.currentTimeMillis(), options, questions));
        pendingKind = kind;
        deliver(text);
        answerDelivered = true;
    }

    private void clearByResultKind(Map<String, Object> payload) {
        String kind = str(payload.get("kind"));
        PendingInteraction.Kind cleared = ToolNames.PLAN_EXIT.equals(kind)
                ? PendingInteraction.Kind.PLAN_CONFIRM : PendingInteraction.Kind.APPROVAL;
        interactionRegistry.clear(conversationKey, cleared);
        if (pendingKind == cleared) {
            pendingKind = null;
        }
    }

    private void onSuspended() {
        if (pendingKind == null) {
            // wait_for 这类后台续跑的挂起：把「不是没答案，是还没到」说清楚
            deliverAnswer();
        }
        if (onSuspended != null) {
            onSuspended.run();
        }
    }

    private void onFinished(Map<String, Object> payload) {
        String status = str(payload.get("status"));
        clearPendingQuietly();
        if (AgentXTurnEntity.STATUS_CANCELLED.equals(status)) {
            deliverIfBuffered();
        } else {
            deliverAnswer();
            deliverProducedMedia();
        }
        finish();
    }

    private void onError(Map<String, Object> payload) {
        String message = str(payload.get("message"));
        if (message == null || message.isBlank()) {
            message = str(payload.get("title"));
        }
        String text = "本轮没有完成：" + (message == null || message.isBlank() ? Messages.UNKNOWN_ERROR : message);
        StringBuilder answer = new StringBuilder(text);
        String buffered = bufferedText();
        if (!buffered.isEmpty()) {
            answer.insert(0, buffered + "\n\n");
        }
        clearPendingQuietly();
        deliver(answer.toString());
        finish();
    }

    private void clearPendingQuietly() {
        PendingInteraction.Kind kind = pendingKind;
        pendingKind = null;
        if (kind != null) {
            interactionRegistry.clear(conversationKey, kind);
        }
    }

    /**
     * 一轮的结论：工具调用之后那几段正文，没有则用挂起说明，都没有则明确说明没结论。
     */
    private void deliverAnswer() {
        if (answerDelivered) {
            return;
        }
        answerDelivered = true;
        String answer = bufferedText();
        if (answer.isEmpty() && suspendedNote != null) {
            answer = suspendedNote;
        }
        if (answer.isEmpty()) {
            answer = "本轮没有产生可回复的结论，可以换个说法再问一次。";
        }
        deliver(answer);
    }

    /** 已取消的轮次只在确实产出了文字时回复，避免「停止」后再补一条无意义消息。 */
    private void deliverIfBuffered() {
        if (answerDelivered) {
            return;
        }
        answerDelivered = true;
        String answer = bufferedText();
        if (!answer.isEmpty()) {
            deliver(answer);
        }
    }

    private String bufferedText() {
        StringBuilder answer = new StringBuilder();
        pending.values().forEach(builder -> {
            if (!builder.isEmpty()) {
                answer.append(answer.isEmpty() ? "" : "\n\n").append(builder.toString().strip());
            }
        });
        pending.clear();
        return answer.toString();
    }

    /**
     * 有回调气泡就收尾在气泡上，气泡已锁定则改走主动推送。
     */
    private void deliver(String text) {
        if (text == null || text.isBlank()) {
            return;
        }
        if (!bubbleClosed && bubbleOpened && handle != null && handle.canStreamReply()) {
            port.replyStream(handle, text, true);
            bubbleClosed = true;
            return;
        }
        port.push(handle, null, text);
    }

    private void finish() {
        if (finished) {
            return;
        }
        finished = true;
        observerRegistry.unregister(sessionId, this);
        if (onFinish != null) {
            onFinish.run();
        }
    }

    /**
     * 挂起说明。wait_for 会把本轮交给后台作业续跑，IM 侧必须说清楚「不是没答案，是还没到」。
     */
    private String describeWait(Map<String, Object> payload) {
        String reason = str(payload.get("reason"));
        String nextCheckAt = str(payload.get("nextCheckAt"));
        StringBuilder text = new StringBuilder("本轮已挂起，等待");
        text.append(reason == null || reason.isBlank() ? "条件满足" : "：" + reason);
        if (nextCheckAt != null) {
            text.append("；后台会持续检查，出结果再告知你");
        }
        return text.toString();
    }

    private List<Map<String, Object>> questionsOf(Object toolCalls) {
        List<Map<String, Object>> result = new ArrayList<>();
        if (!(toolCalls instanceof List<?> calls)) {
            return result;
        }
        for (Object item : calls) {
            if (!(item instanceof Map<?, ?> call)) {
                continue;
            }
            Object input = call.get("input");
            if (!(input instanceof Map<?, ?> inputMap)) {
                continue;
            }
            Object questions = inputMap.get("questions");
            if (!(questions instanceof List<?> list)) {
                continue;
            }
            for (Object question : list) {
                if (question instanceof Map<?, ?> map) {
                    result.add(castMap(map));
                }
            }
        }
        return result;
    }

    private List<String> optionTexts(Object raw) {
        List<String> result = new ArrayList<>();
        if (!(raw instanceof List<?> list)) {
            return result;
        }
        for (Object item : list) {
            if (item != null) {
                result.add(String.valueOf(item));
            }
        }
        return result;
    }

    private boolean allowFreeText(Map<String, Object> question) {
        Object raw = question.get("allowFreeText");
        return raw == null || Boolean.parseBoolean(String.valueOf(raw));
    }

    private String answerHint(List<PendingInteraction.QuestionShape> shapes) {
        if (shapes.size() > 1) {
            return "请按编号回复，多选可用逗号分隔";
        }
        PendingInteraction.QuestionShape only = shapes.get(0);
        if (!only.allowCustomInput()) {
            return only.multiSelect() ? "请按编号回复，可逗号多选" : "请按编号回复";
        }
        return only.multiSelect()
                ? "回复编号选择（可逗号多选），或直接输入你的想法"
                : "回复编号选择，或直接输入你的想法";
    }

    private String toolNames(Object toolCalls) {
        if (!(toolCalls instanceof List<?> calls) || calls.isEmpty()) {
            return "工具调用";
        }
        List<String> names = new ArrayList<>();
        for (Object item : calls) {
            if (item instanceof Map<?, ?> call && call.get("name") != null) {
                names.add(String.valueOf(call.get("name")));
            }
        }
        return names.isEmpty() ? "工具调用" : String.join("、", names);
    }

    private String toolInputPreview(Object toolCalls) {
        if (!(toolCalls instanceof List<?> calls) || calls.isEmpty()) {
            return "（无参数）";
        }
        Object input = calls.get(0) instanceof Map<?, ?> call ? call.get("input") : null;
        if (input == null) {
            return "（无参数）";
        }
        String text = input instanceof String string ? string : writeJson(input);
        if (text == null || text.isBlank()) {
            return "（无参数）";
        }
        String single = text.replaceAll("\\s+", " ").strip();
        return single.length() <= ARGUMENT_PREVIEW_LENGTH ? single
                : single.substring(0, ARGUMENT_PREVIEW_LENGTH) + "…";
    }

    /**
     * 收集工具结果里的 fileAttachments：插件产出文件登记后回写的唯一契约，
     * 只认这个字段，不扫结果里的 URL。
     */
    private void collectArtifacts(Object raw) {
        Map<String, Object> result = asResultMap(raw);
        if (result == null || !(result.get("fileAttachments") instanceof List<?> items)) {
            return;
        }
        for (Object item : items) {
            if (producedMedia.size() >= MAX_OUTBOUND_MEDIA) {
                log.info("本轮产出媒体超过上限 {}，其余不再推送: conversation={}", MAX_OUTBOUND_MEDIA, conversationKey);
                return;
            }
            if (!(item instanceof Map<?, ?> rawItem)) {
                continue;
            }
            Map<String, Object> att = castMap(rawItem);
            Long fileId = asLong(att.get("fileId"));
            if (fileId == null || producedMedia.containsKey(fileId)) {
                continue;
            }
            String fileName = str(att.get("fileName"));
            String mimeType = str(att.get("mimeType"));
            Long fileSize = asLong(att.get("fileSize"));
            producedMedia.put(fileId, new ProducedMedia(fileId, fileName == null ? "file" : fileName,
                    mimeType == null ? FileMimeTypes.OCTET_STREAM : mimeType, fileSize == null ? 0 : fileSize));
        }
    }

    /**
     * 把本轮工具产出的文件推回聊天窗口；单个失败只记日志，不把已完成的回答变成错误。
     */
    private void deliverProducedMedia() {
        if (producedMedia.isEmpty() || port == null) {
            return;
        }
        for (ProducedMedia item : producedMedia.values()) {
            try {
                ChannelReplyPort.MediaSource source = new ChannelReplyPort.MediaSource() {
                    @Override
                    public byte[] read() throws Exception {
                        return attachmentService.readForSession(item.fileId(), sessionId);
                    }

                    @Override
                    public String accessUrl() {
                        return attachmentService.accessUrlFor(item.fileId(), sessionId);
                    }
                };
                boolean sent = port.pushMedia(handle, item.fileName(), item.mimeType(), item.fileSize(), source);
                log.info("产出媒体推送{}: conversation={}, fileId={}, name={}",
                        sent ? "已提交" : "未提交", conversationKey, item.fileId(), item.fileName());
            } catch (Exception e) {
                log.warn("产出媒体推送失败: conversation={}, fileId={}, error={}",
                        conversationKey, item.fileId(), e.getMessage());
            }
        }
    }

    private String writeJson(Object value) {
        try {
            return JsonUtils.obj2Json(value);
        } catch (Exception e) {
            return null;
        }
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> asMap(String json) {
        if (json == null || json.isBlank()) {
            return Map.of();
        }
        try {
            Map<String, Object> map = JsonUtils.json2Obj(json, Map.class);
            return map == null ? Map.of() : map;
        } catch (Exception e) {
            return Map.of();
        }
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> asResultMap(Object raw) {
        if (raw instanceof Map<?, ?> map) {
            return (Map<String, Object>) map;
        }
        if (raw instanceof String text && text.stripLeading().startsWith("{")) {
            try {
                return JsonUtils.json2Obj(text, Map.class);
            } catch (Exception e) {
                // 结果被截断时不是合法 JSON，跳过错过的产出收集即可
            }
        }
        return null;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> castMap(Map<?, ?> raw) {
        return (Map<String, Object>) raw;
    }

    private static boolean boolValue(Object value) {
        return value != null && Boolean.parseBoolean(String.valueOf(value));
    }

    private static Long asLong(Object value) {
        if (value instanceof Number number) {
            return number.longValue();
        }
        if (value == null) {
            return null;
        }
        try {
            return Long.parseLong(String.valueOf(value).trim());
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static String str(Object value) {
        return value == null ? null : String.valueOf(value);
    }

    /**
     * 工具产出的一个附件，只带定位信息，字节在真正发送时再读。
     */
    public record ProducedMedia(Long fileId, String fileName, String mimeType, long fileSize) {
    }
}
