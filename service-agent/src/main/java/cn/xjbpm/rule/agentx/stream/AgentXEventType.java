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
package cn.xjbpm.rule.agentx.stream;

import java.util.Set;

/**
 * 智能助手 的事件协议（后端 → 前端）。
 * <p>
 * 语义事件落库用于断线重放；增量事件只走内存与 SSE，正文由 checkpoint 与 ring buffer 补齐。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
public final class AgentXEventType {

    // ---- 轮次 ----
    public static final String RUN_STARTED = "run_started";
    public static final String RUN_FINISHED = "run_finished";
    public static final String RUN_ERROR = "run_error";
    public static final String RUN_SUSPENDED = "run_suspended";
    public static final String RESYNC = "resync";
    public static final String HEARTBEAT = "heartbeat";
    /** 模型调用临时失败，正在重试（瞬时提示，不落库） */
    public static final String RETRY = "retry";

    // ---- 正文 / 思考 ----
    public static final String TEXT_DELTA = "text_delta";
    public static final String TEXT_CHECKPOINT = "text_checkpoint";
    public static final String THINKING_DELTA = "thinking_delta";

    // ---- 工具 ----
    public static final String TOOL_CALL_START = "tool_call_start";
    public static final String TOOL_CALL_DELTA = "tool_call_delta";
    public static final String TOOL_CALL_END = "tool_call_end";
    public static final String TOOL_RESULT_START = "tool_result_start";
    public static final String TOOL_RESULT_DELTA = "tool_result_delta";
    public static final String TOOL_RESULT_END = "tool_result_end";

    // ---- HITL ----
    public static final String APPROVAL_REQUIRED = "approval_required";
    public static final String APPROVAL_RESULT = "approval_result";
    public static final String QUESTION_ASKED = "question_asked";
    public static final String QUESTION_ANSWERED = "question_answered";

    // ---- 插话 ----
    /** 插话已随下一次模型调用注入；前端据此把排队卡移入消息流 */
    public static final String INTERJECTION_INJECTED = "interjection_injected";

    // ---- 计划 / 待办 / 上下文 ----
    public static final String PLAN_UPDATED = "plan_updated";
    public static final String TODO_UPDATED = "todo_updated";
    public static final String CONTEXT_USAGE = "context_usage";
    public static final String CONTEXT_COMPRESSED = "context_compressed";

    // ---- 子代理 / 产出 / 定时 ----
    public static final String SUBAGENT_STARTED = "subagent_started";
    public static final String SUBAGENT_PROGRESS = "subagent_progress";
    public static final String SUBAGENT_FINISHED = "subagent_finished";
    public static final String ARTIFACT_CREATED = "artifact_created";
    public static final String SCHEDULE_CREATED = "schedule_created";
    public static final String SCHEDULE_FIRED = "schedule_fired";
    public static final String SCHEDULE_CANCELLED = "schedule_cancelled";
    public static final String WAIT_PROGRESS = "wait_progress";

    /** 需要落库参与重放的事件 */
    private static final Set<String> PERSISTENT = Set.of(
            RUN_STARTED, RUN_FINISHED, RUN_ERROR, RUN_SUSPENDED, RESYNC,
            TEXT_CHECKPOINT,
            TOOL_CALL_START, TOOL_CALL_END, TOOL_RESULT_START, TOOL_RESULT_END,
            APPROVAL_REQUIRED, APPROVAL_RESULT, QUESTION_ASKED, QUESTION_ANSWERED,
            INTERJECTION_INJECTED,
            PLAN_UPDATED, TODO_UPDATED, CONTEXT_USAGE,
            SUBAGENT_STARTED, SUBAGENT_FINISHED,
            ARTIFACT_CREATED, SCHEDULE_CREATED, SCHEDULE_FIRED, SCHEDULE_CANCELLED,
            WAIT_PROGRESS);

    private AgentXEventType() {
    }

    public static boolean persistent(String type) {
        return PERSISTENT.contains(type);
    }
}
