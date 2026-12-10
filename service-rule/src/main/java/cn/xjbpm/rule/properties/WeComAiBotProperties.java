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
 * 企业微信智能机器人（长连接模式）配置属性。
 * <p>
 * 这里只放协议侧的时序与连接参数，密钥不放进来：BotID/Secret 属于凭据，
 * 存在 rule_credentials.auth_data（加密 + 版本化 + 掩码回读）。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
@Data
@Component
@ConfigurationProperties(prefix = "rule.channel.wecom-aibot")
public class WeComAiBotProperties {

    /**
     * 长连接地址。官方文档为 openws.work.weixin.qq.com，做成配置项便于代理或灰度切换
     */
    private String wsUrl = "wss://openws.work.weixin.qq.com";

    /**
     * 心跳间隔（秒）。官方建议 30s
     */
    private int heartbeatSeconds = 30;

    /**
     * 建立连接超时（秒）
     */
    private int connectTimeoutSeconds = 10;

    /**
     * 单帧发送等待上限（秒）。超时只让当前帧失败，不在这里触发重连：
     * 发送超时往往只是对端慢，贸然重连会与被顶号逻辑相互干扰。
     */
    private int sendTimeoutSeconds = 10;

    /**
     * 重连退避的起始间隔（秒），每次失败翻倍，直到 reconnectMaxSeconds
     */
    private int reconnectInitialSeconds = 2;

    /**
     * 重连退避的最大间隔（秒）
     */
    private int reconnectMaxSeconds = 60;

    /**
     * 出站帧队列长度。队列满时丢弃新帧并告警，避免无界队列撑爆堆
     */
    private int sendQueueSize = 512;

    /**
     * 流式气泡可用窗口（秒），从本轮第一帧流式内容算起。
     * <p>
     * 流式消息约 6 分钟到期，这里留出余量：超过它还没出结果就不再往这条气泡里写，
     * 改用主动推送送达——否则用户会永远停在「正在思考…」。
     */
    private int streamWindowSeconds = 300;

    /**
     * 单条 markdown 的 UTF-8 字节上限。
     * <p>
     * 企微侧按字节限制（约 4096 字节），一个汉字三个字节，所以分段必须按字节而不是字符算，
     * 这里再留出余量给标题与围栏补齐。
     */
    private int maxMarkdownBytes = 3600;
}
