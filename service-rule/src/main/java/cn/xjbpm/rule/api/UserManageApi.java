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

import cn.xjbpm.rule.repository.entity.SysRoleEntity;
import cn.xjbpm.rule.repository.entity.SysUserEntity;
import cn.xjbpm.rule.security.RequireRole;
import cn.xjbpm.rule.service.LoginAttemptService;
import cn.xjbpm.rule.service.SysUserService;
import cn.xjbpm.rule.vo.UserVO;
import cn.xjbpm.rule.vo.common.IDRequestVO;
import cn.xjbpm.rule.vo.common.PageVO;
import cn.xjbpm.rule.vo.common.ResultVO;
import cn.xjbpm.rule.constant.Messages;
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
import java.util.Map;

/**
 * 系统用户管理 API（仅管理员可访问）
 *
 * @author 黄川 huchuc@vip.qq.com
 */
@Slf4j
@RequireRole(RequireRole.Role.ADMIN)
@RestController
@RequestMapping("/manage/system/user")
@RequiredArgsConstructor
public class UserManageApi {

    private final SysUserService sysUserService;
    private final LoginAttemptService loginAttemptService;

    @PostMapping("/page")
    public ResultVO<PageVO<UserVO.ListItem>> page(Pageable pageable,
                                                  @RequestBody(required = false) UserVO.Query query) {
        Page<SysUserEntity> page = sysUserService.page(query, pageable.getPageNumber(), pageable.getPageSize());
        Map<Long, SysRoleEntity> roles = sysUserService.roleMap();
        List<UserVO.ListItem> items = page.getContent().stream()
                .map(user -> UserVO.ListItem.fromEntity(user, roles.get(user.getRoleId()),
                        loginAttemptService.accountAtLimit(user.getUsername())))
                .toList();
        return ResultVO.success(PageVO.of(page, items));
    }

    @PostMapping("/save")
    public ResultVO<String> save(@Validated @RequestBody UserVO.SaveRequest request) {
        SysUserEntity saved = sysUserService.save(request);
        return ResultVO.success(String.valueOf(saved.getId()));
    }

    /**
     * 重置为系统随机密码，返回明文供管理员一次性转达
     */
    @PostMapping("/reset-password")
    public ResultVO<String> resetPassword(@Validated @RequestBody UserVO.ResetPasswordRequest request) {
        return ResultVO.success(sysUserService.resetPassword(request));
    }

    @PostMapping("/toggle")
    public ResultVO<String> toggle(@Validated @RequestBody UserVO.ToggleRequest request) {
        sysUserService.toggle(request);
        return ResultVO.success(Messages.OK);
    }

    @PostMapping("/delete")
    public ResultVO<String> delete(@Validated @RequestBody IDRequestVO request) {
        sysUserService.delete(request.getId());
        return ResultVO.success(Messages.OK);
    }

    /**
     * 解除登录失败锁定（仅账号维度；IP 维度随窗口自然过期）
     */
    @PostMapping("/unlock-login")
    public ResultVO<String> unlockLogin(@RequestBody Map<String, String> body) {
        String username = body.get("username");
        if (username == null || username.isBlank()) {
            return ResultVO.fail(400, "用户名不能为空");
        }
        loginAttemptService.unlock(username.trim());
        log.info("管理员解除登录锁定: username={}", username);
        return ResultVO.success(Messages.OK);
    }
}
