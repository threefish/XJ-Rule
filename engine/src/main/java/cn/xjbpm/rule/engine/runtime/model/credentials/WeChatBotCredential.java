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

package cn.xjbpm.rule.engine.runtime.model.credentials;

import lombok.Data;

/**
 * 个人微信机器人（iLink 长连接）凭据。
 * <p>
 * 只能由扫码确认获得，botToken 等价于账号密钥，不允许出现在连接 content 或前端。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
@Data
public class WeChatBotCredential {

    /**
     * iLink 机器人令牌，所有请求的 Bearer 凭据
     */
    private String botToken;

    /**
     * 机器人唯一标识，用于同一账号重复扫码时复用凭据
     */
    private String ilinkBotId;

    /**
     * 扫码者（会话所有者）的微信用户标识，仅其私聊消息会被处理
     */
    private String ilinkUserId;

    /**
     * 该机器人实际接入地址，扫码确认时由服务端下发
     */
    private String baseUrl;

}