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

package cn.xjbpm.rule.service;

import lombok.extern.slf4j.Slf4j;
import org.springframework.core.io.Resource;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;
import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 内置技能基线加载器
 * <p>
 * 基线文件位于 classpath:skills/*.md，文件名（去 .md）即 skillKey，
 * 头部 frontmatter 提供 name/description/category/builtin，正文为注入提示词的技能内容。
 * frontmatter 省略 builtin 时按内置常驻处理。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
@Slf4j
@Service
public class BuiltinSkillLoader {

    private static final String LOCATION_PATTERN = "classpath*:skills/*.md";

    public record BuiltinSkill(String skillKey, String name, String description, String category, String content,
                               boolean builtin) {
    }

    public Map<String, BuiltinSkill> loadAll() {
        Map<String, BuiltinSkill> result = new LinkedHashMap<>();
        try {
            Resource[] resources = new PathMatchingResourcePatternResolver(getClass().getClassLoader())
                    .getResources(LOCATION_PATTERN);
            for (Resource resource : resources) {
                String filename = resource.getFilename();
                if (filename == null || !filename.endsWith(".md")) {
                    continue;
                }
                String skillKey = filename.substring(0, filename.length() - 3);
                String raw = new String(resource.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
                BuiltinSkill skill = parse(skillKey, raw);
                if (skill != null) {
                    result.put(skillKey, skill);
                }
            }
        } catch (Exception e) {
            log.error("加载内置技能基线失败", e);
        }
        log.info("内置技能基线加载完成，共 {} 个: {}", result.size(), result.keySet());
        return result;
    }

    /**
     * 按 skillKey 读取基线，文件不存在或 skillKey 非法返回 null
     */
    public BuiltinSkill load(String skillKey) {
        if (skillKey == null || !skillKey.matches("[a-z0-9-]{1,64}")) {
            return null;
        }
        return loadAll().get(skillKey);
    }

    private BuiltinSkill parse(String skillKey, String raw) {
        String text = raw.replace("\r\n", "\n").trim();
        if (text.isEmpty()) {
            return null;
        }
        String name = skillKey;
        String description = null;
        String category = null;
        boolean builtin = true;
        String body = text;
        if (text.startsWith("---\n")) {
            int end = text.indexOf("\n---\n", 3);
            if (end > 0) {
                for (String line : text.substring(4, end).split("\n")) {
                    int idx = line.indexOf(':');
                    if (idx <= 0) {
                        continue;
                    }
                    String key = line.substring(0, idx).trim();
                    String value = line.substring(idx + 1).trim();
                    switch (key) {
                        case "name" -> name = value;
                        case "description" -> description = value;
                        case "category" -> category = value;
                        case "builtin" -> builtin = !"false".equalsIgnoreCase(value);
                        default -> {
                        }
                    }
                }
                body = text.substring(end + 5).trim();
            }
        }
        if (body.isEmpty()) {
            log.warn("内置技能基线正文为空，已跳过: skillKey={}", skillKey);
            return null;
        }
        return new BuiltinSkill(skillKey, name, description, category, body, builtin);
    }
}
