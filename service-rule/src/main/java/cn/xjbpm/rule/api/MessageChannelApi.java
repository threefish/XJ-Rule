/**
 * Copyright 2025 threefish.
 * <p>
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 * <p>
 * http://www.apache.org/licenses/LICENSE-2.0
 */
package cn.xjbpm.rule.api;

import cn.xjbpm.rule.error.NotFoundException;
import cn.xjbpm.rule.repository.entity.ChatAttachmentEntity;
import cn.xjbpm.rule.repository.entity.MessageChannelEntity;
import cn.xjbpm.rule.repository.entity.MessageLogEntity;
import cn.xjbpm.rule.security.RequireRole;
import cn.xjbpm.rule.service.FileUploadService;
import cn.xjbpm.rule.service.MessageChannelService;
import cn.xjbpm.rule.vo.MessageChannelVO;
import cn.xjbpm.rule.vo.common.IDRequestVO;
import cn.xjbpm.rule.vo.common.PageVO;
import cn.xjbpm.rule.vo.common.ResultVO;
import cn.xjbpm.rule.constant.Messages;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * 消息推送通道管理 API
 *
 * @author 黄川 huchuc@vip.qq.com
 */
@Slf4j
@RequireRole(RequireRole.Role.ANY)
@RestController
@RequestMapping("/manage/ruleflow/message-channel")
@RequiredArgsConstructor
public class MessageChannelApi {

    private final MessageChannelService messageChannelService;
    private final FileUploadService fileUploadService;

    @PostMapping("/page")
    public ResultVO<PageVO<MessageChannelVO.ListItem>> page(Pageable pageable, @RequestBody(required = false) MessageChannelVO.ListItem query) {
        Page<MessageChannelEntity> page = messageChannelService.findPage(query, pageable);
        List<MessageChannelVO.ListItem> voList = page.getContent().stream()
                .map(MessageChannelVO.ListItem::fromEntity)
                .collect(Collectors.toList());
        messageChannelService.fillOwnerDisplayNames(voList);
        return ResultVO.success(PageVO.of(page, voList));
    }

    @PostMapping("/detail")
    public ResultVO<MessageChannelVO.Detail> detail(@Validated @RequestBody IDRequestVO request) {
        return ResultVO.success(messageChannelService.detail(request.getId()));
    }

    @PostMapping("/save")
    public ResultVO<String> save(@Validated @RequestBody MessageChannelVO.Save request) {
        Long id = messageChannelService.save(request);
        return ResultVO.success(String.valueOf(id));
    }

    @PostMapping("/delete")
    public ResultVO<String> delete(@Validated @RequestBody IDRequestVO request) {
        messageChannelService.delete(request.getId());
        return ResultVO.success(Messages.OK);
    }

    @PostMapping("/toggle")
    public ResultVO<String> toggle(@RequestBody MessageChannelVO.ToggleRequest request) {
        messageChannelService.toggle(request.getId(), request.getEnabled());
        return ResultVO.success(Messages.OK);
    }

    @PostMapping("/test")
    public ResultVO<MessageChannelVO.TestResult> test(@Validated @RequestBody MessageChannelVO.TestRequest request) {
        return ResultVO.success(messageChannelService.testSend(request));
    }

    /**
     * 测试发送的附件上传：文件归属当前用户，仅用于邮件通道测试
     */
    @PostMapping("/test-attachment")
    public ResultVO<Map<String, Object>> uploadTestAttachment(@RequestParam("file") MultipartFile file) {
        try {
            ChatAttachmentEntity entity = fileUploadService.uploadMessageAttachment(file);
            Map<String, Object> result = new LinkedHashMap<>();
            result.put("id", entity.getId());
            result.put("originalName", entity.getOriginalName());
            result.put("fileSize", entity.getFileSize());
            return ResultVO.success(result);
        } catch (NotFoundException e) {
            return ResultVO.fail(404, e.getMessage());
        } catch (IllegalArgumentException e) {
            return ResultVO.fail(400, e.getMessage());
        } catch (Exception e) {
            log.error("测试附件上传失败", e);
            return ResultVO.fail("文件上传失败: " + e.getMessage());
        }
    }

    @RequireRole(RequireRole.Role.ADMIN)
    @PostMapping("/logs")
    public ResultVO<PageVO<MessageChannelVO.LogItem>> logs(Pageable pageable, @RequestBody(required = false) MessageChannelVO.LogItem query) {
        Page<MessageLogEntity> page = messageChannelService.findLogPage(query, pageable);
        List<MessageChannelVO.LogItem> voList = page.getContent().stream()
                .map(MessageChannelVO.LogItem::fromEntity)
                .collect(Collectors.toList());
        return ResultVO.success(PageVO.of(page, voList));
    }
}
