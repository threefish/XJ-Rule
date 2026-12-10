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

import cn.xjbpm.rule.agentx.subagent.SubagentDefinitionService;
import cn.xjbpm.rule.constant.Messages;
import cn.xjbpm.rule.repository.entity.SubagentDefinitionEntity;
import cn.xjbpm.rule.security.RequireRole;
import cn.xjbpm.rule.vo.SubagentVO;
import cn.xjbpm.rule.vo.common.IDRequestVO;
import cn.xjbpm.rule.vo.common.PageVO;
import cn.xjbpm.rule.vo.common.ResultVO;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.stream.Collectors;

/**
 * 子智能体管理 API。
 * <p>
 * 定义是全局资源（P0 不区分个人归属），仅管理员可维护；对话侧每轮重新读取，
 * 保存后下一轮自动生效，无需刷新缓存。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
@Slf4j
@RequireRole(RequireRole.Role.ADMIN)
@RestController
@RequestMapping("/manage/ruleflow/subagent")
@RequiredArgsConstructor
public class SubagentManageApi {

    private final SubagentDefinitionService subagentDefinitionService;

    @PostMapping("/page")
    public ResultVO<PageVO<SubagentVO.ListItem>> page(Pageable pageable,
                                                      @RequestBody(required = false) SubagentVO.ListItem query) {
        Page<SubagentDefinitionEntity> page = subagentDefinitionService.findPage(query, pageable);
        List<SubagentVO.ListItem> voList = page.getContent().stream()
                .map(entity -> SubagentVO.ListItem.fromEntity(entity,
                        SubagentDefinitionService.toolCount(entity.getToolScope())))
                .collect(Collectors.toList());
        return ResultVO.success(PageVO.of(page, voList));
    }

    @PostMapping("/detail")
    public ResultVO<SubagentVO.Detail> detail(@Validated @RequestBody IDRequestVO request) {
        return ResultVO.success(subagentDefinitionService.detail(request.getId()));
    }

    @PostMapping("/save")
    public ResultVO<String> save(@Validated @RequestBody SubagentVO.Save request) {
        Long id = subagentDefinitionService.save(request);
        return ResultVO.success(String.valueOf(id));
    }

    @PostMapping("/delete")
    public ResultVO<String> delete(@Validated @RequestBody IDRequestVO request) {
        subagentDefinitionService.delete(request.getId());
        return ResultVO.success(Messages.OK);
    }

    @PostMapping("/toggle")
    public ResultVO<String> toggle(@Validated @RequestBody SubagentVO.ToggleRequest request) {
        subagentDefinitionService.toggle(request.getId(), request.getEnabled());
        return ResultVO.success(Messages.OK);
    }

    @PostMapping("/reset")
    public ResultVO<SubagentVO.Detail> reset(@Validated @RequestBody IDRequestVO request) {
        return ResultVO.success(subagentDefinitionService.reset(request.getId()));
    }
}
