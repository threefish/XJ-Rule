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

import cn.xjbpm.rule.common.utils.OoxmlPackageGuard;
import cn.xjbpm.rule.constant.FileTypes;
import cn.xjbpm.rule.error.NotFoundException;
import cn.xjbpm.rule.properties.RuleProperties;
import cn.xjbpm.rule.repository.ChatAttachmentRepository;
import cn.xjbpm.rule.repository.entity.ChatAttachmentEntity;
import cn.xjbpm.rule.utils.FileMimeTypes;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;

import org.apache.poi.openxml4j.opc.OPCPackage;
import org.apache.poi.xssf.usermodel.XSSFRow;
import org.apache.poi.xssf.usermodel.XSSFSheet;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.apache.poi.xwpf.usermodel.XWPFDocument;
import org.apache.poi.xwpf.usermodel.XWPFParagraph;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * 文件上传服务
 *
 * @author 黄川 huchuc@vip.qq.com
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class FileUploadService {

    private final RuleProperties ruleProperties;
    private final ChatAttachmentRepository attachmentRepository;
    private final AttachmentAccessCodeService accessCodeService;
    private final AttachmentAccessService attachmentAccessService;
    private final ChatAttachmentQuotaService attachmentQuotaService;

    private static final long MAX_FILE_SIZE = 10 * 1024 * 1024;
    private static final int MAX_TEXT_CONTENT_LENGTH = 50 * 1024;

    private static final Set<String> TEXT_EXTENSIONS = Set.of(
            FileTypes.TXT, FileTypes.MD, FileTypes.CSV, FileTypes.JSON, FileTypes.XML, FileTypes.YAML, FileTypes.YML,
            "java", "py", FileTypes.JS, "ts", "tsx", "jsx", FileTypes.HTML, FileTypes.CSS,
            "sql", "sh", "bat", "properties", "conf", "log", "go", "rs", "c", "cpp", "h"
    );

    private static final Set<String> IMAGE_EXTENSIONS = Set.of(
            FileTypes.PNG, FileTypes.JPG, FileTypes.JPEG, "jepg", "jpe", FileTypes.GIF, FileTypes.BMP, FileTypes.WEBP, FileTypes.SVG
    );

    private static final Map<String, String> MIME_TO_EXT;

    static {
        var map = new java.util.HashMap<String, String>();
        map.put(FileMimeTypes.TEXT_PLAIN, FileTypes.TXT);
        map.put(FileMimeTypes.TEXT_MARKDOWN, FileTypes.MD);
        map.put(FileMimeTypes.TEXT_CSV, FileTypes.CSV);
        map.put(FileMimeTypes.JSON, FileTypes.JSON);
        map.put(FileMimeTypes.TEXT_XML, FileTypes.XML);
        map.put("application/xml", FileTypes.XML);
        map.put("text/yaml", FileTypes.YAML);
        map.put("application/yaml", FileTypes.YAML);
        map.put(FileMimeTypes.IMAGE_PNG, FileTypes.PNG);
        map.put(FileMimeTypes.IMAGE_JPEG, FileTypes.JPG);
        map.put(FileMimeTypes.IMAGE_GIF, FileTypes.GIF);
        map.put(FileMimeTypes.IMAGE_WEBP, FileTypes.WEBP);
        MIME_TO_EXT = Map.copyOf(map);
    }

    public ChatAttachmentEntity upload(MultipartFile file, String sessionId) throws IOException {
        String currentUser = UserContext.getUsername();
        if (currentUser == null) {
            throw new IllegalArgumentException("未登录，无法上传文件");
        }
        // 有 sessionId 且会话已存在时，必须是本人会话（管理员可上传到任意会话）；
        // 归属以 AgentX 会话 owner 为准
        if (sessionId != null && !sessionId.isBlank()) {
            attachmentAccessService.sessionOwner(sessionId).ifPresent(owner -> {
                if (!UserContext.canAccessOwner(owner)) {
                    throw NotFoundException.of("会话");
                }
            });
        } else if (!UserContext.isAdmin()) {
            throw new IllegalArgumentException("普通用户上传文件必须指定会话");
        }
        if (file.isEmpty()) {
            throw new IllegalArgumentException("上传文件不能为空");
        }
        if (file.getSize() > MAX_FILE_SIZE) {
            throw new IllegalArgumentException("文件大小不能超过 10MB");
        }
        // 会话附件配额与 AI 生成文件共用，上传同样受限
        if (sessionId != null && !sessionId.isBlank()) {
            attachmentQuotaService.assertCanAdd(sessionId, file.getSize());
        }

        String originalName = file.getOriginalFilename();
        if (originalName == null || originalName.isBlank()) {
            originalName = "unnamed";
        }

        String extension = getExtension(originalName);
        String mimeType = file.getContentType();
        if (mimeType == null || mimeType.isBlank()) {
            mimeType = guessMimeType(extension);
        }

        String storageKey = UUID.randomUUID().toString().replace("-", "") + "_" + sanitizeFileName(originalName);
        String dateDir = LocalDate.now().format(DateTimeFormatter.BASIC_ISO_DATE);
        Path chatDir = Paths.get(ruleProperties.getAttachmentPath(), "chat", dateDir);
        Files.createDirectories(chatDir);
        Path targetPath = chatDir.resolve(storageKey);

        String contentText;
        try {
            file.transferTo(targetPath.toFile());
            contentText = extractContent(file, targetPath, extension, mimeType);
        } catch (RuntimeException | IOException e) {
            // 判定为压缩炸弹的上传件不留存在磁盘上，也不进入会话附件配额
            Files.deleteIfExists(targetPath);
            throw e;
        }
        String dataUri = isImageFile(extension, mimeType) ? buildDataUri(targetPath, mimeType) : null;

        String relativePath = "chat/" + dateDir + "/" + storageKey;

        ChatAttachmentEntity entity = new ChatAttachmentEntity();
        entity.setSessionId(sessionId);
        // 归属以当前登录用户为准，作为文件访问的权威校验字段
        entity.setOwnerId(currentUser);
        entity.setOriginalName(originalName);
        entity.setStoragePath(relativePath);
        entity.setMimeType(mimeType);
        entity.setFileSize(file.getSize());
        entity.setContentText(contentText);
        entity.setDataUri(dataUri);
        accessCodeService.assign(entity);

        return attachmentRepository.save(entity);
    }

    /**
     * 消息通道测试发送的附件上传：不绑定会话、不提取正文、不生成外链访问码
     */
    public ChatAttachmentEntity uploadMessageAttachment(MultipartFile file) throws IOException {
        String currentUser = UserContext.getUsername();
        if (currentUser == null || currentUser.isBlank()) {
            throw new IllegalArgumentException("未登录，无法上传文件");
        }
        if (file.isEmpty()) {
            throw new IllegalArgumentException("上传文件不能为空");
        }
        if (file.getSize() > MAX_FILE_SIZE) {
            throw new IllegalArgumentException("文件大小不能超过 10MB");
        }

        String originalName = file.getOriginalFilename();
        if (originalName == null || originalName.isBlank()) {
            originalName = "unnamed";
        }
        String extension = getExtension(originalName);
        String mimeType = file.getContentType();
        if (mimeType == null || mimeType.isBlank()) {
            mimeType = guessMimeType(extension);
        }

        String storageKey = UUID.randomUUID().toString().replace("-", "") + "_" + sanitizeFileName(originalName);
        String dateDir = LocalDate.now().format(DateTimeFormatter.BASIC_ISO_DATE);
        Path dir = Paths.get(ruleProperties.getAttachmentPath(), "message", dateDir);
        Files.createDirectories(dir);
        file.transferTo(dir.resolve(storageKey).toFile());

        ChatAttachmentEntity entity = new ChatAttachmentEntity();
        entity.setSessionId(null);
        entity.setOwnerId(currentUser);
        entity.setOriginalName(originalName);
        entity.setStoragePath("message/" + dateDir + "/" + storageKey);
        entity.setMimeType(mimeType);
        entity.setFileSize(file.getSize());
        return attachmentRepository.save(entity);
    }

    private String extractContent(MultipartFile file, Path path, String extension, String mimeType) {
        try {
            if (isTextFile(extension, mimeType)) {
                byte[] bytes = Files.readAllBytes(path);
                int length = Math.min(bytes.length, MAX_TEXT_CONTENT_LENGTH);
                return new String(bytes, 0, length, StandardCharsets.UTF_8);
            }
            if (FileTypes.DOCX.equalsIgnoreCase(extension)) {
                return extractDocxContent(path);
            }
            if (FileTypes.XLSX.equalsIgnoreCase(extension)) {
                return extractXlsxContent(path);
            }
            if (isImageFile(extension, mimeType)) {
                return String.format("[图片文件] 名称: %s, 类型: %s, 大小: %s",
                        file.getOriginalFilename(), mimeType, formatSize(file.getSize()));
            }
            return String.format("[附件] 名称: %s, 类型: %s, 大小: %s",
                    file.getOriginalFilename(), mimeType, formatSize(file.getSize()));
        } catch (IOException e) {
            log.warn("提取文件内容失败: {}", file.getOriginalFilename(), e);
            return "[文件内容提取失败]";
        }
    }

    private String extractDocxContent(Path path) {
        try (OPCPackage pkg = OoxmlPackageGuard.openRead(path);
             XWPFDocument doc = new XWPFDocument(pkg)) {
            StringBuilder sb = new StringBuilder();
            List<XWPFParagraph> paragraphs = doc.getParagraphs();
            for (XWPFParagraph paragraph : paragraphs) {
                String text = paragraph.getText();
                if (text != null && !text.isBlank()) {
                    sb.append(text).append("\n");
                }
            }
            if (sb.isEmpty()) {
                return "[Word 文档内容为空]";
            }
            String content = sb.toString();
            if (content.length() > MAX_TEXT_CONTENT_LENGTH) {
                content = content.substring(0, MAX_TEXT_CONTENT_LENGTH) + "\n...[已截断]";
            }
            return content;
        } catch (IllegalArgumentException e) {
            // 压缩炸弹属于拒绝，不能降级成一句"提取失败"把文件留下
            throw e;
        } catch (Exception e) {
            log.warn("提取 Word 内容失败", e);
            return "[Word 内容提取失败]";
        }
    }

    private String extractXlsxContent(Path path) {
        try (OPCPackage pkg = OoxmlPackageGuard.openRead(path);
             XSSFWorkbook workbook = new XSSFWorkbook(pkg)) {
            StringBuilder sb = new StringBuilder();
            int sheetCount = workbook.getNumberOfSheets();
            for (int s = 0; s < sheetCount; s++) {
                XSSFSheet sheet = workbook.getSheetAt(s);
                sb.append("## 工作表: ").append(sheet.getSheetName()).append("\n\n");
                int lastRow = sheet.getLastRowNum();
                int maxRows = Math.min(lastRow, 200);
                for (int r = 0; r <= maxRows; r++) {
                    XSSFRow row = sheet.getRow(r);
                    if (row == null) continue;
                    int lastCell = row.getLastCellNum();
                    for (int c = 0; c < lastCell; c++) {
                        var cell = row.getCell(c);
                        if (cell != null) {
                            if (c > 0) sb.append("\t");
                            sb.append(cell.toString());
                        }
                    }
                    sb.append("\n");
                }
                if (lastRow > maxRows) {
                    sb.append("\n...[已截断，共 ").append(lastRow + 1).append(" 行]");
                }
                if (s < sheetCount - 1) sb.append("\n---\n\n");
            }
            if (sb.isEmpty()) {
                return "[Excel 文件内容为空]";
            }
            String content = sb.toString();
            if (content.length() > MAX_TEXT_CONTENT_LENGTH) {
                content = content.substring(0, MAX_TEXT_CONTENT_LENGTH) + "\n...[已截断]";
            }
            return content;
        } catch (IllegalArgumentException e) {
            throw e;
        } catch (Exception e) {
            log.warn("提取 Excel 内容失败", e);
            return "[Excel 内容提取失败]";
        }
    }

    private boolean isTextFile(String extension, String mimeType) {
        if (TEXT_EXTENSIONS.contains(extension.toLowerCase())) return true;
        return mimeType != null && mimeType.startsWith("text/");
    }

    private boolean isImageFile(String extension, String mimeType) {
        if (IMAGE_EXTENSIONS.contains(extension.toLowerCase())) return true;
        return mimeType != null && mimeType.startsWith(FileMimeTypes.IMAGE_PREFIX);
    }

    private String buildDataUri(Path path, String mimeType) {
        try {
            byte[] bytes = Files.readAllBytes(path);
            String base64 = Base64.getEncoder().encodeToString(bytes);
            return "data:" + mimeType + ";base64," + base64;
        } catch (IOException e) {
            log.warn("生成图片 data URI 失败: {}", path.getFileName(), e);
            return null;
        }
    }

    private String getExtension(String filename) {
        int dotIndex = filename.lastIndexOf('.');
        return dotIndex >= 0 ? filename.substring(dotIndex + 1) : "";
    }

    private String sanitizeFileName(String name) {
        return name.replaceAll("[^a-zA-Z0-9._\\-\\u4e00-\\u9fff]", "_");
    }

    private String guessMimeType(String extension) {
        return switch (extension.toLowerCase()) {
            case FileTypes.TXT -> FileMimeTypes.TEXT_PLAIN;
            case FileTypes.MD -> FileMimeTypes.TEXT_MARKDOWN;
            case FileTypes.CSV -> FileMimeTypes.TEXT_CSV;
            case FileTypes.JSON -> FileMimeTypes.JSON;
            case FileTypes.XML -> FileMimeTypes.TEXT_XML;
            case FileTypes.YAML, FileTypes.YML -> "text/yaml";
            case FileTypes.PNG -> FileMimeTypes.IMAGE_PNG;
            case FileTypes.JPG, FileTypes.JPEG, "jepg", "jpe" -> FileMimeTypes.IMAGE_JPEG;
            case FileTypes.GIF -> FileMimeTypes.IMAGE_GIF;
            case FileTypes.WEBP -> FileMimeTypes.IMAGE_WEBP;
            case FileTypes.PDF -> FileMimeTypes.PDF;
            case FileTypes.DOCX -> FileMimeTypes.DOCX;
            case FileTypes.XLSX -> FileMimeTypes.XLSX;
            default -> FileMimeTypes.OCTET_STREAM;
        };
    }

    private String formatSize(long bytes) {
        if (bytes < 1024) return bytes + " B";
        if (bytes < 1024 * 1024) return String.format("%.1f KB", bytes / 1024.0);
        return String.format("%.1f MB", bytes / (1024.0 * 1024));
    }
}
