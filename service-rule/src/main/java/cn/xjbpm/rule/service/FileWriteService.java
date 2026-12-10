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

import cn.xjbpm.rule.constant.FileTypes;
import cn.xjbpm.rule.properties.RuleProperties;
import cn.xjbpm.rule.repository.ChatAttachmentRepository;
import cn.xjbpm.rule.repository.entity.ChatAttachmentEntity;
import cn.xjbpm.rule.service.filewriter.FileWriterStrategy;
import cn.xjbpm.rule.service.filewriter.TextFileWriter;
import jakarta.annotation.PostConstruct;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * 文件写入服务
 * <p>
 * 根据文件类型选择对应的写入策略，生成文件并保存到磁盘，
 * 同时创建 ChatAttachmentEntity 记录，供后续下载和 AI 读取使用。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class FileWriteService {

    private final RuleProperties ruleProperties;
    private final ChatAttachmentRepository attachmentRepository;
    private final AttachmentAccessCodeService accessCodeService;
    private final AttachmentAccessService attachmentAccessService;
    private final ChatAttachmentQuotaService attachmentQuotaService;
    private final List<FileWriterStrategy> writers;

    private final Map<String, FileWriterStrategy> strategyMap = new HashMap<>();

    @PostConstruct
    public void init() {
        for (FileWriterStrategy writer : writers) {
            strategyMap.put(writer.supportedFileType(), writer);
        }
        strategyMap.put(FileTypes.CSV, strategyMap.get(TextFileWriter.FILE_TYPE));
        strategyMap.put(FileTypes.TXT, strategyMap.get(TextFileWriter.FILE_TYPE));
        strategyMap.put(FileTypes.JSON, strategyMap.get(TextFileWriter.FILE_TYPE));
        strategyMap.put(FileTypes.MD, strategyMap.get(TextFileWriter.FILE_TYPE));
        log.info("FileWriteService 初始化完成，支持的文件类型: {}", strategyMap.keySet());
    }

    /**
     * 写入文件
     *
     * @param fileName 文件名（含扩展名）
     * @param fileType 文件类型标识: csv / txt / json / xlsx / pdf / docx / pptx / html
     * @param content  结构化内容
     * @param sessionId 会话 ID
     * @return 保存后的附件实体
     */
    public ChatAttachmentEntity writeFile(String fileName, String fileType, Map<String, Object> content, String sessionId) throws IOException {
        String ft = fileType.toLowerCase();
        FileWriterStrategy strategy = strategyMap.get(ft);
        if (strategy == null) {
            throw new IllegalArgumentException("不支持的文件类型: " + fileType + FileTypes.WRITABLE_HINT);
        }

        byte[] fileBytes;
        try {
            fileBytes = strategy.write(content);
        } catch (IllegalArgumentException e) {
            throw e;
        } catch (Exception e) {
            throw new IOException("文件生成失败: " + e.getMessage(), e);
        }

        // 会话必须存在且当前用户可访问，归属取会话 owner，避免把文件写到他人会话
        String owner = attachmentAccessService.requireOwnerForSession(sessionId);
        attachmentQuotaService.assertCanAdd(sessionId, fileBytes.length);

        String mimeType = FileTypes.WRITABLE_MIME.get(ft);

        String storageKey = UUID.randomUUID().toString().replace("-", "") + "_" + sanitizeFileName(fileName);
        String dateDir = LocalDate.now().format(DateTimeFormatter.BASIC_ISO_DATE);
        Path chatDir = Paths.get(ruleProperties.getAttachmentPath(), "chat", dateDir);
        Files.createDirectories(chatDir);
        Path targetPath = chatDir.resolve(storageKey);
        // 先写临时文件，入库成功后再原子改名，避免磁盘/库两侧出现“只有一半”的状态
        Path tempPath = null;

        String relativePath = "chat/" + dateDir + "/" + storageKey;

        ChatAttachmentEntity entity = new ChatAttachmentEntity();
        entity.setSessionId(sessionId);
        entity.setOwnerId(owner);
        entity.setOriginalName(fileName);
        entity.setStoragePath(relativePath);
        entity.setMimeType(mimeType);
        entity.setFileSize((long) fileBytes.length);
        entity.setContentText(extractContentText(ft, content));
        accessCodeService.assign(entity);

        ChatAttachmentEntity saved = null;
        try {
            tempPath = Files.createTempFile(chatDir, "writing-", ".tmp");
            Files.write(tempPath, fileBytes);
            saved = attachmentRepository.save(entity);
            moveIntoPlace(tempPath, targetPath);
        } catch (Exception e) {
            if (tempPath != null) {
                deleteQuietly(tempPath);
            }
            if (saved != null) {
                deleteRowQuietly(saved.getId());
            }
            if (e instanceof IOException ioException) {
                throw ioException;
            }
            throw new IOException("文件落盘失败: " + e.getMessage(), e);
        }
        log.info("文件写入完成: id={}, name={}, type={}, size={}", saved.getId(), fileName, fileType, fileBytes.length);
        return saved;
    }

    private void moveIntoPlace(Path tempPath, Path targetPath) throws IOException {
        try {
            Files.move(tempPath, targetPath, StandardCopyOption.ATOMIC_MOVE);
        } catch (AtomicMoveNotSupportedException e) {
            Files.move(tempPath, targetPath, StandardCopyOption.REPLACE_EXISTING);
        }
    }

    private void deleteQuietly(Path path) {
        try {
            Files.deleteIfExists(path);
        } catch (IOException e) {
            log.warn("清理临时文件失败: {}", path, e);
        }
    }

    private void deleteRowQuietly(Long id) {
        try {
            attachmentRepository.deleteById(id);
        } catch (Exception e) {
            log.warn("回滚附件记录失败: id={}", id, e);
        }
    }

    private String extractContentText(String fileType, Map<String, Object> content) {
        if (FileTypes.CSV.equals(fileType) || FileTypes.TXT.equals(fileType)
                || FileTypes.JSON.equals(fileType) || FileTypes.MD.equals(fileType)) {
            Object text = content.get("text");
            if (text != null) {
                String s = text.toString();
                return s.length() > 50 * 1024 ? s.substring(0, 50 * 1024) + "\n...[已截断]" : s;
            }
        }
        if (FileTypes.PDF.equals(fileType) || FileTypes.DOCX.equals(fileType) || FileTypes.PPTX.equals(fileType)) {
            String md = (String) content.get("markdown");
            if (md != null) {
                return md.length() > 50 * 1024 ? md.substring(0, 50 * 1024) + "\n...[已截断]" : md;
            }
            String html = (String) content.get("html");
            if (html != null) {
                return html.length() > 50 * 1024 ? html.substring(0, 50 * 1024) + "\n...[已截断]" : html;
            }
        }
        if (FileTypes.HTML.equals(fileType)) {
            Object html = content.get("html");
            if (html != null) {
                String s = html.toString();
                return s.length() > 50 * 1024 ? s.substring(0, 50 * 1024) + "\n...[已截断]" : s;
            }
        }
        return null;
    }

    private String sanitizeFileName(String name) {
        return name.replaceAll("[^a-zA-Z0-9._\\-\\u4e00-\\u9fff]", "_");
    }
}
