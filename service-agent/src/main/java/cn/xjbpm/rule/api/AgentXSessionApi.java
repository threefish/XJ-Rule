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
import cn.xjbpm.rule.agentx.mainagent.MainAgentDefinitionService;
import cn.xjbpm.rule.agentx.permission.AgentXPermissionMode;
import cn.xjbpm.rule.agentx.permission.AgentXPermissionPolicy;
import cn.xjbpm.rule.agentx.session.AgentXSessionService;
import cn.xjbpm.rule.constant.Messages;
import cn.xjbpm.rule.repository.entity.AgentXSessionEntity;
import cn.xjbpm.rule.security.RequireRole;
import cn.xjbpm.rule.service.UserContext;
import cn.xjbpm.rule.vo.AgentXSessionVO;
import cn.xjbpm.rule.vo.common.PageVO;
import cn.xjbpm.rule.vo.common.ResultVO;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 智能助手：会话管理。
 * <p>
 * 列表只返回当前登录用户自己的会话；管理员在对话页同样只看自己的。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
@Slf4j
@RequireRole(RequireRole.Role.ANY)
@RestController
@RequestMapping("/api/agentx/session")
@RequiredArgsConstructor
public class AgentXSessionApi {

    private final AgentXSessionService sessionService;
    private final MainAgentDefinitionService mainAgentDefinitionService;

    @PostMapping("/list")
    public ResultVO<PageVO<AgentXSessionVO.SessionItem>> list(Pageable pageable) {
        String ownerId = requireUser();
        Page<AgentXSessionEntity> page = sessionService.page(ownerId, false, pageable);
        return ResultVO.success(PageVO.of(page, page.getContent().stream().map(AgentXSessionVO.SessionItem::from).toList()));
    }

    @PostMapping("/create")
    public ResultVO<AgentXSessionVO.SessionItem> create(@RequestBody AgentXSessionVO.CreateRequest request) {
        String ownerId = requireUser();
        if (request.getMainAgentId() != null) {
            mainAgentDefinitionService.requireSelectable(request.getMainAgentId());
        }
        AgentXSessionEntity session = sessionService.create(ownerId, request.getTitle(),
                request.getModel(), request.getProviderId(), request.getMainAgentId());
        return ResultVO.success(AgentXSessionVO.SessionItem.from(session));
    }

    @PostMapping("/rename")
    public ResultVO<AgentXSessionVO.SessionItem> rename(@RequestBody AgentXSessionVO.RenameRequest request) {
        String ownerId = requireUser();
        return ResultVO.success(AgentXSessionVO.SessionItem.from(sessionService.rename(
                request.getSessionId(), ownerId, false, request.getTitle())));
    }

    @PostMapping("/delete")
    public ResultVO<String> delete(@RequestBody AgentXSessionVO.SessionRequest request) {
        String ownerId = requireUser();
        sessionService.delete(request.getSessionId(), ownerId, false);
        return ResultVO.success(Messages.OK);
    }

    @PostMapping("/plan-mode")
    public ResultVO<AgentXSessionVO.SessionItem> planMode(@RequestBody AgentXSessionVO.PlanModeRequest request) {
        String ownerId = requireUser();
        sessionService.getOwned(request.getSessionId(), ownerId, false);
        return ResultVO.success(AgentXSessionVO.SessionItem.from(
                sessionService.updatePlanMode(request.getSessionId(), request.isPlanMode())));
    }

    /** 切换会话使用的主智能体；下一轮构建 Agent 时生效。 */
    @PostMapping("/main-agent")
    public ResultVO<AgentXSessionVO.SessionItem> mainAgent(@RequestBody AgentXSessionVO.MainAgentRequest request) {
        String ownerId = requireUser();
        sessionService.getOwned(request.getSessionId(), ownerId, false);
        if (request.getMainAgentId() != null) {
            mainAgentDefinitionService.requireSelectable(request.getMainAgentId());
        }
        AgentXSessionEntity updated = sessionService.updateMainAgent(
                request.getSessionId(), request.getMainAgentId());
        log.info("切换会话主智能体: sessionId={}, owner={}, mainAgentId={}",
                request.getSessionId(), ownerId, request.getMainAgentId());
        return ResultVO.success(AgentXSessionVO.SessionItem.from(updated));
    }

    /** 切换会话权限模式；SELECTIVE 时同时保存审批工具白名单（null=默认全部写工具）。 */
    @PostMapping("/permission")
    public ResultVO<AgentXSessionVO.SessionItem> permission(@RequestBody AgentXSessionVO.PermissionRequest request) {
        String ownerId = requireUser();
        sessionService.getOwned(request.getSessionId(), ownerId, false);
        AgentXPermissionMode mode = AgentXPermissionMode.parse(request.getPermissionMode());
        String toolsJson = request.getPermissionTools() == null
                ? null
                : new AgentXPermissionPolicy(mode, request.getPermissionTools()).toolsJson();
        AgentXSessionEntity updated = sessionService.updatePermission(
                request.getSessionId(), mode.name(), toolsJson);
        log.info("切换会话权限模式: sessionId={}, owner={}, mode={}, tools={}",
                request.getSessionId(), ownerId, mode, request.getPermissionTools() == null ? "default" : "custom");
        return ResultVO.success(AgentXSessionVO.SessionItem.from(updated));
    }

    private String requireUser() {
        return UserContext.requireUsername(
                () -> new AgentXException(AgentXException.CODE_FORBIDDEN, Messages.NOT_LOGGED_IN));
    }
}
