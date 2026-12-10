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

import cn.xjbpm.rule.channel.ChannelIdentityService;
import cn.xjbpm.rule.repository.entity.ChannelIdentityEntity;
import cn.xjbpm.rule.security.RequireRole;
import cn.xjbpm.rule.service.UserContext;
import cn.xjbpm.rule.vo.common.ResultVO;
import cn.xjbpm.rule.constant.Messages;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;

/**
 * 聊天账号绑定（个人中心）。
 * <p>
 * 绑定动作由用户本人完成：配对码是他在聊天软件里发消息拿到的，只有他知道这个码对应哪个聊天身份。
 * 因此这里只允许操作「当前登录账号」的绑定关系，不提供代别人绑定或全局查询。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
@Slf4j
@RequireRole(RequireRole.Role.ANY)
@RestController
@RequestMapping("/manage/channel-identity")
@RequiredArgsConstructor
public class ChannelIdentityApi {

    private final ChannelIdentityService identityService;

    /**
     * 用配对码把当前登录账号与微信身份绑定；重复绑定按最新一次覆盖
     */
    @PostMapping("/bind")
    public ResultVO<ChannelIdentityEntity> bind(@RequestBody Map<String, String> body) {
        String username = UserContext.getUsername();
        if (username == null) {
            return ResultVO.fail(401, "未登录");
        }
        try {
            ChannelIdentityEntity identity = identityService.bind(username, body.get("code"));
            log.info("用户绑定微信身份: user={}, channelUserId={}, connectionId={}",
                    username, identity.getChannelUserId(), identity.getConnectionId());
            return ResultVO.success(identity);
        } catch (IllegalArgumentException e) {
            return ResultVO.fail(400, e.getMessage());
        }
    }

    /**
     * 当前账号的全部通道绑定
     */
    @GetMapping("/list")
    public ResultVO<List<ChannelIdentityEntity>> list() {
        String username = UserContext.getUsername();
        if (username == null) {
            return ResultVO.fail(401, "未登录");
        }
        return ResultVO.success(identityService.listByOwner(username));
    }

    /**
     * 解绑。解掉之后该微信身份重新变为未绑定，下一次发消息只会拿到新的配对码
     */
    @PostMapping("/unbind")
    public ResultVO<String> unbind(@RequestBody Map<String, Long> body) {
        String username = UserContext.getUsername();
        if (username == null) {
            return ResultVO.fail(401, "未登录");
        }
        Long id = body.get("id");
        if (id == null) {
            return ResultVO.fail(400, "缺少绑定记录标识");
        }
        if (!identityService.unbind(username, id)) {
            return ResultVO.fail(404, "绑定关系不存在");
        }
        return ResultVO.success(Messages.OK);
    }
}
