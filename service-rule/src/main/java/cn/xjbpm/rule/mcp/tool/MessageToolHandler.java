/**
 * Copyright 2025 threefish.
 * <p>
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 * <p>
 * http://www.apache.org/licenses/LICENSE-2.0
 */
package cn.xjbpm.rule.mcp.tool;

import cn.xjbpm.rule.mcp.converter.McpResponseConverter;
import cn.xjbpm.rule.repository.entity.MessageChannelEntity;
import cn.xjbpm.rule.repository.enums.MessageChannelType;
import cn.xjbpm.rule.service.MessageChannelService;
import cn.xjbpm.rule.service.message.MessageSendResult;
import io.modelcontextprotocol.server.McpSyncServerExchange;
import io.modelcontextprotocol.spec.McpSchema;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * 消息推送 Tool 处理器
 * <p>
 * 只暴露当前用户名下的通道：管理员在对话中也只能使用自己创建的通道。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
@Slf4j
@RequiredArgsConstructor
public class MessageToolHandler {

    private final MessageChannelService messageChannelService;

    /**
     * 列出当前用户已启用的消息通道
     */
    public McpSchema.CallToolResult listChannels(McpSyncServerExchange exchange, Map<String, Object> args) {
        try {
            List<MessageChannelEntity> channels = messageChannelService.listOwnedEnabled();

            var items = channels.stream()
                    .map(e -> Map.of(
                            "name", e.getName(),
                            "type", e.getType().name(),
                            "typeLabel", e.getType().getLabel(),
                            "supportsAttachments", e.getType() == MessageChannelType.EMAIL,
                            "remark", e.getRemark() != null ? e.getRemark() : ""
                    ))
                    .collect(Collectors.toList());

            return McpResponseConverter.success(Map.of(
                    "total", items.size(),
                    "items", items
            ));
        } catch (Exception e) {
            return McpResponseConverter.error(e);
        }
    }

    /**
     * 发送消息到指定通道
     */
    public McpSchema.CallToolResult sendMessage(McpSyncServerExchange exchange, Map<String, Object> args) {
        try {
            String channel = McpResponseConverter.getStringParam(args, "channel");
            String content = McpResponseConverter.getStringParam(args, "content");
            String msgType = McpResponseConverter.getStringParam(args, "msgType");
            String title = McpResponseConverter.getStringParam(args, "title");
            List<Long> fileIds = McpResponseConverter.getLongListParam(args, "fileIds");
            String recipients = resolveRecipients(args.get("to"));

            if (channel == null || channel.isEmpty()) {
                return McpResponseConverter.error("参数 channel 不能为空");
            }
            if (content == null || content.isEmpty()) {
                return McpResponseConverter.error("参数 content 不能为空");
            }
            Object rawFileIds = args.get("fileIds");
            boolean hasRawFileIds = rawFileIds instanceof java.util.Collection<?> c
                    ? !c.isEmpty() : rawFileIds != null && !rawFileIds.toString().isBlank();
            if (hasRawFileIds && fileIds.isEmpty()) {
                return McpResponseConverter.error("参数 fileIds 格式不正确，应为文件ID数组");
            }

            log.info("Agent 发送消息: channel={}, msgType={}, to={}, attachments={}",
                    channel, msgType, recipients, fileIds.size());
            MessageSendResult result = messageChannelService.sendByChannelName(
                    channel, content, msgType, title, "REACT_AGENT", fileIds, recipients);

            return McpResponseConverter.success(Map.of(
                    "success", result.success(),
                    "channel", channel,
                    "attachments", fileIds.size(),
                    "to", recipients != null ? recipients : "",
                    "message", result.success() ? "消息发送成功" : "消息发送失败",
                    "error", result.errorMessage() != null ? result.errorMessage() : "",
                    "response", result.response() != null ? McpResponseConverter.truncate(result.response(), 500) : ""
            ));
        } catch (Exception e) {
            return McpResponseConverter.error(e);
        }
    }

    /**
     * 收件人参数兼容字符串与数组两种写法；空值表示沿用通道默认收件人
     */
    private String resolveRecipients(Object raw) {
        if (raw == null) {
            return null;
        }
        if (raw instanceof java.util.Collection<?> collection) {
            String joined = collection.stream()
                    .filter(java.util.Objects::nonNull)
                    .map(Object::toString)
                    .map(String::trim)
                    .filter(item -> !item.isEmpty())
                    .collect(java.util.stream.Collectors.joining(","));
            return joined.isEmpty() ? null : joined;
        }
        String text = raw.toString().trim();
        return text.isEmpty() ? null : text;
    }
}
