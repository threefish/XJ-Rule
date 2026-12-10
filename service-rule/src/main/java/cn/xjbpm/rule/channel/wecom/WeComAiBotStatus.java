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

package cn.xjbpm.rule.channel.wecom;

/**
 * 企微智能机器人长连接的运行时状态。
 * <p>
 * 这只是进程内事实，不落库：进程重启后回到未启动。只有 {@link Reason#ONLINE} 代表
 * 订阅成功、可以收发；退避重连期间槽位仍在，但不能再笼统展示成「已连接」。
 *
 * @param reason    状态原因
 * @param detail    最近一次错误或重连说明，可空，最多保留 {@value #MAX_DETAIL_LENGTH} 字
 * @param changedAt 状态变更时间（毫秒）
 * @author 黄川 huchuc@vip.qq.com
 */
public record WeComAiBotStatus(Reason reason, String detail, long changedAt) {

    private static final int MAX_DETAIL_LENGTH = 200;

    public WeComAiBotStatus {
        reason = reason == null ? Reason.NOT_STARTED : reason;
        detail = truncate(detail);
        if (changedAt <= 0) {
            changedAt = System.currentTimeMillis();
        }
    }

    /**
     * Reason服务
     *
     * @author 黄川 huchuc@vip.qq.com
     */
    public enum Reason {
        /** 订阅成功，链路可用 */
        ONLINE,
        /** 已开始建连，尚未收到订阅回执 */
        CONNECTING,
        /** 连接断开，正在退避重连 */
        RECONNECTING,
        /** 订阅回执失败，当前不会重试 */
        SUBSCRIBE_FAILED,
        /** 同一机器人已有新连接完成订阅，本实例永久停止 */
        KICKED,
        /** 重连时被出站策略拒绝，已停止 */
        EGRESS_DENIED,
        /** 主动停止 */
        STOPPED,
        /** 槽位存在但客户端还没创建，或从未启动 */
        NOT_STARTED,
        /** 连接记录在管理端被禁用 */
        DISABLED
    }

    public static WeComAiBotStatus of(Reason reason, String detail) {
        return new WeComAiBotStatus(reason, detail, System.currentTimeMillis());
    }

    public static WeComAiBotStatus online() {
        return of(Reason.ONLINE, null);
    }

    public static WeComAiBotStatus connecting() {
        return of(Reason.CONNECTING, "正在建立连接");
    }

    public static WeComAiBotStatus reconnecting(String cause, long delaySeconds) {
        String countdown = delaySeconds + " 秒后重连";
        return of(Reason.RECONNECTING, cause == null || cause.isBlank() ? countdown : cause + "，" + countdown);
    }

    public static WeComAiBotStatus subscribeFailed(Integer errcode, String errmsg) {
        StringBuilder detail = new StringBuilder("errcode=").append(errcode == null ? "未知" : errcode);
        if (errmsg != null && !errmsg.isBlank()) {
            detail.append("，errmsg=").append(errmsg);
        }
        return of(Reason.SUBSCRIBE_FAILED, detail.toString());
    }

    public static WeComAiBotStatus kicked() {
        return of(Reason.KICKED, "同一机器人已有新连接完成订阅，本实例已停止重连");
    }

    public static WeComAiBotStatus egressDenied(String detail) {
        return of(Reason.EGRESS_DENIED, detail);
    }

    public static WeComAiBotStatus stopped() {
        return of(Reason.STOPPED, "连接已停止");
    }

    public static WeComAiBotStatus notStarted() {
        return of(Reason.NOT_STARTED, null);
    }

    public static WeComAiBotStatus disabled() {
        return of(Reason.DISABLED, "连接已在管理端禁用");
    }

    /**
     * 是否真正可用：只有订阅成功才算已连接，退避期与订阅失败都不算。
     */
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
