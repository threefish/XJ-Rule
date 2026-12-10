/**
 * Copyright 2025 threefish.
 * <p>
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 * <p>
 * http://www.apache.org/licenses/LICENSE-2.0
 */
package cn.xjbpm.rule.service;

import cn.xjbpm.rule.error.NotFoundException;
import cn.xjbpm.rule.repository.MessageChannelRepository;
import cn.xjbpm.rule.repository.MessageLogRepository;
import cn.xjbpm.rule.repository.SysUserRepository;
import cn.xjbpm.rule.repository.entity.MessageChannelEntity;
import cn.xjbpm.rule.repository.entity.MessageLogEntity;
import cn.xjbpm.rule.repository.entity.SysUserEntity;
import cn.xjbpm.rule.repository.enums.MessageChannelType;
import cn.xjbpm.rule.service.message.EmailChannelConfig;
import cn.xjbpm.rule.service.message.MessageSenderFactory;
import cn.xjbpm.rule.service.message.MessageSendResult;
import cn.xjbpm.rule.utils.FieldUtil;
import cn.xjbpm.rule.vo.MessageChannelVO;
import jakarta.persistence.criteria.CriteriaBuilder;
import jakarta.persistence.criteria.Expression;
import jakarta.persistence.criteria.Predicate;
import jakarta.persistence.criteria.Root;
import lombok.AllArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * 消息推送通道管理服务
 * <p>
 * 通道按 owner_id 隔离：普通用户只能管理自己的通道；对话/自动化中发送消息时，
 * 无论角色都只允许使用当前用户名下的通道。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
@Slf4j
@Service
@AllArgsConstructor
public class MessageChannelService {

    private final MessageChannelRepository messageChannelRepository;
    private final MessageLogRepository messageLogRepository;
    private final SysUserRepository sysUserRepository;
    private final MessageSenderFactory messageSenderFactory;

    public Page<MessageChannelEntity> findPage(MessageChannelVO.ListItem query, Pageable pageable) {
        String ownerFilter = UserContext.isAdmin() ? null : UserContext.getUsername();
        if (ownerFilter == null && !UserContext.isAdmin()) {
            // 无用户上下文的普通调用不返回任何通道
            return Page.empty(pageable);
        }
        Specification<MessageChannelEntity> specification = (root, cq, cb) -> {
            List<Predicate> predicates = new ArrayList<>();
            if (ownerFilter != null) {
                predicates.add(cb.equal(FieldUtil.field(root, MessageChannelEntity::getOwnerId), ownerFilter));
            }
            if (query != null) {
                if (StringUtils.hasText(query.getName())) {
                    predicates.add(cb.like(FieldUtil.field(root, MessageChannelEntity::getName), "%" + query.getName() + "%"));
                }
                if (StringUtils.hasText(query.getType())) {
                    predicates.add(cb.equal(FieldUtil.field(root, MessageChannelEntity::getType), MessageChannelType.valueOf(query.getType())));
                }
                if (Objects.nonNull(query.getEnabled())) {
                    predicates.add(cb.equal(FieldUtil.field(root, MessageChannelEntity::getEnabled), query.getEnabled()));
                }
                if (ownerFilter == null && StringUtils.hasText(query.getOwnerId())) {
                    predicates.add(ownerKeywordPredicate(root, cb, query.getOwnerId().trim()));
                }
            }
            return cb.and(predicates.toArray(new Predicate[0]));
        };
        return messageChannelRepository.findAll(specification, pageable);
    }

    /**
     * 管理页按用户名或显示名筛选归属
     */
    private Predicate ownerKeywordPredicate(Root<MessageChannelEntity> root, CriteriaBuilder cb, String keyword) {
        Expression<String> ownerPath = FieldUtil.field(root, MessageChannelEntity::getOwnerId);
        List<String> matched = sysUserRepository
                .findByUsernameContainingIgnoreCaseOrDisplayNameContainingIgnoreCase(keyword, keyword).stream()
                .map(SysUserEntity::getUsername)
                .toList();
        Predicate like = cb.like(ownerPath, "%" + keyword + "%");
        return matched.isEmpty() ? like : cb.or(like, ownerPath.in(matched));
    }

    /**
     * 管理页列表补归属显示名
     */
    public void fillOwnerDisplayNames(List<MessageChannelVO.ListItem> items) {
        Set<String> usernames = items.stream()
                .map(MessageChannelVO.ListItem::getOwnerId)
                .filter(Objects::nonNull)
                .filter(name -> !name.isBlank())
                .collect(Collectors.toSet());
        if (usernames.isEmpty()) {
            return;
        }
        Map<String, String> nameByUsername = sysUserRepository.findByUsernameIn(usernames).stream()
                .collect(Collectors.toMap(SysUserEntity::getUsername,
                        user -> (user.getDisplayName() == null || user.getDisplayName().isBlank())
                                ? user.getUsername() : user.getDisplayName(),
                        (a, b) -> a));
        items.forEach(item -> {
            String ownerId = item.getOwnerId();
            if (ownerId != null) {
                item.setOwnerDisplayName(nameByUsername.getOrDefault(ownerId, ownerId));
            }
        });
    }

