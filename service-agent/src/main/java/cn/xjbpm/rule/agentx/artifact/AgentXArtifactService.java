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
package cn.xjbpm.rule.agentx.artifact;

import cn.xjbpm.rule.agentx.AgentXException;
import cn.xjbpm.rule.agentx.config.AgentXBeans;
import cn.xjbpm.rule.agentx.config.AgentXProperties;
import cn.xjbpm.rule.agentx.session.AgentXSessionService;
import cn.xjbpm.rule.agentx.stream.AgentXEventPublisher;
import cn.xjbpm.rule.agentx.stream.AgentXEventType;
import cn.xjbpm.rule.constant.FileTypes;
import cn.xjbpm.rule.repository.AgentXArtifactRepository;
import cn.xjbpm.rule.repository.entity.AgentXArtifactEntity;
import cn.xjbpm.rule.service.filewriter.FileWriterStrategy;
import cn.xjbpm.rule.service.filewriter.TextFileWriter;
import cn.xjbpm.rule.utils.FileMimeTypes;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.LocalDateTime;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 文件产出：结构化内容渲染、外部下载落盘与归属校验。
 * <p>
 * 目录固定为 {@code 附件根/agentx/artifacts/{用户}/{会话}/}，读写都重新解析路径并校验未越界；
 * 落盘采用临时文件 + 原子改名，库表与磁盘不会出现“只有一半”的状态。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
@Slf4j
@Service
public class AgentXArtifactService {

    private static final String PLAN_FILE_PREFIX = "计划-v";
    private static final Pattern PLAN_FILE = Pattern.compile("^计划-v(\\d+)\\.md$");

    private final AgentXArtifactRepository repository;
    private final AgentXSessionService sessionService;
    private final AgentXBeans beans;
    private final AgentXProperties properties;
    private final AgentXEventPublisher eventPublisher;
    private final Map<String, FileWriterStrategy> strategies;

    public AgentXArtifactService(AgentXArtifactRepository repository, AgentXSessionService sessionService,
                                 AgentXBeans beans, AgentXProperties properties,
                                 AgentXEventPublisher eventPublisher, List<FileWriterStrategy> writers) {
        this.repository = repository;
        this.sessionService = sessionService;
        this.beans = beans;
        this.properties = properties;
        this.eventPublisher = eventPublisher;
        Map<String, FileWriterStrategy> map = new HashMap<>();
        writers.forEach(writer -> map.put(writer.supportedFileType(), writer));
        FileWriterStrategy text = map.get(TextFileWriter.FILE_TYPE);
        if (text != null) {
            map.put(FileTypes.CSV, text);
            map.put(FileTypes.TXT, text);
            map.put(FileTypes.JSON, text);
            map.put(FileTypes.MD, text);
        }
        this.strategies = Map.copyOf(map);
    }

    /** 结构化内容渲染为文件（write_file）。 */
    public AgentXArtifactEntity writeGenerated(String sessionId, String turnId, String ownerId,
                                               String fileName, String fileType, Map<String, Object> content) {
        sessionService.getOwned(sessionId, ownerId, false);
        String type = fileType == null ? "" : fileType.trim().toLowerCase(Locale.ROOT);
        FileWriterStrategy strategy = strategies.get(type);
        if (strategy == null) {
            throw new IllegalArgumentException("不支持的文件类型: " + fileType + FileTypes.WRITABLE_HINT);
        }
        byte[] bytes;
        try {
            bytes = strategy.write(content == null ? Map.of() : content);
        } catch (IllegalArgumentException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalStateException("文件生成失败: " + e.getMessage(), e);
        }
        return persist(sessionId, turnId, ownerId, normalizeName(fileName, type),
                FileTypes.WRITABLE_MIME.getOrDefault(type, FileMimeTypes.OCTET_STREAM), bytes, true);
    }

    /** 外部下载字节落盘（download_file）。 */
    public AgentXArtifactEntity saveDownloaded(String sessionId, String turnId, String ownerId,
                                               String fileName, String mime, byte[] bytes) {
        sessionService.getOwned(sessionId, ownerId, false);
        String type = extensionOf(fileName);
        // 下载来源的同名文件可能是不同产物，不做覆写
        return persist(sessionId, turnId, ownerId, normalizeName(fileName, type.isEmpty() ? "bin" : type),
                mime == null || mime.isBlank() ? FileMimeTypes.OCTET_STREAM : mime, bytes, false);
    }

    public List<AgentXArtifactEntity> list(String ownerId, boolean admin, String sessionId) {
        sessionService.getOwned(sessionId, ownerId, admin);
        return repository.findBySessionIdOrderByIdDesc(sessionId);
    }

    public AgentXArtifactEntity getOwned(Long id, String ownerId, boolean admin) {
        AgentXArtifactEntity entity = repository.findById(id)
                .orElseThrow(() -> new AgentXException(AgentXException.CODE_NOT_FOUND, "产出不存在"));
        sessionService.getOwned(entity.getSessionId(), ownerId, admin);
        return entity;
    }

