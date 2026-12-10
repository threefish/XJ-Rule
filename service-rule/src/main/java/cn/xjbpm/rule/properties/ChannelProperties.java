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
package cn.xjbpm.rule.properties;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/**
 * IM 通道通用配置（与具体通道无关的部分）。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
@Data
@Component
@ConfigurationProperties(prefix = "rule.channel")
public class ChannelProperties {

    /**
     * 配对码有效期（小时）。用户要在工作日之外的时间绑定也不需要重新在微信里问一遍
     */
    private int pairingTtlHours = 24;

    /**
     * 会话轮次占位的失效时间（分钟）。超过它视为上一次轮次泄漏，允许新消息接管会话
     */
    private int turnStaleAfterMinutes = 30;

    /**
     * 单条回复的分段上限，通道自身上限更小时以通道为准
     */
    private int maxReplyLength = 4000;

    /**
     * 本轮开始时的占位文案。
     * <p>
     * IM 侧要求收到消息后很快先回一帧，而智能助手一轮要跑几分钟，所以先应一声再继续；
     * 这行字会留在聊天记录里，写得像人在说话，不要写成状态码。
     */
    private String placeholderText = "收到，我看一下…";

    /**
     * 联调回声模式：只回「收到: …」，不跑规则流也不跑智能助手。
     * <p>
     * 传输是否通与模型答得对不对是两件事，混在一起排查会互相遮蔽；
     * 先把收发链路单独验通，再关掉这个开关。
     */
    private boolean echoMode = false;
}
