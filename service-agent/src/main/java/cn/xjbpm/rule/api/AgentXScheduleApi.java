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
import cn.xjbpm.rule.agentx.schedule.AgentXScheduleService;
import cn.xjbpm.rule.agentx.session.AgentXSessionService;
import cn.xjbpm.rule.constant.Messages;
import cn.xjbpm.rule.repository.entity.AgentXJobEntity;
import cn.xjbpm.rule.security.RequireRole;
import cn.xjbpm.rule.service.UserContext;
import cn.xjbpm.rule.vo.AgentXScheduleVO;
import cn.xjbpm.rule.vo.common.ResultVO;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * 智能助手：定时任务面板。
 * <p>
 * 只暴露本会话待触发的定时任务；归属按会话校验，等待作业不出现在这里（由回合内卡片承载）。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
@RequireRole(RequireRole.Role.ANY)
@RestController
@RequestMapping("/api/agentx/schedule")
@RequiredArgsConstructor
public class AgentXScheduleApi {

    private final AgentXScheduleService scheduleService;
    private final AgentXSessionService sessionService;

    @PostMapping("/list")
    public ResultVO<List<AgentXScheduleVO.ListItem>> list(
            @RequestBody AgentXScheduleVO.SessionRequest request) {
        String ownerId = requireUser();
        sessionService.getOwned(request.getSessionId(), ownerId, UserContext.isAdmin());
        return ResultVO.success(scheduleService.listSchedules(request.getSessionId()).stream()
                .map(AgentXScheduleVO.ListItem::from).toList());
    }

    @PostMapping("/cancel")
    public ResultVO<AgentXScheduleVO.CancelResult> cancel(@RequestBody AgentXScheduleVO.CancelRequest request) {
        String ownerId = requireUser();
        AgentXJobEntity job = scheduleService.find(request.getJobId())
                .orElseThrow(() -> new AgentXException(AgentXException.CODE_NOT_FOUND, "任务不存在"));
        sessionService.getOwned(job.getSessionId(), ownerId, UserContext.isAdmin());
        String reason = request.getReason() == null || request.getReason().isBlank()
                ? "用户在面板取消" : request.getReason().trim();
        AgentXJobEntity cancelled = scheduleService.cancelSchedule(job.getJobId(), job.getSessionId(), reason);
        return ResultVO.success(AgentXScheduleVO.CancelResult.from(cancelled, "已取消"));
    }

    private String requireUser() {
        return UserContext.requireUsername(
                () -> new AgentXException(AgentXException.CODE_FORBIDDEN, Messages.NOT_LOGGED_IN));
    }
}
