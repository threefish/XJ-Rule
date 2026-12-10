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

import cn.xjbpm.rule.common.utils.LogMaskUtils;
import cn.xjbpm.rule.chat.client.OpenAiCompatibleClient;
import cn.xjbpm.rule.chat.client.OpenAiCompatibleClient.ChatCompletionResult;
import cn.xjbpm.rule.chat.dto.OpenAiChatRequest;
import cn.xjbpm.rule.mcp.converter.McpResponseConverter;
import cn.xjbpm.rule.properties.LlmProperties;
import cn.xjbpm.rule.properties.RuleProperties;
import cn.xjbpm.rule.repository.AiProviderModelRepository;
import cn.xjbpm.rule.repository.ChatAttachmentRepository;
import cn.xjbpm.rule.repository.entity.AiProviderEntity;
import cn.xjbpm.rule.repository.entity.AiProviderModelEntity;
import cn.xjbpm.rule.repository.entity.ChatAttachmentEntity;
import cn.xjbpm.rule.service.AiProviderService;
import cn.xjbpm.rule.service.SessionContext;
import cn.xjbpm.rule.service.UserContext;
import cn.xjbpm.rule.service.llm.LlmBillingContext;
import cn.xjbpm.rule.service.llm.LlmBillingSubject;
import cn.xjbpm.rule.service.llm.LlmQuotaService;
import cn.xjbpm.rule.service.llm.LlmUsageRecorder;
import cn.xjbpm.rule.service.llm.LlmUsageSource;
import cn.xjbpm.rule.utils.PathSafety;
import cn.xjbpm.rule.utils.FileMimeTypes;
import io.modelcontextprotocol.server.McpSyncServerExchange;
import io.modelcontextprotocol.spec.McpSchema;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Model-as-Tool 处理器
 * <p>
 * 将已注册的 AI 模型作为工具暴露给 Agent，
 * 使主模型能够调用其他模型的特殊能力（如图片理解）。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class ModelAsToolHandler {

    private final OpenAiCompatibleClient aiClient;
    private final AiProviderModelRepository aiProviderModelRepository;
    private final AiProviderService aiProviderService;
    private final ChatAttachmentRepository attachmentRepository;
    private final RuleProperties ruleProperties;
    private final LlmProperties llmProperties;
    private final LlmUsageRecorder usageRecorder;
    private final LlmQuotaService quotaService;

    /**
     * 图片理解工具 - 路由到支持 vision 的模型
     * <p>
     * 图片输入优先级：fileId（服务端读取，推荐）> imageUrl > imageData。
     * fileId 方式避免把大 base64 塞进工具参数——那会被模型输出长度截断导致 JSON 解析失败。
     */
    public McpSchema.CallToolResult visionUnderstand(McpSyncServerExchange exchange, Map<String, Object> args) {
        try {
            Long fileId = McpResponseConverter.getLongParam(args, "fileId");
            String imageUrl = McpResponseConverter.getStringParam(args, "imageUrl");
            String imageData = McpResponseConverter.getStringParam(args, "imageData");

            // fileId 优先：从会话附件服务端解析出 data URI
            if (fileId != null) {
                String resolved = resolveImageDataUri(fileId);
                if (resolved == null) {
                    return McpResponseConverter.error("无法读取 fileId=" + fileId
                            + " 对应的图片：文件不存在、非图片类型或不属于当前会话。请改用 imageUrl，或确认 fileId 正确。");
                }
                imageData = resolved;
            }

            if ((imageUrl == null || imageUrl.isBlank()) && (imageData == null || imageData.isBlank())) {
                return McpResponseConverter.error("缺少图片参数：需要提供 fileId（会话附件ID，推荐）、imageUrl（图片URL）或 imageData（base64/data URI）之一");
            }

            String question = McpResponseConverter.getStringParam(args, "question");
            if (question == null || question.isBlank()) {
                question = "请描述这张图片的内容";
            }

            log.info("vision_understand: fileId={}, imageUrl={}, imageData长度={}, question={}",
                    fileId, LogMaskUtils.maskUrl(imageUrl), imageData != null ? imageData.length() : 0, question == null ? 0 : question.length());

            AiProviderModelEntity visionModel = findVisionCapableModel();
            if (visionModel == null) {
                return McpResponseConverter.error("系统中没有可用的图片理解模型，请先在模型管理中启用一个支持图片理解的模型");
            }

            AiProviderEntity provider = aiProviderService.listEnabled().stream()
                    .filter(p -> p.getId().equals(visionModel.getProviderId()))
                    .findFirst()
                    .orElse(null);
            if (provider == null) {
                return McpResponseConverter.error("图片理解模型对应的提供方不可用");
            }

            log.info("vision_understand 路由到模型: provider={}, model={}", provider.getName(), visionModel.getModelId());

            LlmBillingSubject billingSubject = LlmBillingContext.current();
            if (billingSubject != null && quotaService.checkBudget(billingSubject.userId()) != null) {
                return McpResponseConverter.error(LlmQuotaService.QUOTA_EXCEEDED_MESSAGE);
            }

            List<OpenAiChatRequest.ChatMessage> messages = new ArrayList<>();
            OpenAiChatRequest.ChatMessage userMsg = new OpenAiChatRequest.ChatMessage();
            userMsg.setRole("user");

            List<OpenAiChatRequest.ContentPart> parts = new ArrayList<>();
            parts.add(OpenAiChatRequest.ContentPart.text(question));

            if (imageData != null && !imageData.isBlank()) {
                String imageUri = imageData.startsWith("data:") ? imageData : "data:image/jpeg;base64," + imageData;
                parts.add(OpenAiChatRequest.ContentPart.imageUrl(imageUri));
            } else {
                parts.add(OpenAiChatRequest.ContentPart.imageUrl(imageUrl));
            }

            userMsg.setContent(parts);
            messages.add(userMsg);

            ChatCompletionResult visionResult = aiClient.chatCompletionWithUsage(
                    provider.getBaseUrl(),
                    provider.getApiKey(),
                    visionModel.getModelId(),
                    messages,
                    llmProperties.getVisionMaxTokens(),
                    llmProperties.getInternalRequestTimeoutSeconds()
            );
            // 图片 token 无法本地准确估算：上游未返回 usage 时只记完成量
            usageRecorder.recordInternal(billingSubject, LlmUsageSource.VISION_TOOL,
                    provider.getId(), provider.getName(), visionModel.getModelId(), visionResult, 0);
            if (visionResult.error()) {
                return McpResponseConverter.error(visionResult.content());
            }
            String result = visionResult.content();
            if (visionResult.truncated()) {
                result = result + "\n\n[图片分析结果因输出长度限制被截断（finish_reason=length）]";
            }

            Map<String, Object> response = Map.of(
                    "model", provider.getName() + " / " + resolveDisplayAlias(visionModel),
                    "result", result
            );
            return McpResponseConverter.success(response);

        } catch (Exception e) {
            log.error("vision_understand 执行异常", e);
            return McpResponseConverter.error(e);
        }
    }

    /**
     * 通过 fileId 从当前会话附件读取图片并转为 data URI。
     * 校验文件归属会话，防止越权读取。返回 null 表示不可用。
     */
    private String resolveImageDataUri(Long fileId) {
        try {
            String currentSessionId = SessionContext.getSessionId();
            if (currentSessionId == null || currentSessionId.isBlank()) {
                log.warn("vision_understand: 无法验证会话，拒绝读取 fileId={}", fileId);
                return null;
            }
            Optional<ChatAttachmentEntity> opt = attachmentRepository.findById(fileId);
            if (opt.isEmpty()) {
                return null;
            }
            ChatAttachmentEntity entity = opt.get();
            if (!currentSessionId.equals(entity.getSessionId())
                    || !UserContext.canAccessOwner(entity.getOwnerId())) {
                log.warn("vision_understand: 文件不属于当前会话或当前用户, fileId={}", fileId);
                return null;
            }
            String mimeType = entity.getMimeType();
            if (mimeType == null || !mimeType.startsWith(FileMimeTypes.IMAGE_PREFIX)) {
                log.warn("vision_understand: fileId={} 非图片类型, mimeType={}", fileId, mimeType);
                return null;
            }
            Path fullPath = PathSafety.resolveWithin(ruleProperties.getAttachmentPath(), entity.getStoragePath());
            if (!Files.exists(fullPath)) {
                return null;
            }
            byte[] bytes = Files.readAllBytes(fullPath);
            String base64 = Base64.getEncoder().encodeToString(bytes);
            log.info("vision_understand: 已从 fileId={} 读取图片, name={}, size={}", fileId, entity.getOriginalName(), bytes.length);
            return "data:" + mimeType + ";base64," + base64;
        } catch (Exception e) {
            log.error("vision_understand: 读取 fileId=" + fileId + " 图片失败", e);
            return null;
        }
    }

    private AiProviderModelEntity findVisionCapableModel() {
        List<AiProviderModelEntity> visionModels = aiProviderModelRepository.findBySupportsVisionTrueAndEnabledTrue();
        if (visionModels.isEmpty()) {
            return null;
        }
        return visionModels.get(0);
    }

    private String resolveDisplayAlias(AiProviderModelEntity model) {
        String alias = model.getAlias();
        if (alias != null && !alias.isBlank()) {
            return alias;
        }
        return model.getModelId();
    }
}
