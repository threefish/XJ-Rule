/**
 * Copyright 2025 threefish.
 * <p>
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 * <p>
 * http://www.apache.org/licenses/LICENSE-2.0
 */

package cn.xjbpm.rule.listener.event;

/**
 * 知识库向量数据发生变更，需在事务提交后失效对应缓存
 *
 * @author 黄川 huchuc@vip.qq.com
 */
public record KnowledgeVectorsChangedEvent(Long knowledgeBaseId) {
}