    public Page<MessageLogEntity> findLogPage(MessageChannelVO.LogItem query, Pageable pageable) {
        Specification<MessageLogEntity> specification = (root, cq, cb) -> {
            List<Predicate> predicates = new ArrayList<>();
            if (query != null) {
                if (StringUtils.hasText(query.getChannelName())) {
                    predicates.add(cb.like(FieldUtil.field(root, MessageLogEntity::getChannelName), "%" + query.getChannelName() + "%"));
                }
                if (Objects.nonNull(query.getSuccess())) {
                    predicates.add(cb.equal(FieldUtil.field(root, MessageLogEntity::getSuccess), query.getSuccess()));
                }
            }
            return cb.and(predicates.toArray(new Predicate[0]));
        };
        return messageLogRepository.findAll(specification, pageable);
    }

    public MessageChannelVO.Detail detail(Long id) {
        return MessageChannelVO.Detail.fromEntity(requireOwned(id));
    }

    public Long save(MessageChannelVO.Save request) {
        boolean isNew = request.getId() == null;
        MessageChannelEntity entity = isNew ? new MessageChannelEntity() : requireOwned(request.getId());
        // 通道名只在 owner 内唯一：既避免同名冲突，也不暴露他人是否已使用该名称
        String ownerId = isNew ? UserContext.stamp() : entity.getOwnerId();
        boolean nameTaken = isNew
                ? messageChannelRepository.existsByOwnerIdAndName(ownerId, request.getName())
                : messageChannelRepository.existsByOwnerIdAndNameAndIdNot(ownerId, request.getName(), entity.getId());
        if (nameTaken) {
            throw new IllegalArgumentException("通道名称已存在");
        }

        MessageChannelType type = parseType(request.getType());
        MessageChannelType oldType = entity.getType();
        boolean email = type == MessageChannelType.EMAIL;
        boolean secretProvided = isModified(request.getSecret());

        if (email) {
            if (!secretProvided) {
                // 其他类型的 secret 语义不同（如钉钉签名密钥），切换进邮件类型时必须重新填写
                if (isNew) {
                    throw new IllegalArgumentException("新建邮件通道时 SMTP 密码不能为空");
                }
                if (oldType != MessageChannelType.EMAIL) {
                    throw new IllegalArgumentException("切换到邮件通道时请填写 SMTP 密码");
                }
            }
            EmailChannelConfig config = EmailChannelConfig.parse(request.getExtraConfig());
            config.validate();
            entity.setExtraConfig(config.toJson());
            // webhook_url 为 NOT NULL 列，邮件通道没有 Webhook，用空串占位
            entity.setWebhookUrl("");
        } else {
            String effectiveUrl = isModified(request.getWebhookUrl()) ? request.getWebhookUrl() : entity.getWebhookUrl();
            if (effectiveUrl == null || effectiveUrl.isBlank()) {
                throw new IllegalArgumentException("Webhook URL 不能为空");
            }
            if (isModified(request.getWebhookUrl())) {
                entity.setWebhookUrl(request.getWebhookUrl());
            }
            entity.setExtraConfig(request.getExtraConfig());
        }

        entity.setName(request.getName());
        entity.setType(type);
        if (secretProvided) {
            entity.setSecret(request.getSecret());
        } else if (oldType == MessageChannelType.EMAIL && !email) {
            // 邮件密码不能复用到其他类型
            entity.setSecret(null);
        }
        entity.setEnabled(request.getEnabled() != null ? request.getEnabled() : true);
        entity.setRemark(request.getRemark());
        if (isNew) {
            // 归属在创建时确定，管理员编辑他人的通道也不会改变归属
            entity.setOwnerId(UserContext.stamp());
        }
        messageChannelRepository.save(entity);
        log.info("保存消息通道: id={}, name={}, type={}, owner={}",
                entity.getId(), entity.getName(), entity.getType(), entity.getOwnerId());
        return entity.getId();
    }

    private boolean isModified(String value) {
        return value != null && !value.isEmpty() && !value.contains("****");
    }

    private MessageChannelType parseType(String type) {
        try {
            return MessageChannelType.valueOf(type);
        } catch (Exception e) {
            throw new IllegalArgumentException("不支持的通道类型: " + type);
        }
    }

