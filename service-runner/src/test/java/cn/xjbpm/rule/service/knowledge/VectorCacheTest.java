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
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * VectorCacheTest服务
 *
 * @author 黄川 huchuc@vip.qq.com
 */
class VectorCacheTest {

    private final KnowledgeProperties properties = new KnowledgeProperties();
    private final VectorCache cache = new VectorCache(properties);

    @Test
    void loadsOncePerKnowledgeBase() {
        AtomicInteger loads = new AtomicInteger();
        Supplier<List<VectorCache.CachedVector>> loader = () -> {
            loads.incrementAndGet();
            return List.of(vector(1L, 1L, new float[]{1f, 0f}));
        };

        cache.getOrLoad(1L, loader);
        cache.getOrLoad(1L, loader);

        assertThat(loads).hasValue(1);
        assertThat(cache.stats().hitCount()).isEqualTo(1);
        assertThat(cache.stats().missCount()).isEqualTo(1);
        assertThat(cache.stats().knowledgeBaseCount()).isEqualTo(1);
    }

    @Test
    void differentKnowledgeBasesAreIsolated() {
        AtomicInteger loads = new AtomicInteger();
        Supplier<List<VectorCache.CachedVector>> loader = () -> {
            loads.incrementAndGet();
            return List.of(vector((long) loads.get(), 1L, new float[]{1f}));
        };

        cache.getOrLoad(1L, loader);
        cache.getOrLoad(2L, loader);

        assertThat(loads).hasValue(2);
        assertThat(cache.stats().knowledgeBaseCount()).isEqualTo(2);
    }

    @Test
    void oversizedKnowledgeBaseIsNotCached() {
        properties.getVectorCache().setMaxMb(1);
        AtomicInteger loads = new AtomicInteger();
        Supplier<List<VectorCache.CachedVector>> loader = () -> {
            loads.incrementAndGet();
            return List.of(vector(1L, 1L, new float[300_000]));
        };

        cache.getOrLoad(1L, loader);
        cache.getOrLoad(1L, loader);

        assertThat(loads).hasValue(2);
        assertThat(cache.stats().knowledgeBaseCount()).isZero();
    }

    @Test
    void disabledCacheAlwaysLoads() {
        properties.getVectorCache().setEnabled(false);
        AtomicInteger loads = new AtomicInteger();
        Supplier<List<VectorCache.CachedVector>> loader = () -> {
            loads.incrementAndGet();
            return List.of(vector(1L, 1L, new float[]{1f}));
        };

        cache.getOrLoad(1L, loader);
        cache.getOrLoad(1L, loader);

        assertThat(loads).hasValue(2);
        assertThat(cache.stats().hitCount()).isZero();
    }

    @Test
    void changedEventInvalidatesKnowledgeBase() {
        AtomicInteger loads = new AtomicInteger();
        Supplier<List<VectorCache.CachedVector>> loader = () -> {
            loads.incrementAndGet();
            return List.of(vector(1L, 1L, new float[]{1f}));
        };

        cache.getOrLoad(1L, loader);
        cache.onVectorsChanged(new KnowledgeVectorsChangedEvent(1L));
        cache.getOrLoad(1L, loader);

        assertThat(loads).hasValue(2);
    }

    @Test
    void statsEstimateBytesFromVectorLength() {
        List<VectorCache.CachedVector> vectors = List.of(vector(1L, 1L, new float[10]));
        cache.getOrLoad(1L, () -> vectors);

        // 10 个 float = 40 字节，加每条 64 字节固定开销
        assertThat(cache.stats().estimatedBytes()).isEqualTo(40 + 64);
    }

    private VectorCache.CachedVector vector(Long chunkId, Long knowledgeBaseId, float[] embedding) {
        return new VectorCache.CachedVector(chunkId, knowledgeBaseId, 10L, embedding);
    }
}
