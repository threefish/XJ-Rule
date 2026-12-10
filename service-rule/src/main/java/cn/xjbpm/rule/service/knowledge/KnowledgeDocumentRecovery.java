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

package cn.xjbpm.rule.service.knowledge;

import cn.xjbpm.rule.constant.ConfigKeys;
import cn.xjbpm.rule.properties.KnowledgeProperties;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Service;

/**
 * 文档处理补偿。
 * <p>
 * 单实例部署下，启动时仍为 PROCESSING 的文档一定是上次进程中断遗留的（排队中的文档保持 PENDING，
 * 不会因重启丢失），统一退回 PENDING 交给 {@link KnowledgeDocumentWorker} 重新处理即可。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
@Slf4j
@Service
@RequiredArgsConstructor
@ConditionalOnProperty(prefix = ConfigKeys.KNOWLEDGE_PREFIX, name = "enabled", havingValue = "true", matchIfMissing = true)
public class KnowledgeDocumentRecovery {

    private final DocumentChunkStore chunkStore;
    private final KnowledgeProperties knowledgeProperties;

    // 必须先于队列 worker 启动，避免把 worker 刚领取的任务误重置为排队
    @Order(Ordered.HIGHEST_PRECEDENCE)
    @EventListener(ApplicationReadyEvent.class)
    public void onStartup() {
        if (!knowledgeProperties.getRecovery().isEnabled()) {
            return;
        }
        try {
            int reset = chunkStore.resetProcessingToPending();
            if (reset > 0) {
                log.info("文档处理恢复完成: {} 个中断任务已退回排队", reset);
            }
        } catch (Exception e) {
            log.error("文档处理恢复失败", e);
        }
    }
}