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
package cn.xjbpm.rule.vo;

import cn.xjbpm.rule.agentx.chat.AgentXChatService;
import cn.xjbpm.rule.agentx.kernel.AgentXSelection;
import com.fasterxml.jackson.annotation.JsonInclude;
import lombok.Data;

import java.time.LocalDateTime;
import java.util.List;

/**
 * 智能助手对话请求与响应。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
public class AgentXChatVO {

    @Data
    public static class SendRequest {

        private String sessionId;

        private String model;

        private Long providerId;

        private String message;

        /** 本轮上下文选择；缺省表示沿用角色默认授权 */
        private AgentXSelection selection;

        /** 本轮计划模式；缺省沿用会话当前开关 */
        private Boolean planMode;
    }

    @Data
    public static class StopRequest {

        private String sessionId;
    }

    @Data
    public static class CompressRequest {

        private String sessionId;
    }

    @Data
    public static class InterjectRequest {

        private String sessionId;

        private String message;
    }

    @Data
    public static class InterjectCancelRequest {

        private String sessionId;

        private Long messageId;
    }

    @Data
    public static class ApproveRequest {

        private String sessionId;

        private String turnId;

        private boolean confirmed;

        private String reason;
    }

    @Data
    public static class AnswerRequest {

        private String sessionId;

        private String turnId;

        /** 整段回答文本；与 answers 至少提供一个 */
        private String answer;

        /** 逐题结构化答案；提供时后端据此拼接工具结果文本 */
        private List<AgentXChatService.QuestionAnswer> answers;
    }

    @Data
    public static class SendResult {

        private String sessionId;

        private String turnId;

        private String model;
    }

    /** waitCancelled 只在「等待中的回合被取消」时出现，保持原 Map.of 的键集合。 */
    @Data
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public static class StopResult {

        private String sessionId;

        private String turnId;

        private boolean cancelling;

        private Boolean waitCancelled;
    }

    @Data
    public static class InterjectResult {

        private String sessionId;

        private String turnId;

        private Long messageId;

        private boolean queued;
    }

    @Data
    public static class InterjectCancelResult {

        private String sessionId;

        private Long messageId;

        private boolean cancelled;
    }

    /** 审批与作答恢复后返回同一结构。 */
    @Data
    public static class ResumeResult {

        private String sessionId;

        private String turnId;

        private boolean resumed;
    }

    @Data
    public static class CompressResult {

        private String sessionId;

        private String trigger;

        private String summary;

        private String summaryId;

        private int historyMessages;

        private int historyTokensBefore;

        private int historyTokensAfter;

        private long contextAfter;

        private int messagesCompressed;

        private List<String> compressedIds;

        private long lastCompressedId;

        private int contextWindow;
    }

    /** 断线/刷新快照；没有运行中的回合时不返回 running。 */
    @Data
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public static class Snapshot {

        private SnapshotSession session;

        private List<SnapshotTurn> turns;

        private List<SnapshotMessage> messages;

        private List<SnapshotEvent> events;

        private long lastSeq;

        private SnapshotRunning running;
    }

    @Data
    public static class SnapshotSession {

        private String sessionId;

        private String title;

        private String model;

        private Long providerId;

        private Long mainAgentId;

        private String status;

        private boolean planMode;

        private String permissionMode;

        private List<String> permissionTools;

        private Object todos;

        private LocalDateTime updateTime;
    }

    @Data
    public static class SnapshotTurn {

        private String turnId;

        private String status;

        private String model;

        private Long tokensIn;

        private Long tokensOut;

        private String errorCode;

        private String errorMessage;

        private LocalDateTime createTime;

        private LocalDateTime finishedAt;
    }

    @Data
    public static class SnapshotMessage {

        private Long id;

        private String turnId;

        private String role;

        private String kind;

        private String content;

        private Object blocks;

        private boolean compressed;

        private LocalDateTime createTime;
    }

    @Data
    public static class SnapshotEvent {

        private long seq;

        private String turnId;

        private String type;

        private Object payload;

        private LocalDateTime createTime;
    }

    @Data
    public static class SnapshotRunning {

        private String turnId;

        private String text;

        private String thinking;
    }
}
