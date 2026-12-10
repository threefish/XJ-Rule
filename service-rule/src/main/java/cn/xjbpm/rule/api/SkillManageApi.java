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

import cn.xjbpm.rule.repository.entity.SkillEntity;
import cn.xjbpm.rule.security.RequireRole;
import cn.xjbpm.rule.service.SkillService;
import cn.xjbpm.rule.vo.SkillVO;
import cn.xjbpm.rule.vo.common.IDRequestVO;
import cn.xjbpm.rule.vo.common.PageVO;
import cn.xjbpm.rule.vo.common.ResultVO;
import cn.xjbpm.rule.constant.Messages;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * 技能管理 API
 *
 * @author 黄川 huchuc@vip.qq.com
 */
@Slf4j
@RequireRole(RequireRole.Role.ADMIN)
@RestController
@RequestMapping("/manage/ruleflow/skill")
@RequiredArgsConstructor
public class SkillManageApi {

    private final SkillService skillService;

    @PostMapping("/page")
    public ResultVO<PageVO<SkillVO.ListItem>> page(Pageable pageable, @RequestBody(required = false) SkillVO.ListItem query) {
        Page<SkillEntity> page = skillService.findPage(query, pageable);
        Set<String> baselineKeys = skillService.baselineKeys();
        List<SkillVO.ListItem> voList = page.getContent().stream()
                .map(SkillVO.ListItem::fromEntity)
                .collect(Collectors.toList());
        skillService.fillOwnerDisplayNames(voList);
        voList.forEach(item -> item.setHasBaseline(baselineKeys.contains(item.getSkillKey())));
        return ResultVO.success(PageVO.of(page, voList));
    }

    @RequireRole(RequireRole.Role.ANY)
    @PostMapping("/list")
    public ResultVO<List<SkillVO.ListItem>> list() {
        // 对话技能选择器：内置 + 当前用户创建的技能
        List<SkillEntity> list = skillService.listVisibleEnabled();
        List<SkillVO.ListItem> voList = list.stream()
                .map(SkillVO.ListItem::fromEntity)
                .collect(Collectors.toList());
        return ResultVO.success(voList);
    }

    @PostMapping("/detail")
    public ResultVO<SkillVO.Detail> detail(@Validated @RequestBody IDRequestVO request) {
        return ResultVO.success(skillService.detail(request.getId()));
    }

    @PostMapping("/save")
    public ResultVO<String> save(@Validated @RequestBody SkillVO.Save request) {
        Long id = skillService.save(request);
        return ResultVO.success(String.valueOf(id));
    }

    @PostMapping("/delete")
    public ResultVO<String> delete(@Validated @RequestBody IDRequestVO request) {
        skillService.delete(request.getId());
        return ResultVO.success(Messages.OK);
    }

    @PostMapping("/reset")
    public ResultVO<SkillVO.Detail> reset(@Validated @RequestBody IDRequestVO request) {
        return ResultVO.success(skillService.resetBuiltin(request.getId()));
    }

    @PostMapping("/toggle")
    public ResultVO<String> toggle(@Validated @RequestBody SkillVO.ToggleRequest request) {
        skillService.toggle(request.getId(), request.getEnabled());
        return ResultVO.success(Messages.OK);
    }

    @GetMapping("/categories")
    public ResultVO<List<String>> categories() {
        return ResultVO.success(skillService.listCategories());
    }
}
