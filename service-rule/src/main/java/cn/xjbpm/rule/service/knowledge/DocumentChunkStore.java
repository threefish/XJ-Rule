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

import cn.xjbpm.rule.listener.event.KnowledgeVectorsChangedEvent;
import cn.xjbpm.rule.repository.KnowledgeBaseRepository;
import cn.xjbpm.rule.repository.KnowledgeChunkRepository;
import cn.xjbpm.rule.repository.KnowledgeDocumentRepository;
import cn.xjbpm.rule.repository.entity.KnowledgeBaseEntity;
import cn.xjbpm.rule.repository.entity.KnowledgeChunkEntity;
import cn.xjbpm.rule.repository.entity.KnowledgeDocumentEntity;
import cn.xjbpm.rule.constant.Messages;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.List;

/**
 * 分块落库：整篇文档的分块"先清后写"放在同一个事务里。
 * <p>
 * 逐条保存时，中途失败会留下半篇分块，这些分块没有对应的 READY 文档，
 * 却仍会被向量检索命中——检索结果里出现一条指向失败文档的片段是很难解释的。
 * 事务化之后失败即整体回滚；重试由调用方负责，重试前不需要额外清理。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class DocumentChunkStore {

    private static final int SAVE_BATCH_SIZE = 200;

    private final KnowledgeChunkRepository chunkRepository;
    private final KnowledgeDocumentRepository documentRepository;
    private final KnowledgeBaseRepository knowledgeBaseRepository;
    private final ApplicationEventPublisher eventPublisher;

    /**
     * 用给定分块整体替换文档已有分块，并把文档标记为 READY。
     *
     * @return 文档仍在库中并已写入分块时返回 true；文档已被删除返回 false（此时不写任何分块）
     */
    @Transactional
    public boolean replaceChunks(Long documentId, List<KnowledgeChunkEntity> chunks) {
        KnowledgeDocumentEntity doc = documentRepository.findById(documentId).orElse(null);
        if (doc == null) {
            log.warn("文档已不存在，丢弃本次分块: docId={}, chunks={}", documentId, chunks.size());
            return false;
        }
        chunkRepository.deleteByDocumentId(documentId);
        for (int from = 0; from < chunks.size(); from += SAVE_BATCH_SIZE) {
            int to = Math.min(from + SAVE_BATCH_SIZE, chunks.size());
            chunkRepository.saveAll(chunks.subList(from, to));
        }
        doc.setStatus(KnowledgeDocumentEntity.STATUS_READY);
        doc.setChunkCount(chunks.size());
        doc.setErrorMessage(null);
        documentRepository.save(doc);

        knowledgeBaseRepository.findById(doc.getKnowledgeBaseId()).ifPresent(kb -> {
            kb.setChunkCount((int) chunkRepository.countByKnowledgeBaseId(kb.getId()));
            knowledgeBaseRepository.save(kb);
        });
        eventPublisher.publishEvent(new KnowledgeVectorsChangedEvent(doc.getKnowledgeBaseId()));
        return true;
    }

    /**
     * 处理失败：清掉可能残留的分块（老版本逐条保存会留下半篇），再落失败状态。
     * 单独一个事务，保证前面的事务回滚后这一步仍然生效。
     */
    @Transactional
    public void markFailed(Long documentId, String message) {
        chunkRepository.deleteByDocumentId(documentId);
        KnowledgeDocumentEntity doc = documentRepository.findById(documentId).orElse(null);
        if (doc == null) {
            return;
        }
        doc.setStatus(KnowledgeDocumentEntity.STATUS_FAILED);
        doc.setChunkCount(0);
        doc.setErrorMessage(message == null ? Messages.UNKNOWN_ERROR
                : message.substring(0, Math.min(1000, message.length())));
        documentRepository.save(doc);
        eventPublisher.publishEvent(new KnowledgeVectorsChangedEvent(doc.getKnowledgeBaseId()));
    }

    /**
     * 队列领取：仅当文档仍为 PENDING 时转为 PROCESSING。
     * 条件更新保证多个处理线程（或重启补偿）不会重复领取同一文档。
     */
    @Transactional
    public boolean claimForProcessing(Long documentId) {
        return documentRepository.claimPending(documentId, LocalDateTime.now()) > 0;
    }

    /**
     * 启动补偿：把上次进程遗留的 PROCESSING 退回 PENDING，由队列重新处理
     *
     * @return 退回的文档数
     */
    @Transactional
    public int resetProcessingToPending() {
        return documentRepository.resetProcessingToPending(LocalDateTime.now());
    }
}
