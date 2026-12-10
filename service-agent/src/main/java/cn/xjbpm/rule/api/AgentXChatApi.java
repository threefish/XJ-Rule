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
package cn.xjbpm.rule.api;

import cn.xjbpm.rule.agentx.AgentXException;
import cn.xjbpm.rule.agentx.chat.AgentXChatService;
import cn.xjbpm.rule.security.RequireRole;
import cn.xjbpm.rule.service.UserContext;
import cn.xjbpm.rule.vo.AgentXChatVO;
import cn.xjbpm.rule.vo.common.ResultVO;
import cn.xjbpm.rule.constant.Messages;
import lombok.RequiredArgsConstructor;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

/**
 * 智能助手：发送、订阅、快照、停止。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
@RequireRole(RequireRole.Role.ANY)
@RestController
@RequestMapping("/api/agentx/chat")
@RequiredArgsConstructor
public class AgentXChatApi {

    private final AgentXChatService chatService;

    @PostMapping("/send")
    public ResultVO<AgentXChatVO.SendResult> send(@RequestBody AgentXChatVO.SendRequest request) {
        return ResultVO.success(chatService.send(requireUser(), request.getSessionId(),
                request.getModel(), request.getProviderId(), request.getMessage(),
                request.getSelection(), request.getPlanMode()));
    }

    @GetMapping(value = "/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter stream(@RequestParam String sessionId,
                             @RequestParam(required = false) Long after) {
        return chatService.stream(requireUser(), sessionId, after);
    }

    @GetMapping("/snapshot")
    public ResultVO<AgentXChatVO.Snapshot> snapshot(@RequestParam String sessionId) {
        return ResultVO.success(chatService.snapshot(requireUser(), sessionId));
    }

    @PostMapping("/stop")
    public ResultVO<AgentXChatVO.StopResult> stop(@RequestBody AgentXChatVO.StopRequest request) {
        return ResultVO.success(chatService.stop(requireUser(), request.getSessionId()));
    }

    /** 空闲时手动压缩：总结早期历史，返回摘要与压缩区间供前端绘制分割线。 */
    @PostMapping("/compress")
    public ResultVO<AgentXChatVO.CompressResult> compress(@RequestBody AgentXChatVO.CompressRequest request) {
        return ResultVO.success(chatService.compress(requireUser(), request.getSessionId()));
    }

    /** 执行中插话：下一次模型调用时注入，不打断当前生成。 */
    @PostMapping("/interject")
    public ResultVO<AgentXChatVO.InterjectResult> interject(@RequestBody AgentXChatVO.InterjectRequest request) {
        return ResultVO.success(chatService.interject(requireUser(), request.getSessionId(),
                request.getMessage()));
    }

    /** 撤回尚未注入的插话；已注入或回合已结束时返回 cancelled=false。 */
    @PostMapping("/interject/cancel")
    public ResultVO<AgentXChatVO.InterjectCancelResult> cancelInterject(
            @RequestBody AgentXChatVO.InterjectCancelRequest request) {
        return ResultVO.success(chatService.cancelInterjection(requireUser(), request.getSessionId(),
                request.getMessageId()));
    }

    /** 审批应答：允许或拒绝挂起的工具调用。 */
    @PostMapping("/approve")
    public ResultVO<AgentXChatVO.ResumeResult> approve(@RequestBody AgentXChatVO.ApproveRequest request) {
        return ResultVO.success(chatService.approve(requireUser(), request.getSessionId(),
                request.getTurnId(), request.isConfirmed(), request.getReason()));
    }

    /** 提问应答：把用户回答回填给挂起的外部工具。 */
    @PostMapping("/answer")
    public ResultVO<AgentXChatVO.ResumeResult> answer(@RequestBody AgentXChatVO.AnswerRequest request) {
        return ResultVO.success(chatService.answer(requireUser(), request.getSessionId(),
                request.getTurnId(), request.getAnswer(), request.getAnswers()));
    }

    private String requireUser() {
        return UserContext.requireUsername(
                () -> new AgentXException(AgentXException.CODE_FORBIDDEN, Messages.NOT_LOGGED_IN));
    }
}
