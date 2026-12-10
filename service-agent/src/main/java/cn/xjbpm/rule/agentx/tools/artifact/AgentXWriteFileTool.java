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
package cn.xjbpm.rule.agentx.tools.artifact;

import cn.xjbpm.rule.agentx.artifact.AgentXArtifactItem;
import cn.xjbpm.rule.agentx.artifact.AgentXArtifactService;
import cn.xjbpm.rule.agentx.kernel.AgentXTool;
import cn.xjbpm.rule.agentx.kernel.AgentXToolContext;
import cn.xjbpm.rule.constant.FileTypes;
import cn.xjbpm.rule.constant.ToolNames;
import cn.xjbpm.rule.repository.entity.AgentXArtifactEntity;
import cn.xjbpm.rule.service.UserContext;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 生成文件产出：结构化内容按类型渲染并落盘，前端收到 artifact_created 后可预览/下载。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
public class AgentXWriteFileTool extends AgentXTool {

    private final AgentXToolContext context;
    private final AgentXArtifactService artifactService;
    private final ObjectMapper objectMapper;

    public AgentXWriteFileTool(AgentXToolContext context, AgentXArtifactService artifactService,
                               ObjectMapper objectMapper) {
        super(Spec.write(ToolNames.WRITE_FILE,
                "生成文件产出，支持 " + String.join("/", FileTypes.WRITABLE_LIST)
                        + "；content 只填与 fileType 对应的键。",
                schema()), context);
        this.context = context;
        this.artifactService = artifactService;
        this.objectMapper = objectMapper;
    }

    private static Map<String, Object> schema() {
        Map<String, Object> contentProperties = new LinkedHashMap<>();
        contentProperties.put("text", Map.of("type", "string", "description", "csv/txt/json/md 的纯文本内容"));
        contentProperties.put("sheets", Map.of("type", "array", "description", "xlsx 工作表数组",
                "items", Map.of("type", "object", "properties", Map.of(
                        "name", Map.of("type", "string", "description", "工作表名"),
                        "headers", Map.of("type", "array", "items", Map.of("type", "string")),
                        "rows", Map.of("type", "array", "items", Map.of("type", "array"))))));
        contentProperties.put("markdown", Map.of("type", "string", "description", "pdf/docx 的 Markdown 正文"));
        contentProperties.put("html", Map.of("type", "string",
                "description", "html 正文；pdf/docx 也可用它替代 markdown"));
        contentProperties.put("slides", Map.of("type", "array", "description", "pptx 幻灯片数组",
                "items", Map.of("type", "object", "properties", Map.of(
                        "title", Map.of("type", "string"),
                        "subtitle", Map.of("type", "string"),
                        "bullets", Map.of("type", "array", "items", Map.of("type", "string")),
                        "content", Map.of("type", "string"),
                        "headers", Map.of("type", "array", "items", Map.of("type", "string")),
                        "rows", Map.of("type", "array", "items", Map.of("type", "array"))))));

        Map<String, Object> properties = new LinkedHashMap<>();
        properties.put("fileName", Map.of("type", "string",
                "description", "文件名，含扩展名，如 report.xlsx、summary.pdf"));
        properties.put("fileType", Map.of("type", "string",
                "enum", FileTypes.WRITABLE_LIST,
                "description", "文件类型"));
        properties.put("content", Map.of("type", "object",
                "description", "文件内容，按 fileType 只填对应键",
                "properties", contentProperties));

        Map<String, Object> schema = new LinkedHashMap<>();
        schema.put("type", "object");
        schema.put("properties", properties);
        schema.put("required", List.of("fileName", "fileType", "content"));
        return schema;
    }

    @Override
    @SuppressWarnings("unchecked")
    protected String execute(Map<String, Object> input) {
        String username = UserContext.requireUsername();
        Object content = input == null ? null : input.get("content");
        AgentXArtifactEntity entity = artifactService.writeGenerated(
                context.sessionId(), context.turnId(), username,
                text(input, "fileName"), text(input, "fileType"),
                content instanceof Map<?, ?> map ? (Map<String, Object>) map : Map.of());
        try {
            return objectMapper.writeValueAsString(AgentXArtifactItem.from(entity).toPayload());
        } catch (Exception e) {
            throw new IllegalStateException("结果序列化失败: " + e.getMessage(), e);
        }
    }

    private String text(Map<String, Object> input, String key) {
        Object value = input == null ? null : input.get(key);
        return value == null ? null : value.toString();
    }
}
