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

import cn.xjbpm.rule.security.RequireRole;
import cn.xjbpm.rule.service.SysUserService;
import cn.xjbpm.rule.service.UserContext;
import cn.xjbpm.rule.vo.LoginVO;
import cn.xjbpm.rule.vo.UserVO;
import cn.xjbpm.rule.vo.common.ResultVO;
import cn.xjbpm.rule.constant.Messages;
import lombok.RequiredArgsConstructor;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 当前登录用户资料
 *
 * @author 黄川 huchuc@vip.qq.com
 */
@RequireRole(RequireRole.Role.ANY)
@RestController
@RequestMapping("/manage")
@RequiredArgsConstructor
public class ProfileApi {

    private final SysUserService sysUserService;

    @GetMapping("/me")
    public ResultVO<LoginVO.Profile> me() {
        String username = UserContext.getUsername();
        if (username == null) {
            return ResultVO.fail(401, "未登录");
        }
        return ResultVO.success(sysUserService.profile(username));
    }

    /**
     * 自助改密：校验当前密码，成功后撤销全部旧令牌
     */
    @PostMapping("/me/password")
    public ResultVO<String> changePassword(@Validated @RequestBody UserVO.ChangePasswordRequest request) {
        String username = UserContext.getUsername();
        if (username == null) {
            return ResultVO.fail(401, "未登录");
        }
        try {
            sysUserService.changePassword(username, request);
            return ResultVO.success(Messages.OK);
        } catch (IllegalArgumentException e) {
            return ResultVO.fail(400, e.getMessage());
        }
    }

    @PostMapping("/me/profile")
    public ResultVO<String> updateProfile(@Validated @RequestBody UserVO.UpdateProfileRequest request) {
        String username = UserContext.getUsername();
        if (username == null) {
            return ResultVO.fail(401, "未登录");
        }
        sysUserService.updateDisplayName(username, request.getDisplayName());
        return ResultVO.success(Messages.OK);
    }

    /**
     * 设置长任务完成通知通道；channelId 为空表示关闭推送（仅保留站内提醒）
     */
    @PostMapping("/me/notify-channel")
    public ResultVO<String> updateNotifyChannel(@RequestBody java.util.Map<String, Long> body) {
        String username = UserContext.getUsername();
        if (username == null) {
            return ResultVO.fail(401, "未登录");
        }
        try {
            sysUserService.updateNotifyChannel(username, body.get("channelId"));
            return ResultVO.success(Messages.OK);
        } catch (IllegalArgumentException e) {
            return ResultVO.fail(400, e.getMessage());
        }
    }

    /**
     * 退出登录：递增令牌版本，使当前及之前签发的令牌全部失效
     */
    @PostMapping("/logout")
    public ResultVO<String> logout() {
        String username = UserContext.getUsername();
        if (username != null) {
            sysUserService.revokeTokens(username);
        }
        return ResultVO.success(Messages.OK);
    }
}
