/**
 * Copyright 2025 threefish.
 * <p>
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 * <p>
 * http://www.apache.org/licenses/LICENSE-2.0
 */
package cn.xjbpm.rule.agentx.session;

import cn.xjbpm.rule.repository.AgentXSessionRepository;
import cn.xjbpm.rule.repository.entity.AgentXSessionEntity;
import cn.xjbpm.rule.service.AgentSessionOwnerLookup;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.Optional;

/**
 * 用 AgentX 会话表回答规则侧的归属查询。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
@Component
@RequiredArgsConstructor
public class AgentXSessionOwnerLookup implements AgentSessionOwnerLookup {

    private final AgentXSessionRepository sessionRepository;

    @Override
    public Optional<String> ownerOf(String sessionId) {
        if (sessionId == null || sessionId.isBlank()) {
            return Optional.empty();
        }
        return sessionRepository.findById(sessionId)
                .filter(session -> !Boolean.TRUE.equals(session.getDeleted()))
                .map(AgentXSessionEntity::getOwnerId)
                .filter(value -> value != null && !value.isBlank());
    }
}
