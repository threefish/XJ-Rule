/**
 * Copyright 2025 threefish.
 * <p>
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 * <p>
 * http://www.apache.org/licenses/LICENSE-2.0
 */
package cn.xjbpm.rule.vo;

import cn.xjbpm.rule.repository.entity.MessageChannelEntity;
import cn.xjbpm.rule.repository.entity.MessageLogEntity;
import cn.xjbpm.rule.repository.enums.MessageChannelType;
import cn.xjbpm.rule.service.message.EmailChannelConfig;
import cn.xjbpm.rule.constant.TimeFormats;
import com.fasterxml.jackson.annotation.JsonFormat;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import lombok.Data;

import java.time.LocalDateTime;
import java.util.List;

/**
 * 消息推送通道视图对象
 *
 * @author 黄川 huchuc@vip.qq.com
 */
public class MessageChannelVO {

    @Data
    public static class Save {
        @JsonFormat(shape = JsonFormat.Shape.STRING)
        private Long id;

        @NotBlank
        private String name;

        @NotNull
        private String type;

        private String webhookUrl;

        private String secret;

        private String extraConfig;

        private Boolean enabled = true;

        private String remark;
    }

    @Data
    public static class ListItem {
        @JsonFormat(shape = JsonFormat.Shape.STRING)
        private Long id;

        private String name;

        private String type;

        private String typeLabel;

        private String webhookUrl;

        /** 列表展示用推送目标：邮件为 SMTP host:port，其余为脱敏 Webhook 地址 */
        private String target;

        private Boolean enabled;

        private String remark;

        /** 归属用户名；对话中只能使用自己名下的通道 */
        private String ownerId;

        /** 归属用户显示名，用户已删除时回落为用户名 */
        private String ownerDisplayName;

        @JsonFormat(pattern = TimeFormats.DATE_TIME_PATTERN, timezone = TimeFormats.ZONE_GMT8)
        private LocalDateTime createTime;

        @JsonFormat(pattern = TimeFormats.DATE_TIME_PATTERN, timezone = TimeFormats.ZONE_GMT8)
        private LocalDateTime updateTime;

        public static ListItem fromEntity(MessageChannelEntity entity) {
            if (entity == null) return null;
            ListItem item = new ListItem();
            item.setId(entity.getId());
            item.setName(entity.getName());
            item.setType(entity.getType().name());
            item.setTypeLabel(entity.getType().getLabel());
            item.setWebhookUrl(maskWebhookUrl(entity.getWebhookUrl()));
            item.setTarget(resolveTarget(entity));
            item.setEnabled(entity.getEnabled());
            item.setRemark(entity.getRemark());
            item.setOwnerId(entity.getOwnerId());
            item.setCreateTime(entity.getCreateTime());
            item.setUpdateTime(entity.getUpdateTime());
            return item;
        }

        static String maskWebhookUrl(String url) {
            if (url == null || url.length() <= 30) return url;
            return url.substring(0, 30) + "****";
        }

        private static String resolveTarget(MessageChannelEntity entity) {
            if (entity.getType() != MessageChannelType.EMAIL) {
                return maskWebhookUrl(entity.getWebhookUrl());
            }
            EmailChannelConfig config = EmailChannelConfig.parseOrNull(entity.getExtraConfig());
            return config == null || config.host().isBlank() ? "SMTP 未配置" : config.target();
        }
    }

    @Data
    public static class Detail {
        @JsonFormat(shape = JsonFormat.Shape.STRING)
        private Long id;

        private String name;

        private String type;

        private String webhookUrl;

        private String secret;

        private String extraConfig;

        private Boolean enabled;

        private String remark;

        /** 归属用户名 */
        private String ownerId;

        @JsonFormat(pattern = TimeFormats.DATE_TIME_PATTERN, timezone = TimeFormats.ZONE_GMT8)
        private LocalDateTime createTime;

        @JsonFormat(pattern = TimeFormats.DATE_TIME_PATTERN, timezone = TimeFormats.ZONE_GMT8)
        private LocalDateTime updateTime;

        public static Detail fromEntity(MessageChannelEntity entity) {
            if (entity == null) return null;
            Detail detail = new Detail();
            detail.setId(entity.getId());
            detail.setName(entity.getName());
            detail.setType(entity.getType().name());
            detail.setWebhookUrl(ListItem.maskWebhookUrl(entity.getWebhookUrl()));
            detail.setSecret(null);
            detail.setExtraConfig(entity.getExtraConfig());
            detail.setEnabled(entity.getEnabled());
            detail.setRemark(entity.getRemark());
            detail.setOwnerId(entity.getOwnerId());
            detail.setCreateTime(entity.getCreateTime());
            detail.setUpdateTime(entity.getUpdateTime());
            return detail;
        }
    }

    @Data
    public static class ToggleRequest {
        @JsonFormat(shape = JsonFormat.Shape.STRING)
        private Long id;
        private Boolean enabled;
    }

    @Data
    public static class TestRequest {
        @JsonFormat(shape = JsonFormat.Shape.STRING)
        private Long id;
        private String content;
        private String msgType;
        private String title;

        /** 邮件附件文件 ID（仅 EMAIL 通道生效） */
        private List<Long> fileIds;
    }

    @Data
    public static class TestResult {
        private boolean success;
        private String message;
        private String response;
    }

    @Data
    public static class LogItem {
        @JsonFormat(shape = JsonFormat.Shape.STRING)
        private Long id;

        @JsonFormat(shape = JsonFormat.Shape.STRING)
        private Long channelId;

        private String channelName;

        private String channelType;

        private String msgType;

        private String title;

        private String content;

        private Boolean success;

        private String errorMessage;

        private String source;

        @JsonFormat(pattern = TimeFormats.DATE_TIME_PATTERN, timezone = TimeFormats.ZONE_GMT8)
        private LocalDateTime createTime;

        public static LogItem fromEntity(MessageLogEntity entity) {
            if (entity == null) return null;
            LogItem item = new LogItem();
            item.setId(entity.getId());
            item.setChannelId(entity.getChannelId());
            item.setChannelName(entity.getChannelName());
            item.setChannelType(entity.getChannelType());
            item.setMsgType(entity.getMsgType());
            item.setTitle(entity.getTitle());
            item.setContent(entity.getContent());
            item.setSuccess(entity.getSuccess());
            item.setErrorMessage(entity.getErrorMessage());
            item.setSource(entity.getSource());
            item.setCreateTime(entity.getCreateTime());
            return item;
        }
    }
}