    public byte[] read(AgentXArtifactEntity entity) {
        Path path = resolve(entity);
        try {
            return Files.readAllBytes(path);
        } catch (IOException e) {
            throw new AgentXException(AgentXException.CODE_NOT_FOUND, "产出文件已丢失");
        }
    }

    /**
     * 计划写入产出：内容变化才生成新版本（计划-vN.md），同内容复用最新版本。
     * <p>
     * 版本号按会话已有计划文件的最大值递增，历史版本全部保留；
     * 同一会话的写入串行执行，避免并发轮次生成重复版本号。
     */
    public synchronized AgentXArtifactEntity writePlanVersion(String sessionId, String turnId, String ownerId,
                                                              String content) {
        String text = content == null ? "" : content.trim();
        if (text.isEmpty()) {
            throw new IllegalArgumentException("计划内容为空");
        }
        sessionService.getOwned(sessionId, ownerId, false);
        AgentXArtifactEntity latest = null;
        int maxVersion = 0;
        for (AgentXArtifactEntity entity : repository.findBySessionIdOrderByIdDesc(sessionId)) {
            Matcher matcher = PLAN_FILE.matcher(entity.getName());
            if (!matcher.matches()) {
                continue;
            }
            if (latest == null) {
                latest = entity;
            }
            maxVersion = Math.max(maxVersion, Integer.parseInt(matcher.group(1)));
        }
        if (latest != null && text.equals(new String(read(latest), StandardCharsets.UTF_8).trim())) {
            return latest;
        }
        return writeGenerated(sessionId, turnId, ownerId,
                PLAN_FILE_PREFIX + (maxVersion + 1) + "." + FileTypes.MD, FileTypes.MD, Map.of("text", text));
    }

    /** 会话最新的计划文件（计划-vN.md）；没有计划文件时返回空。 */
    public Optional<AgentXArtifactEntity> latestPlan(String sessionId) {
        return repository.findBySessionIdOrderByIdDesc(sessionId).stream()
                .filter(entity -> PLAN_FILE.matcher(entity.getName()).matches())
                .findFirst();
    }

    private Path resolve(AgentXArtifactEntity entity) {
        Path root = beans.artifactRoot();
        Path path = root.resolve(entity.getStoragePath()).normalize();
        if (!path.startsWith(root)) {
            throw new AgentXException(AgentXException.CODE_FORBIDDEN, "产出路径非法");
        }
        return path;
    }

    /**
     * 产出落盘：{@code replaceSameTurn} 为真时，同一轮次内的同名文件覆写上一份（行与磁盘文件都只留一份），
     * 跨轮次同名仍然是新版本。写入串行执行，避免并行工具调用同时判定「没有同名」各建一行。
     */
    private synchronized AgentXArtifactEntity persist(String sessionId, String turnId, String ownerId,
                                                      String name, String mime, byte[] bytes,
                                                      boolean replaceSameTurn) {
        if (bytes == null || bytes.length == 0) {
            throw new IllegalArgumentException("文件内容为空");
        }
        long max = properties.getMaxArtifactBytes();
        if (bytes.length > max) {
            throw new IllegalArgumentException("文件大小 " + formatSize(bytes.length)
                    + " 超过限制 " + formatSize(max));
        }
        AgentXArtifactEntity sameTurn = replaceSameTurn ? findSameTurn(sessionId, turnId, name) : null;
        AgentXArtifactEntity saved = sameTurn == null
                ? createNew(sessionId, turnId, ownerId, name, mime, bytes)
                : overwrite(sameTurn, mime, bytes);
        log.info("AgentX 产出落盘: id={}, sessionId={}, turnId={}, name={}, size={}, 覆写={}",
                saved.getId(), sessionId, turnId, name, bytes.length, sameTurn != null);
        try {
            eventPublisher.emit(sessionId, turnId, AgentXEventType.ARTIFACT_CREATED,
                    AgentXArtifactItem.from(saved).toPayload());
        } catch (Exception e) {
            // 事件只影响前端实时展示，失败不回收已落盘文件
            log.warn("AgentX 产出事件发送失败: id={}, reason={}", saved.getId(), e.getMessage(), e);
        }
        return saved;
    }

    /** 本轮次内已产出的同名文件；没有轮次或没有写过时返回空。 */
    private AgentXArtifactEntity findSameTurn(String sessionId, String turnId, String name) {
        if (turnId == null || turnId.isBlank()) {
            return null;
        }
        for (AgentXArtifactEntity entity : repository.findBySessionIdOrderByIdDesc(sessionId)) {
            if (turnId.equals(entity.getTurnId()) && name.equals(entity.getName())) {
                return entity;
            }
        }
        return null;
    }

