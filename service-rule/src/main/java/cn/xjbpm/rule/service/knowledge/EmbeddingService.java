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

import cn.xjbpm.rule.listener.event.EmbeddingReadyEvent;
import jakarta.annotation.PostConstruct;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.transformers.TransformersEmbeddingModel;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Embedding 服务（本地 ONNX 模型推理）
 * <p>
 * 异步初始化：启动时后台线程下载模型，不阻塞应用启动。
 * 模型就绪前调用 embed 方法将抛出异常。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class EmbeddingService {

    public enum InitStatus {
        INITIALIZING, READY, FAILED
    }

    /** 模型就绪事件发布器，供存量向量补算等后续动作监听（带初始值的 final 字段不会进构造器） */
    private final ApplicationEventPublisher applicationEventPublisher;

    @Value("${rule.knowledge.enabled:true}")
    private boolean knowledgeEnabled;

    @Value("${spring.ai.embedding.transformer.onnx.model-uri}")
    private String modelUri;

    @Value("${spring.ai.embedding.transformer.tokenizer.uri}")
    private String tokenizerUri;

    @Value("${spring.ai.embedding.transformer.tokenizer.options.padding:true}")
    private String paddingOption;

    @Value("${spring.ai.embedding.transformer.tokenizer.options.truncation:true}")
    private String truncationOption;

    @Value("${spring.ai.embedding.transformer.cache.enabled:true}")
    private boolean cacheEnabled;

    @Value("${spring.ai.embedding.transformer.cache.directory:#{systemProperties['java.io.tmpdir'] + '/spring-ai-model-cache'}}")
    private String cacheDirectory;

    private volatile TransformersEmbeddingModel model;
    private final AtomicReference<InitStatus> status = new AtomicReference<>(InitStatus.INITIALIZING);
    private volatile String errorMessage;

    @PostConstruct
    public void start() {
        initAsync();
    }

    public void initAsync() {
        if (!knowledgeEnabled) {
            log.info("知识库功能已关闭(rule.knowledge.enabled=false)，跳过 Embedding 模型加载");
            status.set(InitStatus.FAILED);
            errorMessage = "知识库功能已关闭";
            return;
        }
        Thread.ofVirtual().name("embedding-model-init").start(() -> {
            try {
                Runtime rt = Runtime.getRuntime();
                long beforeFree = rt.freeMemory();
                long beforeMax = rt.maxMemory();
                log.info("开始异步初始化本地 Embedding 模型: modelUri={}, 当前JVM内存: 空闲={}MB, 已用={}MB, 最大={}MB",
                        modelUri,
                        beforeFree / 1024 / 1024,
                        (rt.totalMemory() - beforeFree) / 1024 / 1024,
                        beforeMax / 1024 / 1024);

                TransformersEmbeddingModel m = new TransformersEmbeddingModel();
                m.setModelResource(modelUri);
                m.setTokenizerResource(tokenizerUri);
                m.setTokenizerOptions(Map.of(
                        "padding", paddingOption,
                        "truncation", truncationOption
                ));
                m.setDisableCaching(!cacheEnabled);
                if (cacheEnabled && cacheDirectory != null) {
                    m.setResourceCacheDirectory(cacheDirectory);
                }
                m.afterPropertiesSet();

                long usedBefore = (rt.totalMemory() - beforeFree) / 1024 / 1024;
                long usedAfter = (rt.totalMemory() - rt.freeMemory()) / 1024 / 1024;
                log.info("本地 Embedding 模型初始化完成，向量维度={}，堆内存: 初始化前已用={}MB, 初始化后已用={}MB（差值受堆扩容与GC影响，不代表模型实际占用）, 最大={}MB",
                        m.dimensions(), usedBefore, usedAfter, beforeMax / 1024 / 1024);

                this.model = m;
                status.set(InitStatus.READY);
                applicationEventPublisher.publishEvent(EmbeddingReadyEvent.create());
            } catch (OutOfMemoryError oom) {
                log.error("本地 Embedding 模型初始化时内存不足(OOM): 空闲={}MB, 最大={}MB。建议在 application.yml 中设置 rule.knowledge.enabled=false 关闭知识库功能",
                        Runtime.getRuntime().freeMemory() / 1024 / 1024,
                        Runtime.getRuntime().maxMemory() / 1024 / 1024, oom);
                errorMessage = "内存不足(OOM): " + oom.getMessage();
                status.set(InitStatus.FAILED);
            } catch (Exception e) {
                log.error("本地 Embedding 模型初始化失败", e);
                errorMessage = e.getMessage();
                status.set(InitStatus.FAILED);
            }
        });
    }

    public InitStatus getStatus() {
        return status.get();
    }

    /** 模型是否已就绪（不抛异常） */
    public boolean isReady() {
        return status.get() == InitStatus.READY;
    }

    public String getErrorMessage() {
        return errorMessage;
    }

    public String getModelName() {
        if (modelUri != null && modelUri.contains("/")) {
            String name = modelUri.substring(modelUri.lastIndexOf('/') + 1);
            if (name.contains("?")) {
                name = name.substring(0, name.indexOf('?'));
            }
            return name;
        }
        return "unknown";
    }

    private TransformersEmbeddingModel getModel() {
        return switch (status.get()) {
            case READY -> model;
            case INITIALIZING -> throw new RuntimeException("Embedding 模型正在初始化中，请稍后再试");
            case FAILED -> throw new RuntimeException("Embedding 模型初始化失败: " + errorMessage);
        };
    }

    public float[] embed(String text) {
        if (!knowledgeEnabled) {
            return null;
        }
        float[] result = getModel().embed(text);
        log.debug("本地 Embedding: 文本长度={}, 向量维度={}", text.length(), result.length);
        return result;
    }

    /** 未就绪或推理失败时返回 null，由调用方决定降级；新代码统一走这个入口 */
    public float[] tryEmbed(String text) {
        if (!knowledgeEnabled || !isReady()) {
            return null;
        }
        try {
            return embed(text);
        } catch (Exception e) {
            log.warn("Embedding 推理失败，调用方走降级: {}", e.getMessage());
            return null;
        }
    }

    public List<float[]> embedBatch(List<String> texts, int batchSize) {
        if (!knowledgeEnabled) {
            return List.of();
        }
        TransformersEmbeddingModel m = getModel();
        Runtime rt = Runtime.getRuntime();
        long beforeFree = rt.freeMemory();
        log.info("Embedding 批次推理开始: 总文本数={}, 批次大小={}, JVM空闲={}MB",
                texts.size(), batchSize, beforeFree / 1024 / 1024);

        List<float[]> allEmbeddings = new ArrayList<>();
        for (int i = 0; i < texts.size(); i += batchSize) {
            List<String> batch = texts.subList(i, Math.min(i + batchSize, texts.size()));
            log.info("本地 Embedding 批次 {}/{}，本批 {} 条", (i / batchSize + 1),
                    (texts.size() + batchSize - 1) / batchSize, batch.size());
            List<float[]> batchResult = m.embed(batch);
            allEmbeddings.addAll(batchResult);

            if (log.isDebugEnabled()) {
                long currentFree = rt.freeMemory();
                log.debug("Embedding 批次 {}/{} 后 JVM空闲={}MB",
                        (i / batchSize + 1),
                        (texts.size() + batchSize - 1) / batchSize,
                        currentFree / 1024 / 1024);
            }
        }

        long afterFree = rt.freeMemory();
        log.info("Embedding 批次推理完成: 总文本数={}, 产出向量数={}, JVM空闲={}MB->{}MB（变化受堆扩容与GC影响）",
                texts.size(), allEmbeddings.size(),
                beforeFree / 1024 / 1024,
                afterFree / 1024 / 1024);
        return allEmbeddings;
    }

    public int getEmbeddingDimension() {
        return getModel().dimensions();
    }

    public static byte[] floatsToBytes(float[] floats) {
        ByteBuffer buffer = ByteBuffer.allocate(floats.length * 4).order(ByteOrder.LITTLE_ENDIAN);
        for (float f : floats) {
            buffer.putFloat(f);
        }
        return buffer.array();
    }

    public static float[] bytesToFloats(byte[] bytes) {
        ByteBuffer buffer = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN);
        float[] floats = new float[bytes.length / 4];
        for (int i = 0; i < floats.length; i++) {
            floats[i] = buffer.getFloat();
        }
        return floats;
    }

    public static double cosineSimilarity(float[] a, float[] b) {
        if (a.length != b.length) {
            throw new IllegalArgumentException("向量维度不一致: " + a.length + " vs " + b.length);
        }
        double dotProduct = 0.0;
        double normA = 0.0;
        double normB = 0.0;
        for (int i = 0; i < a.length; i++) {
            dotProduct += a[i] * b[i];
            normA += a[i] * a[i];
            normB += b[i] * b[i];
        }
        double denominator = Math.sqrt(normA) * Math.sqrt(normB);
        if (denominator == 0) {
            return 0.0;
        }
        return dotProduct / denominator;
    }
}
