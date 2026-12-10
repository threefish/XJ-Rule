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

import cn.xjbpm.rule.common.utils.JsonUtils;
import cn.xjbpm.rule.error.NotFoundException;
import cn.xjbpm.rule.properties.RuleServiceProperties;
import cn.xjbpm.rule.repository.ChatAttachmentRepository;
import cn.xjbpm.rule.repository.entity.ChatAttachmentEntity;
import cn.xjbpm.rule.security.RequireRole;
import cn.xjbpm.rule.service.AttachmentAccessCodeService;
import cn.xjbpm.rule.service.AttachmentAccessService;
import cn.xjbpm.rule.service.FileUploadService;
import cn.xjbpm.rule.service.RequestRateLimiter;
import cn.xjbpm.rule.vo.common.ResultVO;
import cn.xjbpm.rule.utils.FileMimeTypes;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.io.InputStream;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;

/**
 * 文件上传/下载 API
 *
 * @author 黄川 huchuc@vip.qq.com
 */
@Slf4j
@RequireRole(RequireRole.Role.ANY)
@RestController
@RequestMapping("/manage/ruleflow/files")
@RequiredArgsConstructor
public class FileUploadApi {

    private final FileUploadService fileUploadService;
    private final ChatAttachmentRepository attachmentRepository;
    private final AttachmentAccessService attachmentAccessService;
    private final AttachmentAccessCodeService accessCodeService;
    private final RequestRateLimiter rateLimiter;
    private final RuleServiceProperties ruleServiceProperties;

    @PostMapping("/upload")
    public ResultVO<Map<String, Object>> upload(
            @RequestParam("file") MultipartFile file,
            @RequestParam(value = "sessionId", required = false) String sessionId) {
        try {
            ChatAttachmentEntity entity = fileUploadService.upload(file, sessionId);
            Map<String, Object> result = new LinkedHashMap<>();
            result.put("id", entity.getId());
            result.put("originalName", entity.getOriginalName());
            result.put("mimeType", entity.getMimeType());
            result.put("fileSize", entity.getFileSize());
            result.put("contentText", entity.getContentText());
            result.put("dataUri", entity.getDataUri());
            result.put("accessCode", entity.getAccessCode());
            return ResultVO.success(result);
        } catch (NotFoundException e) {
            return ResultVO.fail(404, e.getMessage());
        } catch (IllegalArgumentException e) {
            return ResultVO.fail(400, e.getMessage());
        } catch (Exception e) {
            log.error("文件上传失败", e);
            return ResultVO.fail("文件上传失败: " + e.getMessage());
        }
    }

    @GetMapping("/download/{fileId}")
    public void download(@PathVariable Long fileId, HttpServletResponse response) throws IOException {
        Optional<ChatAttachmentEntity> opt = attachmentRepository.findById(fileId);
        if (opt.isEmpty()) {
            writeError(response, HttpServletResponse.SC_NOT_FOUND, "文件不存在");
            return;
        }

        ChatAttachmentEntity entity = opt.get();
        // 不依赖 SessionContext（HTTP 线程里没有会话上下文），以附件 owner 为权威校验
        if (!attachmentAccessService.canRead(entity)) {
            writeError(response, HttpServletResponse.SC_NOT_FOUND, "文件不存在");
            return;
        }

        writeFileResponse(entity, response);
        log.info("文件下载: id={}, name={}", fileId, entity.getOriginalName());
    }

    @GetMapping("/access/{accessCode}")
    public void downloadByAccessCode(@PathVariable String accessCode,
                                     HttpServletRequest request,
                                     HttpServletResponse response) throws IOException {
        if (!rateLimiter.tryAcquire("attachment-access:" + request.getRemoteAddr(),
                ruleServiceProperties.getAttachmentAccessRateLimitPerMinute(), Duration.ofMinutes(1))) {
            writeError(response, 429, "请求过于频繁，请稍后再试");
            return;
        }
        Optional<ChatAttachmentEntity> opt = attachmentRepository.findByAccessCode(accessCode);
        if (opt.isEmpty() || !accessCodeService.usable(opt.get())) {
            // 不存在、已吊销、已过期统一返回 404，不泄露差异
            writeError(response, HttpServletResponse.SC_NOT_FOUND, "文件不存在或访问码无效");
            return;
        }

        response.setHeader("Cache-Control", "no-store");
        writeFileResponse(opt.get(), response);
        log.info("文件访问码下载: id={}, name={}", opt.get().getId(), opt.get().getOriginalName());
    }

    /**
     * 主动吊销附件外链；删除附件即不可访问，这里用于“链接已外泄”时保留文件但断开公开入口
     */
    @PostMapping("/access/revoke/{fileId}")
    public ResultVO<Void> revokeAccessCode(@PathVariable Long fileId) {
        Optional<ChatAttachmentEntity> opt = attachmentRepository.findById(fileId);
        if (opt.isEmpty() || !attachmentAccessService.canRead(opt.get())) {
            return ResultVO.fail(404, "文件不存在");
        }
        ChatAttachmentEntity entity = opt.get();
        accessCodeService.revoke(entity);
        attachmentRepository.save(entity);
        log.info("吊销附件访问码: id={}", fileId);
        return ResultVO.success(null);
    }

    private void writeError(HttpServletResponse response, int status, String message) throws IOException {
        response.setStatus(status);
        response.setContentType("application/json;charset=UTF-8");
        response.getWriter().write(JsonUtils.obj2Json(ResultVO.fail(status, message)));
    }

    private void writeFileResponse(ChatAttachmentEntity entity, HttpServletResponse response) throws IOException {
        Path fullPath = attachmentAccessService.resolvePath(entity.getStoragePath());
        if (!Files.exists(fullPath)) {
            writeError(response, HttpServletResponse.SC_NOT_FOUND, "文件不存在");
            return;
        }

        String mimeType = entity.getMimeType() != null ? entity.getMimeType() : FileMimeTypes.OCTET_STREAM;
        String encodedName = URLEncoder.encode(entity.getOriginalName(), StandardCharsets.UTF_8).replace("+", "%20");

        response.setContentType(mimeType);
        response.setHeader("Content-Disposition", "attachment; filename=\"" + encodedName + "\"; filename*=UTF-8''" + encodedName);
        response.setContentLengthLong(entity.getFileSize());

        try (InputStream is = Files.newInputStream(fullPath)) {
            is.transferTo(response.getOutputStream());
        }
        response.flushBuffer();
    }
}
