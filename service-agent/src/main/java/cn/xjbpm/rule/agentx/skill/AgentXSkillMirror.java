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

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 技能目录镜像标记：区分「技能管理同步生成」与用户原生文件技能。
 * <p>
 * 只有带合法标记的目录才会被同步覆盖或清理，原生目录永远不碰。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
record AgentXSkillMirror(long skillId, String skillKey, boolean builtin, String ownerId,
                         String displayName, String contentHash) {

    static final String MARKER_FILE = ".agentx-mirror.json";
    static final String SOURCE_DB = "db";
    static final int BRIDGE_VERSION = 1;

    /** 读取合法标记；不存在、损坏、来源或版本不符都按原生目录处理（返回 null）。 */
    static AgentXSkillMirror read(Path skillDir, ObjectMapper objectMapper) {
        Path marker = skillDir.resolve(MARKER_FILE);
        if (!Files.isRegularFile(marker)) {
            return null;
        }
        try {
            JsonNode node = objectMapper.readTree(Files.readString(marker, StandardCharsets.UTF_8));
            if (!SOURCE_DB.equals(node.path("source").asText())
                    || node.path("bridgeVersion").asInt() != BRIDGE_VERSION) {
                return null;
            }
            JsonNode id = node.get("skillId");
            if (id == null || !id.canConvertToLong() || !node.hasNonNull("skillKey")) {
                return null;
            }
            return new AgentXSkillMirror(id.asLong(), node.get("skillKey").asText(),
                    node.path("builtin").asBoolean(), textOrNull(node, "ownerId"),
                    textOrNull(node, "displayName"), textOrNull(node, "contentHash"));
        } catch (Exception e) {
            return null;
        }
    }

    void write(Path skillDir, ObjectMapper objectMapper) throws IOException {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("source", SOURCE_DB);
        data.put("bridgeVersion", BRIDGE_VERSION);
        data.put("skillId", skillId);
        data.put("skillKey", skillKey);
        data.put("builtin", builtin);
        data.put("ownerId", ownerId);
        data.put("displayName", displayName);
        data.put("contentHash", contentHash);
        data.put("syncedAt", java.time.LocalDateTime.now().toString());
        String json = objectMapper.writeValueAsString(data);
        Path marker = skillDir.resolve(MARKER_FILE);
        Path temp = Files.createTempFile(skillDir, ".mirror", ".tmp");
        try {
            Files.writeString(temp, json, StandardCharsets.UTF_8);
            try {
                Files.move(temp, marker, StandardCopyOption.REPLACE_EXISTING,
                        StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(temp, marker, StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            Files.deleteIfExists(temp);
        }
    }

    private static String textOrNull(JsonNode node, String field) {
        JsonNode value = node.get(field);
        return value == null || value.isNull() ? null : value.asText();
    }
}
