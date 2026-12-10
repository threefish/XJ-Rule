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

import cn.xjbpm.rule.agentx.AgentXException;
import cn.xjbpm.rule.agentx.config.AgentXBeans;
import cn.xjbpm.rule.agentx.config.AgentXProperties;
import cn.xjbpm.rule.constant.Messages;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.constructor.SafeConstructor;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * 全局/个人技能目录管理。
 * <p>
 * 目录布局与框架技能层一一对应：全局为 {@code globalSkillsPath}，个人为
 * {@code workspace/{username}/skills}，同名时个人覆盖全局。技能只支持 SKILL.md 提示词
 * 与参考资料，Shell 已禁用，不存在脚本执行路径。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class AgentXSkillService {

    public static final String SCOPE_GLOBAL = "GLOBAL";
    public static final String SCOPE_PERSONAL = "PERSONAL";
    public static final String SCOPE_ALL = "ALL";
    public static final String SKILL_FILE = "SKILL.md";

    private static final Pattern NAME_PATTERN = Pattern.compile("^[a-zA-Z0-9][a-zA-Z0-9._-]{0,63}$");
    private static final int MAX_BODY_LENGTH = 100_000;
    private static final int MAX_FILES = 50;
    private static final long MAX_FILE_BYTES = 512 * 1024;

    private final AgentXBeans beans;
    private final AgentXProperties properties;
    private final ObjectMapper objectMapper;

    /** 列表：ALL 时个人同名技能覆盖全局，只保留一份。 */
    public List<AgentXSkillItem> list(String userId, String rawScope) {
        String scope = normalizeScope(rawScope, SCOPE_ALL);
        Map<String, AgentXSkillItem> merged = new LinkedHashMap<>();
        if (!SCOPE_PERSONAL.equals(scope)) {
            readAll(beans.globalSkillsDir(), SCOPE_GLOBAL, null).forEach(item -> merged.put(item.name(), item));
        }
        if (!SCOPE_GLOBAL.equals(scope)) {
            readAll(personalSkills(requireUser(userId)), SCOPE_PERSONAL, userId)
                    .forEach(item -> merged.put(item.name(), item));
        }
        return merged.values().stream()
                .sorted(Comparator.comparing(AgentXSkillItem::name))
                .toList();
    }

    /** 读取技能文件：ALL 时个人优先，个人没有该技能再退回全局。 */
    public AgentXSkillContent read(String userId, String rawScope, String name, String file) {
        String scope = normalizeScope(rawScope, SCOPE_ALL);
        String skillName = requireName(name);
        String targetFile = file == null || file.isBlank() ? SKILL_FILE : file.trim();

        if (SCOPE_PERSONAL.equals(scope)) {
            return readFrom(personalSkills(requireUser(userId)), SCOPE_PERSONAL, userId, skillName, targetFile);
        }
        if (SCOPE_GLOBAL.equals(scope)) {
            return readFrom(beans.globalSkillsDir(), SCOPE_GLOBAL, null, skillName, targetFile);
        }
        Path personalBase = personalSkills(requireUser(userId));
        if (Files.isDirectory(personalBase.resolve(skillName))) {
            return readFrom(personalBase, SCOPE_PERSONAL, userId, skillName, targetFile);
        }
        return readFrom(beans.globalSkillsDir(), SCOPE_GLOBAL, null, skillName, targetFile);
    }

    /** 保存（新建或覆盖）：全局仅管理员，个人仅本人。 */
    public AgentXSkillItem save(String userId, boolean admin, String rawScope, String name,
                                String description, String body) {
        String scope = normalizeWriteScope(rawScope, SCOPE_PERSONAL);
        requireWritable(scope, admin);
        String skillName = requireName(name);
        String skillDescription = requireDescription(description);
        String skillBody = requireBody(body);

        Path base = baseDir(scope, userId);
        Path skillDir = resolveInside(base, skillName);
        if (AgentXSkillMirror.read(skillDir, objectMapper) != null) {
            throw new AgentXException(AgentXException.CODE_INVALID_STATE,
                    "该技能由「技能管理」同步，请到技能管理中修改");
        }
        try {
            Files.createDirectories(skillDir);
            writeAtomically(skillDir.resolve(SKILL_FILE), buildMarkdown(skillName, skillDescription, skillBody));
        } catch (IOException e) {
            throw new AgentXException(AgentXException.CODE_INVALID_STATE, "技能写入失败: " + e.getMessage());
        }
        log.info("AgentX 技能保存: scope={}, owner={}, name={}", scope,
                SCOPE_PERSONAL.equals(scope) ? userId : null, skillName);
        AgentXSkillItem item = readItem(skillDir, scope, SCOPE_PERSONAL.equals(scope) ? userId : null);
        if (item == null) {
            throw new AgentXException(AgentXException.CODE_INVALID_STATE, "技能写入后解析失败，请检查 SKILL.md 格式");
        }
        return item;
    }

    /** 删除技能目录；全局仅管理员。 */
    public void delete(String userId, boolean admin, String rawScope, String name) {
        String scope = normalizeWriteScope(rawScope, SCOPE_PERSONAL);
        requireWritable(scope, admin);
        String skillName = requireName(name);
        Path skillDir = resolveInside(baseDir(scope, userId), skillName);
        if (!Files.isDirectory(skillDir)) {
            throw new IllegalArgumentException("技能不存在: " + skillName);
        }
        if (AgentXSkillMirror.read(skillDir, objectMapper) != null) {
            throw new AgentXException(AgentXException.CODE_INVALID_STATE,
                    "该技能由「技能管理」同步，请到技能管理中修改");
        }
        try (Stream<Path> walk = Files.walk(skillDir)) {
            List<Path> paths = walk.sorted(Comparator.reverseOrder()).toList();
            for (Path path : paths) {
                Files.deleteIfExists(path);
            }
        } catch (IOException e) {
            throw new AgentXException(AgentXException.CODE_INVALID_STATE, "技能删除失败: " + e.getMessage());
        }
        log.info("AgentX 技能删除: scope={}, owner={}, name={}", scope,
                SCOPE_PERSONAL.equals(scope) ? userId : null, skillName);
    }

    private AgentXSkillContent readFrom(Path base, String scope, String ownerId, String name, String file) {
        Path skillDir = resolveInside(base, name);
        if (!Files.isDirectory(skillDir)) {
            throw new IllegalArgumentException("技能不存在: " + name);
        }
        SkillDoc doc = parse(readFile(skillDir.resolve(SKILL_FILE)));
        if (doc == null) {
            throw new IllegalArgumentException("技能格式无效: " + name + "/" + SKILL_FILE);
        }
        String content = readFile(resolveInside(skillDir, file));
        return new AgentXSkillContent(doc.name(), doc.description(), scope, ownerId, file, content);
    }

    private List<AgentXSkillItem> readAll(Path base, String scope, String ownerId) {
        if (!Files.isDirectory(base)) {
            return List.of();
        }
        try (Stream<Path> list = Files.list(base)) {
            return list.filter(Files::isDirectory)
                    .map(dir -> readItem(dir, scope, ownerId))
                    .filter(Objects::nonNull)
                    .toList();
        } catch (IOException e) {
            log.warn("AgentX 技能目录读取失败: base={}, reason={}", base, e.getMessage());
            return List.of();
        }
    }

    private AgentXSkillItem readItem(Path skillDir, String scope, String ownerId) {
        Path skillFile = skillDir.resolve(SKILL_FILE);
        if (!Files.isRegularFile(skillFile)) {
            return null;
        }
        try {
            SkillDoc doc = parse(Files.readString(skillFile, StandardCharsets.UTF_8));
            if (doc == null) {
                log.warn("AgentX 技能缺少有效 frontmatter，已跳过: file={}", skillFile);
                return null;
            }
            LocalDateTime updateTime = LocalDateTime.ofInstant(
                    Files.getLastModifiedTime(skillFile).toInstant(), ZoneId.systemDefault());
            AgentXSkillMirror mirror = AgentXSkillMirror.read(skillDir, objectMapper);
            return new AgentXSkillItem(doc.name(), doc.description(), scope, ownerId,
                    listFiles(skillDir), updateTime,
                    mirror != null && mirror.builtin(),
                    mirror == null ? null : mirror.displayName(),
                    mirror != null);
        } catch (IOException e) {
            log.warn("AgentX 技能读取失败: file={}, reason={}", skillFile, e.getMessage());
            return null;
        }
    }

    private List<String> listFiles(Path skillDir) {
        List<String> files = new ArrayList<>();
        try (Stream<Path> walk = Files.walk(skillDir)) {
            walk.filter(Files::isRegularFile)
                    .map(path -> skillDir.relativize(path).toString().replace('\\', '/'))
                    .filter(relative -> !SKILL_FILE.equals(relative))
                    .filter(relative -> !relative.startsWith("."))
                    .sorted()
                    .limit(MAX_FILES)
                    .forEach(files::add);
        } catch (IOException e) {
            log.debug("AgentX 技能资料枚举失败: dir={}, reason={}", skillDir, e.getMessage());
        }
        return files;
    }

    private SkillDoc parse(String markdown) {
        if (markdown == null) {
            return null;
        }
        String text = markdown.replace("\r\n", "\n");
        if (!text.startsWith("---\n")) {
            return null;
        }
        int close = text.indexOf("\n---", 4);
        if (close < 0) {
            return null;
        }
        String yamlText = text.substring(4, close);
        String body = text.substring(close + 4).trim();
        if (body.isEmpty()) {
            return null;
        }
        try {
            Yaml yaml = new Yaml(new SafeConstructor(new LoaderOptions()));
            Object loaded = yaml.load(yamlText);
            if (!(loaded instanceof Map<?, ?> map)) {
                return null;
            }
            Object name = map.get("name");
            Object description = map.get("description");
            if (name == null || description == null) {
                return null;
            }
            String nameText = name.toString().trim();
            String descriptionText = description.toString().trim();
            if (nameText.isEmpty() || descriptionText.isEmpty()) {
                return null;
            }
            return new SkillDoc(nameText, descriptionText, body);
        } catch (Exception e) {
            log.warn("AgentX 技能 frontmatter 解析失败: {}", e.getMessage());
            return null;
        }
    }

    /** 渲染 SKILL.md；技能镜像复用同一格式，保证解析结果一致。 */
    static String buildMarkdown(String name, String description, String body) {
        Map<String, Object> frontmatter = new LinkedHashMap<>();
        frontmatter.put("name", name);
        frontmatter.put("description", description);
        String yaml = new Yaml(new SafeConstructor(new LoaderOptions())).dump(frontmatter);
        return "---\n" + yaml + "---\n\n" + body.trim() + "\n";
    }

    private void writeAtomically(Path target, String content) throws IOException {
        Path temp = Files.createTempFile(target.getParent(), ".skill", ".tmp");
        try {
            Files.writeString(temp, content, StandardCharsets.UTF_8);
            try {
                Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            Files.deleteIfExists(temp);
        }
    }

    private String readFile(Path file) {
        if (!Files.isRegularFile(file)) {
            throw new IllegalArgumentException("技能文件不存在: " + file.getFileName());
        }
        try {
            if (Files.size(file) > MAX_FILE_BYTES) {
                throw new IllegalArgumentException("技能文件过大，最大 512KB: " + file.getFileName());
            }
            return Files.readString(file, StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new IllegalArgumentException("技能文件读取失败（仅支持文本文件）: " + file.getFileName());
        }
    }

    private Path personalSkills(String userId) {
        return beans.userWorkspace(requireUser(userId)).resolve("skills");
    }

    private Path baseDir(String scope, String userId) {
        return SCOPE_GLOBAL.equals(scope) ? beans.globalSkillsDir() : personalSkills(userId);
    }

    private Path resolveInside(Path base, String relative) {
        Path normalizedBase = base.toAbsolutePath().normalize();
        Path resolved = normalizedBase.resolve(relative).normalize();
        if (!resolved.startsWith(normalizedBase)) {
            throw new IllegalArgumentException("非法路径: " + relative);
        }
        return resolved;
    }

    private void requireWritable(String scope, boolean admin) {
        if (SCOPE_GLOBAL.equals(scope) && !admin) {
            throw new AgentXException(AgentXException.CODE_FORBIDDEN, "全局技能仅管理员可维护");
        }
    }

    private String requireUser(String userId) {
        if (userId == null || userId.isBlank()) {
            throw new AgentXException(AgentXException.CODE_FORBIDDEN, Messages.NOT_LOGGED_IN);
        }
        return userId;
    }

    private String requireName(String name) {
        if (name == null || name.isBlank()) {
            throw new IllegalArgumentException("技能名称不能为空");
        }
        String skillName = name.trim();
        if (!NAME_PATTERN.matcher(skillName).matches()) {
            throw new IllegalArgumentException("技能名称仅支持字母、数字、点、下划线与短横线，且以字母或数字开头");
        }
        return skillName;
    }

    private String requireDescription(String description) {
        if (description == null || description.isBlank()) {
            throw new IllegalArgumentException("技能描述不能为空");
        }
        String text = description.trim();
        int max = properties.getSkillDescriptionMax();
        return text.length() > max ? text.substring(0, max) : text;
    }

    private String requireBody(String body) {
        if (body == null || body.isBlank()) {
            throw new IllegalArgumentException("技能正文不能为空");
        }
        String text = body.trim();
        if (text.length() > MAX_BODY_LENGTH) {
            throw new IllegalArgumentException("技能正文过长，最大 " + MAX_BODY_LENGTH + " 字");
        }
        return text;
    }

    private String normalizeScope(String rawScope, String defaultValue) {
        if (rawScope == null || rawScope.isBlank()) {
            return defaultValue;
        }
        return switch (rawScope.trim().toLowerCase(Locale.ROOT)) {
            case "personal" -> SCOPE_PERSONAL;
            case "global" -> SCOPE_GLOBAL;
            case "all" -> SCOPE_ALL;
            default -> throw new IllegalArgumentException("未知作用域: " + rawScope + "（可选 personal/global/all）");
        };
    }

    private String normalizeWriteScope(String rawScope, String defaultValue) {
        String scope = normalizeScope(rawScope, defaultValue);
        if (SCOPE_ALL.equals(scope)) {
            throw new IllegalArgumentException("写操作必须指定 personal 或 global");
        }
        return scope;
    }

    private record SkillDoc(String name, String description, String body) {
    }
}