    private AgentXArtifactEntity createNew(String sessionId, String turnId, String ownerId,
                                           String name, String mime, byte[] bytes) {
        Path dir = beans.userArtifacts(ownerId).resolve(sanitizeSession(sessionId));
        Path temp = null;
        Path target = null;
        AgentXArtifactEntity saved = null;
        try {
            Files.createDirectories(dir);
            String storageKey = UUID.randomUUID().toString().replace("-", "") + "_" + name;
            target = dir.resolve(storageKey).normalize();
            temp = Files.createTempFile(dir, "writing-", ".tmp");
            Files.write(temp, bytes);

            AgentXArtifactEntity entity = new AgentXArtifactEntity();
            entity.setSessionId(sessionId);
            entity.setTurnId(turnId);
            entity.setOwnerId(ownerId);
            entity.setName(name);
            entity.setMime(mime);
            entity.setSize((long) bytes.length);
            entity.setStoragePath(beans.artifactRoot().relativize(target).toString().replace('\\', '/'));
            entity.setCreateTime(LocalDateTime.now());
            saved = repository.save(entity);

            moveIntoPlace(temp, target);
            temp = null;
        } catch (IOException e) {
            deleteQuietly(temp);
            deleteQuietly(target);
            deleteRowQuietly(saved);
            throw new IllegalStateException("文件落盘失败: " + e.getMessage(), e);
        } catch (RuntimeException e) {
            deleteQuietly(temp);
            deleteQuietly(target);
            deleteRowQuietly(saved);
            throw e;
        }
        return saved;
    }

    /** 覆写已有产出：沿用原 storagePath 就地替换文件，失败时把库里的元信息还原回旧值。 */
    private AgentXArtifactEntity overwrite(AgentXArtifactEntity entity, String mime, byte[] bytes) {
        Path target = resolve(entity);
        Path temp = null;
        Long oldSize = entity.getSize();
        String oldMime = entity.getMime();
        LocalDateTime oldCreateTime = entity.getCreateTime();
        try {
            Files.createDirectories(target.getParent());
            temp = Files.createTempFile(target.getParent(), "writing-", ".tmp");
            Files.write(temp, bytes);

            entity.setMime(mime);
            entity.setSize((long) bytes.length);
            entity.setCreateTime(LocalDateTime.now());
            AgentXArtifactEntity saved = repository.save(entity);

            moveOverExisting(temp, target);
            temp = null;
            return saved;
        } catch (Exception e) {
            deleteQuietly(temp);
            entity.setSize(oldSize);
            entity.setMime(oldMime);
            entity.setCreateTime(oldCreateTime);
            try {
                repository.save(entity);
            } catch (Exception rollbackError) {
                log.warn("回滚产出记录失败: id={}", entity.getId(), rollbackError);
            }
            if (e instanceof IOException ioException) {
                throw new IllegalStateException("文件落盘失败: " + e.getMessage(), ioException);
            }
            throw e instanceof RuntimeException runtimeException
                    ? runtimeException
                    : new IllegalStateException("文件落盘失败: " + e.getMessage(), e);
        }
    }

    private void moveIntoPlace(Path temp, Path target) throws IOException {
        try {
            Files.move(temp, target, StandardCopyOption.ATOMIC_MOVE);
        } catch (AtomicMoveNotSupportedException e) {
            Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING);
        }
    }

    private void moveOverExisting(Path temp, Path target) throws IOException {
        try {
            Files.move(temp, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } catch (AtomicMoveNotSupportedException e) {
            Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING);
        }
    }

    private void deleteQuietly(Path path) {
        if (path == null) {
            return;
        }
        try {
            Files.deleteIfExists(path);
        } catch (IOException e) {
            log.warn("清理临时产出失败: path={}", path, e);
        }
    }

    private void deleteRowQuietly(AgentXArtifactEntity entity) {
        if (entity == null || entity.getId() == null) {
            return;
        }
        try {
            repository.deleteById(entity.getId());
        } catch (Exception e) {
            log.warn("回滚产出记录失败: id={}", entity.getId(), e);
        }
    }

    private String normalizeName(String fileName, String fallbackType) {
        String raw = fileName == null ? "" : fileName.trim();
        if (raw.isEmpty()) {
            raw = "artifact-" + System.currentTimeMillis() + "." + fallbackType;
        }
        String sanitized = raw.replaceAll("[^a-zA-Z0-9._\\-\\u4e00-\\u9fff]", "_");
        if (sanitized.isBlank() || sanitized.equals(".") || sanitized.equals("..")) {
            sanitized = "artifact-" + System.currentTimeMillis();
        }
        if (sanitized.length() > 200) {
            String extension = extensionOf(sanitized);
            int keep = Math.max(1, 200 - (extension.isEmpty() ? 0 : extension.length() + 1));
            sanitized = sanitized.substring(0, keep) + (extension.isEmpty() ? "" : "." + extension);
        }
        return sanitized;
    }

    private String sanitizeSession(String sessionId) {
        return sessionId.replaceAll("[^a-zA-Z0-9._-]", "_");
    }

    private String extensionOf(String fileName) {
        if (fileName == null) {
            return "";
        }
        int dot = fileName.lastIndexOf('.');
        if (dot < 0 || dot == fileName.length() - 1) {
            return "";
        }
        return fileName.substring(dot + 1).toLowerCase(Locale.ROOT);
    }

    private String formatSize(long bytes) {
        if (bytes < 1024) {
            return bytes + " B";
        }
        if (bytes < 1024 * 1024) {
            return String.format("%.1f KB", bytes / 1024.0);
        }
        return String.format("%.1f MB", bytes / (1024.0 * 1024));
    }
}
