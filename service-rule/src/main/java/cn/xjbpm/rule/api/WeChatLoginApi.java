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
import cn.xjbpm.rule.service.WeChatLoginService;
import cn.xjbpm.rule.vo.WeChatLoginVO;
import cn.xjbpm.rule.vo.common.ResultVO;
import lombok.AllArgsConstructor;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 个人微信扫码登录 API。
 * <p>
 * 只返回二维码内容与状态；上游 qrcode 令牌与 bot_token 留在服务端。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
@RequireRole(RequireRole.Role.ADMIN)
@RestController
@RequestMapping("/manage/ruleflow/wechat")
@AllArgsConstructor
public class WeChatLoginApi {

    private final WeChatLoginService weChatLoginService;

    @PostMapping("/login/start")
    public ResultVO<WeChatLoginVO.Session> start(@RequestBody WeChatLoginVO.StartRequest request) {
        return ResultVO.success(weChatLoginService.start(request == null ? null : request.getConnectionId()));
    }

    @PostMapping("/login/status")
    public ResultVO<WeChatLoginVO.Session> status(@Validated @RequestBody WeChatLoginVO.StatusRequest request) {
        return ResultVO.success(weChatLoginService.status(request.getLoginId(), request.getVerifyCode()));
    }

    @PostMapping("/login/cancel")
    public ResultVO<Boolean> cancel(@Validated @RequestBody WeChatLoginVO.CancelRequest request) {
        weChatLoginService.cancel(request.getLoginId());
        return ResultVO.success(true);
    }
}