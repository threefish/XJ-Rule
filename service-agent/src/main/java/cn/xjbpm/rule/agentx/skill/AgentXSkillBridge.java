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
package cn.xjbpm.rule.agentx.skill;

import cn.xjbpm.rule.agentx.config.AgentXBeans;
import cn.xjbpm.rule.agentx.config.AgentXProperties;
import cn.xjbpm.rule.repository.SkillRepository;
import cn.xjbpm.rule.repository.entity.SkillEntity;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantLock;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * 「技能管理」到 AgentX 技能目录的单向镜像。
 * <p>
 * AgentX 技能层只认文件系统：内置技能进全局目录，用户自建技能进个人目录。同步带标记文件，
 * 原生文件技能优先且永不覆盖；同步失败只记日志，不影响聊天与目录读取。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class AgentXSkillBridge {

    private static final Pattern KEY_PATTERN = Pattern.compile("^[a-zA-Z0-9][a-zA-Z0-9._-]{0,63}$");
    private static final long LOCK_TIMEOUT_SECONDS = 2;

    private final SkillRepository skillRepository;
    private final AgentXBeans beans;
    private final AgentXProperties properties;
    private final ObjectMapper objectMapper;
    private final ConcurrentHashMap<String, ReentrantLock> locks = new ConcurrentHashMap<>();

    /** 启动预热：只同步全局内置技能，个人技能按需同步。 */
    public void syncGlobal() {
        withLock("global", this::mirrorBuiltins);
    }

    /** 同步全局内置 + 指定用户的个人技能。 */
    public void syncUser(String username) {
        withLock("global", this::mirrorBuiltins);
        if (username != null && !username.isBlank()) {
            withLock("user:" + username, () -> mirrorPersonal(username));
        }
    }

    /** 技能目录是否由「技能管理」同步生成。 */
    public boolean isMirrored(Path skillDir) {
        return Files.isDirectory(skillDir) && AgentXSkillMirror.read(skillDir, objectMapper) != null;
    }

    private void mirrorBuiltins() {
        List<SkillEntity> entities = skillRepository.findByEnabledTrueAndBuiltinTrueOrderBySortOrderAscIdAsc();
        mirrorInto(beans.globalSkillsDir(), entities, true, null);
    }

    private void mirrorPersonal(String username) {
        List<SkillEntity> entities = skillRepository
                .findByEnabledTrueAndBuiltinFalseAndOwnerIdOrderBySortOrderAscIdAsc(username);
        mirrorInto(beans.userWorkspace(username).resolve("skills"), entities, false, username);
    }

    private void mirrorInto(Path base, List<SkillEntity> entities, boolean builtinScope, String ownerId) {
        Map<String, SkillEntity> wanted = new LinkedHashMap<>();
        for (SkillEntity entity : entities) {
            String key = entity.getSkillKey();
            if (key == null || !KEY_PATTERN.matcher(key).matches()) {
                log.warn("技能标识不合法，跳过镜像: key={}, name={}", key, entity.getName());
                continue;
            }
            if (entity.getContent() == null || entity.getContent().isBlank()) {
                log.warn("技能正文为空，跳过镜像: key={}", key);
                continue;
            }
            wanted.put(key, entity);
        }
        try {
            Files.createDirectories(base);
        } catch (IOException e) {
            log.warn("技能镜像目录创建失败: base={}, reason={}", base, e.getMessage());
            return;
        }

        int written = 0;
        for (Map.Entry<String, SkillEntity> entry : wanted.entrySet()) {
            if (mirrorOne(base, entry.getKey(), entry.getValue(), builtinScope, ownerId)) {
                written++;
            }
        }
        int removed = cleanup(base, wanted.keySet(), builtinScope, ownerId);
        if (written > 0 || removed > 0) {
            log.info("技能镜像完成: base={}, builtin={}, owner={}, written={}, removed={}",
                    base, builtinScope, ownerId, written, removed);
        }
    }

    private boolean mirrorOne(Path base, String key, SkillEntity entity, boolean builtinScope, String ownerId) {
        Path baseAbs = base.toAbsolutePath().normalize();
        Path skillDir = baseAbs.resolve(key).normalize();
        if (!skillDir.startsWith(baseAbs)) {
            log.warn("技能镜像路径越界，跳过: key={}", key);
            return false;
        }
        try {
            AgentXSkillMirror existing = AgentXSkillMirror.read(skillDir, objectMapper);
            if (Files.exists(skillDir) && existing == null) {
                log.debug("目录已存在且非镜像生成，按原生技能优先: {}", skillDir);
                return false;
            }
            String description = sanitizeDescription(entity);
            String markdown = AgentXSkillService.buildMarkdown(key, description, entity.getContent());
            String hash = sha256(markdown);
            if (existing != null && hash.equals(existing.contentHash())
                    && Files.isRegularFile(skillDir.resolve(AgentXSkillService.SKILL_FILE))) {
                return false;
            }
            Files.createDirectories(skillDir);
            AgentXSkillMirror marker = new AgentXSkillMirror(entity.getId(), key, builtinScope,
                    ownerId, entity.getName(), hash);
            if (existing == null) {
                // 先落标记再写正文：中途崩溃时下次同步会因哈希不一致自动补写
                marker.write(skillDir, objectMapper);
            }
            writeAtomically(skillDir.resolve(AgentXSkillService.SKILL_FILE), markdown);
            marker.write(skillDir, objectMapper);
            log.info("镜像技能: key={}, builtin={}, owner={}, dir={}", key, builtinScope, ownerId, skillDir);
            return true;
        } catch (Exception e) {
            log.warn("技能镜像失败: key={}, dir={}, reason={}", key, skillDir, e.getMessage());
            return false;
        }
    }

    private int cleanup(Path base, java.util.Set<String> wanted, boolean builtinScope, String ownerId) {
        int removed = 0;
        try (Stream<Path> list = Files.list(base)) {
            List<Path> dirs = list.filter(Files::isDirectory).toList();
            for (Path dir : dirs) {
                AgentXSkillMirror marker = AgentXSkillMirror.read(dir, objectMapper);
                if (marker == null) {
                    continue;
                }
                if (builtinScope != marker.builtin()) {
                    continue;
                }
                if (!builtinScope && (ownerId == null || !ownerId.equals(marker.ownerId()))) {
                    continue;
                }
                if (wanted.contains(dir.getFileName().toString())) {
                    continue;
                }
                deleteRecursively(dir);
                removed++;
                log.info("清理失效镜像技能: dir={}", dir);
            }
        } catch (IOException e) {
            log.warn("技能镜像清理失败: base={}, reason={}", base, e.getMessage());
        }
        return removed;
    }

    private void deleteRecursively(Path dir) throws IOException {
        try (Stream<Path> walk = Files.walk(dir)) {
            for (Path path : walk.sorted(Comparator.reverseOrder()).toList()) {
                Files.deleteIfExists(path);
            }
        }
    }

    private String sanitizeDescription(SkillEntity entity) {
        String raw = entity.getDescription();
        if (raw == null || raw.isBlank()) {
            raw = entity.getName();
        }
        if (raw == null || raw.isBlank()) {
            raw = entity.getSkillKey();
        }
        String text = raw.replaceAll("\\s+", " ").trim();
        int max = properties.getSkillIndexDescriptionMax();
        return text.length() > max ? text.substring(0, max) : text;
    }

    private void writeAtomically(Path target, String content) throws IOException {
        Path temp = Files.createTempFile(target.getParent(), ".skill", ".tmp");
        try {
            Files.writeString(temp, content, StandardCharsets.UTF_8);
            try {
                Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING,
                        StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            Files.deleteIfExists(temp);
        }
    }

    private String sha256(String content) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(digest.digest(content.getBytes(StandardCharsets.UTF_8)))
                    .toLowerCase(Locale.ROOT);
        } catch (Exception e) {
            throw new IllegalStateException("哈希计算失败: " + e.getMessage(), e);
        }
    }

    private void withLock(String key, Runnable action) {
        ReentrantLock lock = locks.computeIfAbsent(key, k -> new ReentrantLock());
        boolean locked = false;
        try {
            locked = lock.tryLock(LOCK_TIMEOUT_SECONDS, TimeUnit.SECONDS);
            if (!locked) {
                log.warn("技能镜像并发冲突，本次跳过: key={}", key);
                return;
            }
            action.run();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            log.warn("技能镜像等待中断: key={}", key);
        } catch (Exception e) {
            log.warn("技能镜像失败: key={}, reason={}", key, e.getMessage());
        } finally {
            if (locked) {
                lock.unlock();
            }
        }
    }
}
