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

import java.util.Optional;

/**
 * 会话归属查询：规则侧只关心「这条会话属于谁」，不直接依赖 AgentX 的会话存储。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
public interface AgentSessionOwnerLookup {

    /**
     * 会话不存在、已删除或归属为空时返回空。
     */
    Optional<String> ownerOf(String sessionId);
}
