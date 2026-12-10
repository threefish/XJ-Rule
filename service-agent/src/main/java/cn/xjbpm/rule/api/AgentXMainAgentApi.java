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

import cn.xjbpm.rule.agentx.mainagent.MainAgentDefinitionService;
import cn.xjbpm.rule.security.RequireRole;
import cn.xjbpm.rule.vo.MainAgentVO;
import cn.xjbpm.rule.vo.common.ResultVO;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * 智能助手：对话页可用的主智能体目录。
 * <p>
 * 只返回启用中的主智能体；配置维护走管理端接口。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
@RequireRole(RequireRole.Role.ANY)
@RestController
@RequestMapping("/api/agentx/main-agent")
@RequiredArgsConstructor
public class AgentXMainAgentApi {

    private final MainAgentDefinitionService mainAgentDefinitionService;

    @PostMapping("/list")
    public ResultVO<List<MainAgentVO.ListItem>> list() {
        return ResultVO.success(mainAgentDefinitionService.enabledList());
    }
}
