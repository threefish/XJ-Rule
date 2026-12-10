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
 * 企业微信智能机器人（长连接模式）凭据。
 * 长连接专用密钥，与接收 URL 方式的 Token/EncodingAESKey 不是同一套。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
@Data
public class WecomAiBotCredential {

    /**
     * 智能机器人唯一标识 (BotID)
     */
    private String botId;

    /**
     * 长连接专用密钥 (Secret)
     */
    private String secret;

}
