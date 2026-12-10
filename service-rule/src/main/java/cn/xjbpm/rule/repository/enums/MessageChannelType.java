/**
 * Copyright 2025 threefish.
 * <p>
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 * <p>
 * http://www.apache.org/licenses/LICENSE-2.0
 */
package cn.xjbpm.rule.repository.enums;

import lombok.Getter;

/**
 * 消息通道类型枚举
 *
 * @author 黄川 huchuc@vip.qq.com
 */
@Getter
public enum MessageChannelType {

    DINGTALK("钉钉"),
    FEISHU("飞书"),
    WECOM("企业微信"),
    SLACK("Slack"),
    DISCORD("Discord"),
    TELEGRAM("Telegram"),
    TEAMS("Microsoft Teams"),
    GENERIC("自定义 Webhook"),
    EMAIL("邮件");

    private final String label;

    MessageChannelType(String label) {
        this.label = label;
    }
}
