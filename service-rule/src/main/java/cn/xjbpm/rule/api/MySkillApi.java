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

import cn.xjbpm.rule.constant.Messages;
import cn.xjbpm.rule.repository.entity.SkillEntity;
import cn.xjbpm.rule.security.RequireRole;
import cn.xjbpm.rule.service.SkillService;
import cn.xjbpm.rule.service.UserContext;
import cn.xjbpm.rule.vo.SkillVO;
import cn.xjbpm.rule.vo.common.IDRequestVO;
import cn.xjbpm.rule.vo.common.PageVO;
import cn.xjbpm.rule.vo.common.ResultVO;
import lombok.RequiredArgsConstructor;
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
 * 个人技能管理 API：只允许维护自己创建的技能，系统内置技能只读。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
@RequireRole(RequireRole.Role.ANY)
@RestController
@RequestMapping("/manage/me/skill")
@RequiredArgsConstructor
public class MySkillApi {

    private final SkillService skillService;

    @PostMapping("/page")
    public ResultVO<PageVO<SkillVO.ListItem>> page(Pageable pageable,
                                                   @RequestBody(required = false) SkillVO.ListItem query) {
        String username = UserContext.getUsername();
        if (username == null) {
            return ResultVO.fail(401, "未登录");
        }
        Page<SkillEntity> page = skillService.findOwnedPage(username, query, pageable);
        List<SkillVO.ListItem> voList = page.getContent().stream()
                .map(SkillVO.ListItem::fromEntity)
                .collect(Collectors.toList());
        return ResultVO.success(PageVO.of(page, voList));
    }

    @PostMapping("/builtin")
    public ResultVO<List<SkillVO.ListItem>> builtin() {
        List<SkillVO.ListItem> voList = skillService.listBuiltinEnabled().stream()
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

    @PostMapping("/toggle")
    public ResultVO<String> toggle(@Validated @RequestBody SkillVO.ToggleRequest request) {
        skillService.toggle(request.getId(), request.getEnabled());
        return ResultVO.success(Messages.OK);
    }
}
