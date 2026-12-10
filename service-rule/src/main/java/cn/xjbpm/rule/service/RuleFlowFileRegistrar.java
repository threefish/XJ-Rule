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
import cn.xjbpm.rule.dto.ExcuteRuleFlowResult;
import cn.xjbpm.rule.properties.RuleProperties;
import cn.xjbpm.rule.repository.ChatAttachmentRepository;
import cn.xjbpm.rule.repository.entity.ChatAttachmentEntity;
import cn.xjbpm.rule.utils.FileMimeTypes;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.poi.openxml4j.opc.OPCPackage;
import org.apache.poi.xssf.usermodel.XSSFRow;
import org.apache.poi.xssf.usermodel.XSSFSheet;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.apache.poi.xwpf.usermodel.XWPFParagraph;
import org.apache.poi.xwpf.usermodel.XWPFDocument;
import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/**
 * 规则流文件附件注册器
 * <p>
 * 将规则流执行过程中产生的文件注册到聊天附件系统，
 * 使 AI 助手和用户能够在对话中访问这些文件。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class RuleFlowFileRegistrar {

    private static final int MAX_TEXT_CONTENT_LENGTH = 50 * 1024;

    private static final Set<String> TEXT_EXTENSIONS = Set.of(
            FileTypes.TXT, FileTypes.MD, FileTypes.CSV, FileTypes.JSON, FileTypes.XML, FileTypes.YAML, FileTypes.YML,
            FileTypes.HTML, FileTypes.CSS, "sql", "sh", "bat", "properties", "conf", "log"
    );

    private final RuleProperties ruleProperties;
    private final ChatAttachmentRepository attachmentRepository;
    private final AttachmentAccessCodeService accessCodeService;
    private final AttachmentAccessService attachmentAccessService;

    /**
     * 注册规则流执行产生的文件到聊天附件系统
     *
     * @param result    规则流执行结果（包含 fileOutputs）
     * @param sessionId 当前会话 ID
     * @return 注册的附件列表
     */
    public List<ChatAttachmentEntity> register(ExcuteRuleFlowResult result, String sessionId) {
        List<ExcuteRuleFlowResult.FileOutput> fileOutputs = result.getFileOutputs();
        if (fileOutputs == null || fileOutputs.isEmpty()) {
            return List.of();
        }

        Path attachmentRoot = Paths.get(ruleProperties.getAttachmentPath());
        List<ChatAttachmentEntity> entities = new ArrayList<>();

        for (ExcuteRuleFlowResult.FileOutput fo : fileOutputs) {
            try {
                Path fullPath = Paths.get(fo.getFilePath());
                if (!Files.exists(fullPath) || !Files.isRegularFile(fullPath)) {
                    log.warn("规则流产出文件不存在: {}", fo.getFilePath());
                    continue;
                }

                String relativePath = attachmentRoot.relativize(fullPath).toString().replace('\\', '/');
                String fileName = fo.getFileName();
                String extension = getExtension(fileName);
                String mimeType = guessMimeType(extension);
                long fileSize = Files.size(fullPath);
                String contentText = extractContentText(fullPath, extension);

                ChatAttachmentEntity entity = new ChatAttachmentEntity();
                entity.setSessionId(sessionId);
                entity.setOwnerId(attachmentAccessService.ownerForSession(sessionId));
                entity.setOriginalName(fileName);
                entity.setStoragePath(relativePath);
                entity.setMimeType(mimeType);
                entity.setFileSize(fileSize);
                entity.setContentText(contentText);
                accessCodeService.assign(entity);

                entity = attachmentRepository.save(entity);
                entities.add(entity);
                log.info("注册规则流产出文件: fileId={}, name={}, nodeId={}, executionId={}",
                        entity.getId(), fileName, fo.getNodeId(), result.getId());
            } catch (Exception e) {
                log.error("注册规则流产出文件失败: {}", fo.getFilePath(), e);
            }
        }

        return entities;
    }

    private String extractContentText(Path filePath, String extension) {
        try {
            String ext = extension.toLowerCase();
            if (TEXT_EXTENSIONS.contains(ext)) {
                return readTextFile(filePath);
            }
            if (FileTypes.DOCX.equals(ext)) {
                return extractDocxContent(filePath);
            }
            if (FileTypes.XLSX.equals(ext)) {
                return extractXlsxContent(filePath);
            }
            if (FileTypes.PDF.equals(ext)) {
                return extractPdfContent(filePath);
            }
        } catch (Exception e) {
            log.warn("提取文件内容失败: {}", filePath, e);
        }
        return null;
    }

    private String readTextFile(Path path) throws Exception {
        byte[] bytes = Files.readAllBytes(path);
        int length = Math.min(bytes.length, MAX_TEXT_CONTENT_LENGTH);
        String content = new String(bytes, 0, length, StandardCharsets.UTF_8);
        if (bytes.length > MAX_TEXT_CONTENT_LENGTH) {
            content += "\n...[已截断]";
        }
        return content;
    }

    private String extractDocxContent(Path path) {
        try (OPCPackage pkg = OoxmlPackageGuard.openRead(path);
             XWPFDocument doc = new XWPFDocument(pkg)) {
            StringBuilder sb = new StringBuilder();
            for (XWPFParagraph paragraph : doc.getParagraphs()) {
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
        } catch (Exception e) {
            log.warn("提取 Word 内容失败: {}", path, e);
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
        } catch (Exception e) {
            log.warn("提取 Excel 内容失败: {}", path, e);
            return "[Excel 内容提取失败]";
        }
    }

    private String extractPdfContent(Path path) {
        try (PDDocument document = PdfParseGuard.load(path, PdfParseGuard.MAX_REGISTRAR_PAGES)) {
            String content = PdfParseGuard.extractText(document, 1, document.getNumberOfPages(),
                    MAX_TEXT_CONTENT_LENGTH);
            if (content == null || content.isBlank()) {
                return "[PDF 文件内容为空]";
            }
            if (content.length() > MAX_TEXT_CONTENT_LENGTH) {
                content = content.substring(0, MAX_TEXT_CONTENT_LENGTH) + "\n...[已截断]";
            }
            return content;
        } catch (Exception e) {
            log.warn("提取 PDF 内容失败: {}", path, e);
            return "[PDF 内容提取失败]";
        }
    }

    private String getExtension(String filename) {
        if (filename == null) return "";
        int dotIndex = filename.lastIndexOf('.');
        return dotIndex >= 0 ? filename.substring(dotIndex + 1) : "";
    }

    private String guessMimeType(String extension) {
        return switch (extension.toLowerCase()) {
            case FileTypes.TXT -> FileMimeTypes.TEXT_PLAIN;
            case FileTypes.CSV -> FileMimeTypes.TEXT_CSV;
            case FileTypes.JSON -> FileMimeTypes.JSON;
            case FileTypes.XML -> FileMimeTypes.TEXT_XML;
            case FileTypes.HTML, FileTypes.HTM -> FileMimeTypes.TEXT_HTML;
            case FileTypes.PDF -> FileMimeTypes.PDF;
            case FileTypes.DOCX -> FileMimeTypes.DOCX;
            case FileTypes.XLSX -> FileMimeTypes.XLSX;
            case FileTypes.WAV -> "audio/wav";
            case FileTypes.MP3 -> "audio/mpeg";
            case FileTypes.PNG -> FileMimeTypes.IMAGE_PNG;
            case FileTypes.JPG, FileTypes.JPEG -> FileMimeTypes.IMAGE_JPEG;
            case FileTypes.WEBP -> FileMimeTypes.IMAGE_WEBP;
            case FileTypes.GIF -> FileMimeTypes.IMAGE_GIF;
            case FileTypes.BMP -> "image/bmp";
            case FileTypes.SVG -> "image/svg+xml";
            case "tiff", "tif" -> "image/tiff";
            case "zip" -> FileMimeTypes.ZIP;
            default -> FileMimeTypes.OCTET_STREAM;
        };
    }
}
