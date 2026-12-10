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

package cn.xjbpm.rule.mcp.tool;

import cn.xjbpm.rule.mcp.converter.McpResponseConverter;
import cn.xjbpm.rule.repository.entity.ChatAttachmentEntity;
import cn.xjbpm.rule.service.FileAccessUrlHelper;
import cn.xjbpm.rule.service.FileWriteService;
import cn.xjbpm.rule.service.SessionContext;
import io.modelcontextprotocol.server.McpSyncServerExchange;
import io.modelcontextprotocol.spec.McpSchema;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 文件写入工具处理器
 * <p>
 * 接收 AI Agent 的结构化内容，生成对应格式的文件并保存，
 * 返回文件 ID 和下载信息。
 */
@Slf4j
@RequiredArgsConstructor
public class ChatFileWriteToolHandler {

    private final FileWriteService fileWriteService;
    private final FileAccessUrlHelper fileAccessUrlHelper;

    @SuppressWarnings("unchecked")
    public McpSchema.CallToolResult writeFile(McpSyncServerExchange exchange, Map<String, Object> args) {
        try {
            String fileName = McpResponseConverter.getStringParam(args, "fileName");
            if (fileName == null || fileName.isBlank()) {
                return McpResponseConverter.error("缺少必填参数 fileName");
            }

            String fileType = McpResponseConverter.getStringParam(args, "fileType");
            if (fileType == null || fileType.isBlank()) {
                return McpResponseConverter.error("缺少必填参数 fileType");
            }

            Object contentObj = args.get("content");
            if (contentObj == null) {
                return McpResponseConverter.error("缺少必填参数 content");
            }

            Map<String, Object> content;
            if (contentObj instanceof Map<?, ?> rawMap) {
                content = (Map<String, Object>) rawMap;
            } else {
                return McpResponseConverter.error("content 必须是 JSON 对象");
            }

            String sessionId = SessionContext.getSessionId();
            if (sessionId == null || sessionId.isBlank()) {
                return McpResponseConverter.error("无法验证会话，拒绝写入文件");
            }
            log.info("AI 写入文件: fileName={}, fileType={}, sessionId={}", fileName, fileType, sessionId);

            ChatAttachmentEntity entity = fileWriteService.writeFile(fileName, fileType, content, sessionId);

            Map<String, Object> result = new LinkedHashMap<>();
            result.put("fileId", entity.getId());
            result.put("fileName", entity.getOriginalName());
            result.put("mimeType", entity.getMimeType());
            result.put("fileSize", entity.getFileSize());
            result.put("accessCode", entity.getAccessCode());
            result.put("downloadUrl", fileAccessUrlHelper.buildAccessUrl(entity.getAccessCode()));
            result.put("message", "文件生成成功，可通过下载接口获取");
            return McpResponseConverter.success(result);

        } catch (IllegalArgumentException e) {
            return McpResponseConverter.error(e.getMessage());
        } catch (Exception e) {
            log.error("写入文件异常", e);
            return McpResponseConverter.error(e);
        }
    }
}
