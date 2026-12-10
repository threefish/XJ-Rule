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
 * 个人微信（腾讯 iLink 长连接）配置属性。
 * <p>
 * 协议为闭源实现，版本号与 agent 标识参与服务端兼容性判断，做成配置项便于灰度调整；
 * botToken 属于凭据，只存加密 auth_data，不在这里出现。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
@Data
@Component
@ConfigurationProperties(prefix = "rule.channel.wechat")
public class WeChatProperties {

    /**
     * 默认接入地址；扫码确认返回的 baseurl 优先
     */
    private String baseUrl = "https://ilinkai.weixin.qq.com";

    /**
     * 随请求上报的通道版本，格式与参考实现一致（主.次.修订[-后缀]）
     */
    private String channelVersion = "3.0.0-beta-1";

    /**
     * bot_agent 标识，最多 256 字节
     */
    private String botAgent = "rule-engine/1.0";

    /**
     * iLink-App-Id
     */
    private String ilinkAppId = "bot";

    /**
     * 首次长轮询的客户端等待上限（毫秒），之后以上游下发的 longpolling_timeout_ms 为准
     */
    private int initialLongPollTimeoutMs = 35_000;

    /**
     * 长轮询在服务端超时之上额外留的读取余量（毫秒）
     */
    private int pollReadBufferMs = 15_000;

    /**
     * 普通接口超时（秒）
     */
    private int requestTimeoutSeconds = 15;

    /**
     * 扫码状态单次上游查询上限（秒）。上游是 35s 长轮询，这里主动截断后返回当前快照
     */
    private int qrStatusTimeoutSeconds = 10;

    /**
     * 扫码登录会话有效期（分钟）
     */
    private int loginSessionTtlMinutes = 20;

    /**
     * 二维码过期后的自动刷新次数上限
     */
    private int maxQrRefreshCount = 3;

    /**
     * token 失效（-14）后的暂停时长（分钟）
     */
    private int staleTokenPauseMinutes = 60;

    /**
     * 出站队列长度，满时丢弃新消息并写失败流水
     */
    private int outboundQueueSize = 256;

    /**
     * 单条文本的字符上限；平台不支持编辑已发消息，超长只能分条
     */
    private int maxTextChars = 4000;

    /**
     * 微信 CDN 地址；扫码或上传接口返回的完整上传地址优先
     */
    private String cdnBaseUrl = "https://novac2c.cdn.weixin.qq.com/c2c";

    /**
     * 微信图片与文件上限，读取媒体前先按元数据拒绝
     */
    private long maxImageBytes = 10L * 1024 * 1024;
    private long maxFileBytes = 20L * 1024 * 1024;

    /**
     * CDN 上传与媒体发送超时（秒）
     */
    private int mediaRequestTimeoutSeconds = 60;
}