    public void delete(Long id) {
        MessageChannelEntity entity = requireOwned(id);
        messageChannelRepository.delete(entity);
        log.info("删除消息通道: id={}, name={}", id, entity.getName());
    }

    public void toggle(Long id, Boolean enabled) {
        MessageChannelEntity entity = requireOwned(id);
        entity.setEnabled(enabled);
        messageChannelRepository.save(entity);
        log.info("切换消息通道状态: id={}, enabled={}", id, enabled);
    }

    public MessageChannelVO.TestResult testSend(MessageChannelVO.TestRequest request) {
        MessageChannelEntity entity = request.getId() == null ? null
                : messageChannelRepository.findById(request.getId()).orElse(null);
        if (entity == null || !UserContext.canAccessOwner(entity.getOwnerId())) {
            MessageChannelVO.TestResult result = new MessageChannelVO.TestResult();
            result.setSuccess(false);
            result.setMessage("通道不存在");
            return result;
        }
        String msgType = request.getMsgType() != null ? request.getMsgType() : "text";
        String content = request.getContent() != null ? request.getContent() : "测试消息 - 来自规则引擎消息推送";
        MessageSendResult sendResult = messageSenderFactory.send(entity, content, msgType,
                request.getTitle(), request.getFileIds());
        saveLog(entity, msgType, request.getTitle(), content, sendResult, "MANUAL_TEST");

        MessageChannelVO.TestResult result = new MessageChannelVO.TestResult();
        result.setSuccess(sendResult.success());
        result.setMessage(sendResult.success() ? "发送成功" : "发送失败: " + sendResult.errorMessage());
        result.setResponse(sendResult.response());
        return result;
    }

    /**
     * 对话中可用的通道：严格按当前用户过滤，管理员也不例外
     */
    public List<MessageChannelEntity> listOwnedEnabled() {
        String owner = UserContext.getUsername();
        if (owner == null || owner.isBlank()) {
            return List.of();
        }
        return messageChannelRepository.findByOwnerIdAndEnabledTrue(owner);
    }

    /**
     * 供 Tool Handler 调用的发送方法：只允许发送到当前用户名下的通道
     */
    public MessageSendResult sendByChannelName(String channelName, String content, String msgType, String title, String source) {
        return sendByChannelName(channelName, content, msgType, title, source, List.of(), null);
    }

    public MessageSendResult sendByChannelName(String channelName, String content, String msgType, String title,
                                               String source, List<Long> attachmentIds) {
        return sendByChannelName(channelName, content, msgType, title, source, attachmentIds, null);
    }

    /**
     * @param recipients 本次指定收件人（仅邮件通道）；为空时使用通道配置的默认收件人
     */
    public MessageSendResult sendByChannelName(String channelName, String content, String msgType, String title,
                                               String source, List<Long> attachmentIds, String recipients) {
        String owner = UserContext.getUsername();
        MessageChannelEntity entity = (owner == null || owner.isBlank()) ? null
                : messageChannelRepository.findByOwnerIdAndName(owner, channelName).orElse(null);
        if (entity == null) {
            return new MessageSendResult(false, null, "通道 '" + channelName + "' 不存在");
        }
        if (!Boolean.TRUE.equals(entity.getEnabled())) {
            return new MessageSendResult(false, null, "通道 '" + channelName + "' 已禁用");
        }
        String actualMsgType = msgType != null ? msgType : "text";
        MessageSendResult result = messageSenderFactory.send(entity, content, actualMsgType, title,
                attachmentIds, recipients);
        saveLog(entity, actualMsgType, title, content, result, source);
        return result;
    }

    private MessageChannelEntity requireOwned(Long id) {
        MessageChannelEntity entity = id == null ? null : messageChannelRepository.findById(id).orElse(null);
        if (entity == null || !UserContext.canAccessOwner(entity.getOwnerId())) {
            throw NotFoundException.of("消息通道");
        }
        return entity;
    }

    private void saveLog(MessageChannelEntity channel, String msgType, String title, String content, MessageSendResult result, String source) {
        MessageLogEntity logEntity = new MessageLogEntity();
        logEntity.setChannelId(channel.getId());
        logEntity.setChannelName(channel.getName());
        logEntity.setChannelType(channel.getType().name());
        logEntity.setMsgType(msgType);
        logEntity.setTitle(truncate(title, 255));
        logEntity.setContent(content);
        logEntity.setSuccess(result.success());
        logEntity.setResponse(result.response());
        logEntity.setErrorMessage(truncate(result.errorMessage(), 1000));
        logEntity.setSource(source);
        messageLogRepository.save(logEntity);
    }

    private String truncate(String value, int maxLength) {
        return value == null || value.length() <= maxLength ? value : value.substring(0, maxLength);
    }
}
