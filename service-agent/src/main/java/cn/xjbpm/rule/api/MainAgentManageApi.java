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
import cn.xjbpm.rule.constant.Messages;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * 主智能体管理 API。
 * <p>
 * 仅管理员可维护；对话页按会话选择主智能体，保存或切换后下一轮自动生效。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
@Slf4j
@RequireRole(RequireRole.Role.ADMIN)
@RestController
@RequestMapping("/manage/ruleflow/main-agent")
@RequiredArgsConstructor
public class MainAgentManageApi {

    private final MainAgentDefinitionService mainAgentDefinitionService;

    @PostMapping("/list")
    public ResultVO<List<MainAgentVO.ListItem>> list() {
        return ResultVO.success(mainAgentDefinitionService.list());
    }

    @PostMapping("/detail")
    public ResultVO<MainAgentVO.Detail> detail(@RequestBody(required = false) MainAgentVO.IdRequest request) {
        return ResultVO.success(mainAgentDefinitionService.detail(request == null ? null : request.getId()));
    }

    @PostMapping("/save")
    public ResultVO<MainAgentVO.Detail> save(@Validated @RequestBody MainAgentVO.Save request) {
        return ResultVO.success(mainAgentDefinitionService.save(request));
    }

    @PostMapping("/reset")
    public ResultVO<MainAgentVO.Detail> reset(@RequestBody(required = false) MainAgentVO.IdRequest request) {
        return ResultVO.success(mainAgentDefinitionService.reset(request == null ? null : request.getId()));
    }

    @PostMapping("/toggle")
    public ResultVO<MainAgentVO.Detail> toggle(@RequestBody MainAgentVO.ToggleRequest request) {
        return ResultVO.success(mainAgentDefinitionService.toggle(request.getId(), request.isEnabled()));
    }

    @PostMapping("/delete")
    public ResultVO<String> delete(@RequestBody MainAgentVO.IdRequest request) {
        mainAgentDefinitionService.delete(request.getId());
        return ResultVO.success(Messages.OK);
    }
}
