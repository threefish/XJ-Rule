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
import cn.xjbpm.rule.properties.KnowledgeProperties;
import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

import java.time.Duration;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Supplier;

/**
 * 按知识库缓存的解码后向量。
 * <p>
 * 检索仍要全量遍历一个知识库的向量，但不必每次从数据库重读并重复做 {@code bytes -> float[]} 转换。
 * 缓存以 KB 为粒度，总字节数有上限；单个 KB 超过上限时本次不缓存并回退流式扫描，
 * 避免一个大库把整个缓存挤空。
 * <p>
 * 多实例下各进程缓存独立，变更事件只失效本进程；其他实例最迟在 {@code expireAfterAccess} 后看到新数据。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class VectorCache {

    private final KnowledgeProperties properties;

    private volatile Cache<Long, List<CachedVector>> cache;
    private final AtomicLong hitCount = new AtomicLong();
    private final AtomicLong missCount = new AtomicLong();

    /**
     * 缓存条目；{@code weight} 与 Caffeine 的 weigher 保持一致
     */
    public record CachedVector(Long chunkId, Long knowledgeBaseId, Long documentId, float[] embedding) {

        public int weight() {
            return embedding.length * 4 + 64;
        }
    }

    public record CacheStats(long hitCount, long missCount, int knowledgeBaseCount, long estimatedBytes) {
    }

    /**
     * 取缓存；未命中时用 loader 加载并写入缓存。缓存关闭或单个 KB 超限时直接返回 loader 结果。
     */
    public List<CachedVector> getOrLoad(Long knowledgeBaseId, Supplier<List<CachedVector>> loader) {
        if (!properties.getVectorCache().isEnabled()) {
            return List.copyOf(loader.get());
        }
        List<CachedVector> cached = cache().getIfPresent(knowledgeBaseId);
        if (cached != null) {
            hitCount.incrementAndGet();
            log.debug("向量缓存命中: kbId={}, 条目={}", knowledgeBaseId, cached.size());
            return cached;
        }

        missCount.incrementAndGet();
        List<CachedVector> loaded = List.copyOf(loader.get());
        long bytes = estimateBytes(loaded);
        long maxBytes = maxBytes();
        if (maxBytes <= 0 || bytes > maxBytes) {
            log.warn("知识库 {} 向量缓存超限，本次不缓存: {} 条, 估算 {}MB, 上限 {}MB",
                    knowledgeBaseId, loaded.size(), bytes / 1024 / 1024, maxBytes / 1024 / 1024);
            return loaded;
        }
        cache().put(knowledgeBaseId, loaded);
        log.info("知识库 {} 向量缓存加载: {} 条, 估算 {}MB, 命中/未命中={}/{}",
                knowledgeBaseId, loaded.size(), bytes / 1024 / 1024, hitCount.get(), missCount.get());
        return loaded;
    }

    public void invalidate(Long knowledgeBaseId) {
        if (knowledgeBaseId == null) {
            return;
        }
        Cache<Long, List<CachedVector>> current = cache;
        if (current != null && current.asMap().remove(knowledgeBaseId) != null) {
            log.info("向量缓存已失效: kbId={}", knowledgeBaseId);
        }
    }

    /**
     * 数据变更事务提交后再失效，避免缓存到未提交的数据
     */
    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    public void onVectorsChanged(KnowledgeVectorsChangedEvent event) {
        invalidate(event.knowledgeBaseId());
    }

    public CacheStats stats() {
        Cache<Long, List<CachedVector>> current = cache;
        if (current == null) {
            return new CacheStats(hitCount.get(), missCount.get(), 0, 0);
        }
        long bytes = current.asMap().values().stream().mapToLong(this::estimateBytes).sum();
        return new CacheStats(hitCount.get(), missCount.get(), current.asMap().size(), bytes);
    }

    private long estimateBytes(List<CachedVector> vectors) {
        long bytes = 0;
        for (CachedVector vector : vectors) {
            bytes += vector.weight();
        }
        return bytes;
    }

    private long maxBytes() {
        return Math.max(0, properties.getVectorCache().getMaxMb()) * 1024 * 1024;
    }

    private Cache<Long, List<CachedVector>> cache() {
        Cache<Long, List<CachedVector>> current = cache;
        if (current == null) {
            synchronized (this) {
                current = cache;
                if (current == null) {
                    long maxBytes = Math.max(1, maxBytes());
                    long expireMinutes = Math.max(1, properties.getVectorCache().getExpireMinutes());
                    current = Caffeine.newBuilder()
                            .maximumWeight(maxBytes)
                            .weigher((Long key, List<CachedVector> value) ->
                                    (int) Math.min(Integer.MAX_VALUE, estimateBytes(value)))
                            .expireAfterAccess(Duration.ofMinutes(expireMinutes))
                            .build();
                    cache = current;
                }
            }
        }
        return current;
    }
}
