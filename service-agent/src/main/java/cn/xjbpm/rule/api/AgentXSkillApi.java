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
import cn.xjbpm.rule.agentx.skill.AgentXSkillBridge;
import cn.xjbpm.rule.agentx.skill.AgentXSkillContent;
import cn.xjbpm.rule.agentx.skill.AgentXSkillItem;
import cn.xjbpm.rule.agentx.skill.AgentXSkillService;
import cn.xjbpm.rule.security.RequireRole;
import cn.xjbpm.rule.service.UserContext;
import cn.xjbpm.rule.vo.AgentXSkillVO;
import cn.xjbpm.rule.vo.common.ResultVO;
import cn.xjbpm.rule.constant.Messages;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * 智能助手：技能管理。
 * <p>
 * 个人技能按登录用户隔离；全局技能所有登录用户可读，写与删仅管理员。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
@RequireRole(RequireRole.Role.ANY)
@RestController
@RequestMapping("/api/agentx/skill")
@RequiredArgsConstructor
public class AgentXSkillApi {

    private final AgentXSkillService skillService;
    private final AgentXSkillBridge skillBridge;

    @PostMapping("/list")
    public ResultVO<List<AgentXSkillItem>> list(@RequestBody(required = false) AgentXSkillVO.ListRequest request) {
        String scope = request == null ? null : request.getScope();
        String username = requireUser();
        skillBridge.syncUser(username);
        return ResultVO.success(skillService.list(username, scope));
    }

    @PostMapping("/get")
    public ResultVO<AgentXSkillContent> get(@RequestBody AgentXSkillVO.SkillRequest request) {
        return ResultVO.success(skillService.read(requireUser(), request.getScope(),
                request.getName(), request.getFile()));
    }

    @PostMapping("/save")
    public ResultVO<AgentXSkillItem> save(@RequestBody AgentXSkillVO.SaveRequest request) {
        return ResultVO.success(skillService.save(requireUser(), UserContext.isAdmin(), request.getScope(),
                request.getName(), request.getDescription(), request.getBody()));
    }

    @PostMapping("/delete")
    public ResultVO<String> delete(@RequestBody AgentXSkillVO.SkillRequest request) {
        skillService.delete(requireUser(), UserContext.isAdmin(), request.getScope(), request.getName());
        return ResultVO.success(Messages.OK);
    }

    private String requireUser() {
        return UserContext.requireUsername(
                () -> new AgentXException(AgentXException.CODE_FORBIDDEN, Messages.NOT_LOGGED_IN));
    }
}
