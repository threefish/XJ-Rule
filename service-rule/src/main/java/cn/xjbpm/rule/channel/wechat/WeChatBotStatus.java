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

package cn.xjbpm.rule.channel.wechat;

/**
 * 个人微信长连接的运行时状态。
 * <p>
 * 进程内事实，不落库；只有 ONLINE 代表长轮询在正常收消息。
 *
 * @param reason    状态原因
 * @param detail    最近一次错误或说明，可空，最多 {@value #MAX_DETAIL_LENGTH} 字
 * @param changedAt 状态变更时间（毫秒）
 * @author 黄川 huchuc@vip.qq.com
 */
public record WeChatBotStatus(Reason reason, String detail, long changedAt) {

    private static final int MAX_DETAIL_LENGTH = 200;

    public WeChatBotStatus {
        reason = reason == null ? Reason.NOT_STARTED : reason;
        detail = truncate(detail);
        if (changedAt <= 0) {
            changedAt = System.currentTimeMillis();
        }
    }

    public enum Reason {
        /** 长轮询正常 */
        ONLINE,
        /** 正在建立首次轮询 */
        CONNECTING,
        /** 轮询失败，等待重试 */
        RECONNECTING,
        /** 登录态失效（-14），需重新扫码 */
        LOGIN_EXPIRED,
        /** 接入地址未通过出站策略 */
        EGRESS_DENIED,
        /** 主动停止 */
        STOPPED,
        /** 从未启动 */
        NOT_STARTED,
        /** 连接在管理端被禁用 */
        DISABLED
    }

    public static WeChatBotStatus of(Reason reason, String detail) {
        return new WeChatBotStatus(reason, detail, System.currentTimeMillis());
    }

    public static WeChatBotStatus online() {
        return of(Reason.ONLINE, null);
    }

    public static WeChatBotStatus connecting() {
        return of(Reason.CONNECTING, "正在建立长轮询");
    }

    public static WeChatBotStatus reconnecting(String cause, int delaySeconds) {
        String countdown = delaySeconds + " 秒后重试";
        return of(Reason.RECONNECTING, cause == null || cause.isBlank() ? countdown : cause + "，" + countdown);
    }

    public static WeChatBotStatus loginExpired(String detail) {
        return of(Reason.LOGIN_EXPIRED, detail);
    }

    public static WeChatBotStatus egressDenied(String detail) {
        return of(Reason.EGRESS_DENIED, detail);
    }

    public static WeChatBotStatus stopped() {
        return of(Reason.STOPPED, "连接已停止");
    }

    public static WeChatBotStatus notStarted() {
        return of(Reason.NOT_STARTED, null);
    }

    public static WeChatBotStatus disabled() {
        return of(Reason.DISABLED, "连接已在管理端禁用");
    }

    public boolean connected() {
        return reason == Reason.ONLINE;
    }

    private static String truncate(String detail) {
        if (detail == null) {
            return null;
        }
        String trimmed = detail.strip();
        if (trimmed.length() <= MAX_DETAIL_LENGTH) {
            return trimmed;
        }
        return trimmed.substring(0, MAX_DETAIL_LENGTH);
    }
}