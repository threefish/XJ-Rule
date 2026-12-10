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
import cn.xjbpm.rule.constant.Messages;
import cn.xjbpm.rule.properties.KnowledgeProperties;
import cn.xjbpm.rule.repository.KnowledgeBaseRepository;
import cn.xjbpm.rule.repository.KnowledgeDocumentRepository;
import cn.xjbpm.rule.repository.entity.KnowledgeBaseEntity;
import cn.xjbpm.rule.repository.entity.KnowledgeDocumentEntity;
import jakarta.annotation.PreDestroy;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;
import org.springframework.stereotype.Service;

import java.nio.file.Path;
import java.time.Duration;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 知识库文档处理队列。
 * <p>
 * PENDING 行本身就是持久化队列：工作线程按主键升序取下一条，原子领取后同步执行解析与向量化，
 * 处理完再取下一条。相比直接提交线程池，文档不会因进程重启丢失，也不会在多文件上传时并发推理打满 CPU。
 * <p>
 * 单实例部署下，启动时遗留的 PROCESSING 由 {@link KnowledgeDocumentRecovery} 退回 PENDING。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
@Slf4j
@Service
@RequiredArgsConstructor
@ConditionalOnProperty(prefix = ConfigKeys.KNOWLEDGE_PREFIX, name = "enabled", havingValue = "true", matchIfMissing = true)
public class KnowledgeDocumentWorker {

    private final KnowledgeDocumentRepository documentRepository;
    private final KnowledgeBaseRepository knowledgeBaseRepository;
    private final KnowledgeStorage knowledgeStorage;
    private final DocumentChunkStore chunkStore;
    private final DocumentProcessService documentProcessService;
    private final EmbeddingService embeddingService;
    private final KnowledgeProperties knowledgeProperties;

    private final AtomicBoolean running = new AtomicBoolean();
    private volatile ThreadPoolTaskScheduler scheduler;

    @Order(Ordered.LOWEST_PRECEDENCE)
    @EventListener(ApplicationReadyEvent.class)
    public void start() {
        if (!running.compareAndSet(false, true)) {
            return;
        }
        KnowledgeProperties.Processing processing = knowledgeProperties.getProcessing();
        int concurrency = Math.max(1, processing.getConcurrency());
        long intervalMs = Math.max(200L, processing.getPollIntervalMs());

        ThreadPoolTaskScheduler taskScheduler = new ThreadPoolTaskScheduler();
        taskScheduler.setPoolSize(concurrency);
        taskScheduler.setThreadNamePrefix("knowledge-doc-worker-");
        taskScheduler.setDaemon(true);
        taskScheduler.setWaitForTasksToCompleteOnShutdown(false);
        taskScheduler.initialize();
        for (int i = 0; i < concurrency; i++) {
            taskScheduler.scheduleWithFixedDelay(this::scheduledPoll, Duration.ofMillis(intervalMs));
        }
        this.scheduler = taskScheduler;
        log.info("知识库文档处理队列已启动: 并发={}, 轮询间隔={}ms", concurrency, intervalMs);
    }

    @PreDestroy
    public void stop() {
        running.set(false);
        ThreadPoolTaskScheduler taskScheduler = scheduler;
        scheduler = null;
        if (taskScheduler != null) {
            taskScheduler.shutdown();
        }
        log.info("知识库文档处理队列已停止");
    }

    private void scheduledPoll() {
        if (!running.get()) {
            return;
        }
        try {
            processNextDocument();
        } catch (Throwable e) {
            // 单轮异常不能终止周期任务，否则剩余排队文档将无人处理
            log.error("知识库文档队列轮询异常", e);
        }
    }

    /**
     * 取下一条待处理文档并同步处理。
     *
     * @return 本轮是否成功领取并完成一条文档
     */
    boolean processNextDocument() {
        if (!embeddingService.isReady()) {
            log.debug("Embedding 未就绪，文档队列暂不领取");
            return false;
        }

        KnowledgeDocumentEntity doc = documentRepository
                .findFirstByStatusOrderByIdAsc(KnowledgeDocumentEntity.STATUS_PENDING)
                .orElse(null);
        if (doc == null) {
            return false;
        }

        Long documentId = doc.getId();
        KnowledgeBaseEntity kb = knowledgeBaseRepository.findById(doc.getKnowledgeBaseId()).orElse(null);
        if (kb == null) {
            markFailed(documentId, "知识库已删除，无法继续处理");
            return false;
        }

        Path source = knowledgeStorage.findSource(doc.getKnowledgeBaseId(), documentId,
                doc.getFileName(), doc.getCreateTime()).orElse(null);
        if (source == null) {
            markFailed(documentId, "源文件已丢失，无法继续处理（请重新上传）");
            return false;
        }

        if (!chunkStore.claimForProcessing(documentId)) {
            log.debug("文档已被其他处理线程领取: docId={}", documentId);
            return false;
        }

        int chunkSize = kb.getChunkSize() == null ? 500 : kb.getChunkSize();
        int chunkOverlap = kb.getChunkOverlap() == null ? 50 : kb.getChunkOverlap();
        log.info("文档出队开始处理: docId={}, kbId={}, fileName={}", documentId, kb.getId(), doc.getFileName());
        try {
            documentProcessService.processDocument(documentId, source.toString(), doc.getFileType(),
                    chunkSize, chunkOverlap);
            return true;
        } catch (Throwable e) {
            log.error("文档队列处理异常: docId={}", documentId, e);
            markFailed(documentId, e.getMessage() != null ? e.getMessage() : Messages.UNKNOWN_ERROR);
            return false;
        }
    }

    private void markFailed(Long documentId, String message) {
        log.warn("文档无法继续处理: docId={}, reason={}", documentId, message);
        try {
            chunkStore.markFailed(documentId, message);
        } catch (RuntimeException e) {
            log.error("文档失败状态落库失败: docId={}", documentId, e);
        }
    }
}