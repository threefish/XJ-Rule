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
package cn.xjbpm.rule.api;

import cn.xjbpm.rule.constant.ConfigKeys;
import cn.xjbpm.rule.constant.FileTypes;
import cn.xjbpm.rule.security.RequireRole;
import cn.xjbpm.rule.service.knowledge.KnowledgeBaseService;
import cn.xjbpm.rule.utils.FileMimeTypes;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.core.io.FileSystemResource;
import org.springframework.core.io.Resource;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.Optional;

/**
 * 智能助手：知识库引用原文。
 * <p>
 * 对话中引用的知识库文档需要让所有登录用户查看，因此不走管理端 {@code /manage/**}；
 * 可见范围与 search_knowledge 一致，引用 chip 打开抽屉时通过带鉴权的 fetch 取流。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
@RequireRole(RequireRole.Role.ANY)
@RestController
@RequestMapping("/api/agentx/knowledge")
@RequiredArgsConstructor
@ConditionalOnProperty(prefix = ConfigKeys.KNOWLEDGE_PREFIX, name = "enabled", havingValue = "true", matchIfMissing = true)
public class AgentXKnowledgeApi {

    private final KnowledgeBaseService knowledgeBaseService;

    /**
     * 原始文档：默认内联返回供预览，download=true 时按附件下载。
     */
    @GetMapping("/documents/{documentId}/file")
    public ResponseEntity<Resource> documentFile(@PathVariable Long documentId,
                                                 @RequestParam(name = "download", defaultValue = "false") boolean download) {
        Optional<KnowledgeBaseService.SourceDocument> found = knowledgeBaseService.findSourceDocument(documentId);
        if (found.isEmpty()) {
            return ResponseEntity.notFound().build();
        }
        KnowledgeBaseService.SourceDocument document = found.get();
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(mediaType(document.fileType()));
        headers.setContentDisposition((download ? ContentDisposition.attachment() : ContentDisposition.inline())
                .filename(document.fileName(), StandardCharsets.UTF_8)
                .build());
        return ResponseEntity.ok().headers(headers).body(new FileSystemResource(document.path()));
    }

    private MediaType mediaType(String fileType) {
        String type = fileType == null ? "" : fileType.toLowerCase(Locale.ROOT);
        return switch (type) {
            case FileTypes.PDF -> MediaType.APPLICATION_PDF;
            case FileTypes.MD, "markdown" -> new MediaType("text", "markdown", StandardCharsets.UTF_8);
            case FileTypes.HTML, FileTypes.HTM -> new MediaType("text", "html", StandardCharsets.UTF_8);
            case FileTypes.DOCX -> MediaType.parseMediaType(
                    FileMimeTypes.DOCX);
            case "doc" -> MediaType.parseMediaType("application/msword");
            case FileTypes.XLSX -> MediaType.parseMediaType(
                    FileMimeTypes.XLSX);
            case "xls" -> MediaType.parseMediaType("application/vnd.ms-excel");
            default -> isPlainText(type)
                    ? new MediaType("text", "plain", StandardCharsets.UTF_8)
                    : MediaType.APPLICATION_OCTET_STREAM;
        };
    }

    private boolean isPlainText(String type) {
        return switch (type) {
            case FileTypes.TXT, FileTypes.CSV, FileTypes.JSON, FileTypes.XML, FileTypes.YAML, FileTypes.YML, "log", "sql", "properties" -> true;
            default -> false;
        };
    }
}
