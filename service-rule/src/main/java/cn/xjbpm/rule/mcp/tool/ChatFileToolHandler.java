/**
 * Copyright 2025 threefish.
 * <p>
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 * <p>
 * http://www.apache.org/licenses/LICENSE-2.0
 */
package cn.xjbpm.rule.mcp.tool;

import cn.xjbpm.rule.constant.FileTypes;
import cn.xjbpm.rule.mcp.converter.McpResponseConverter;
import cn.xjbpm.rule.properties.RuleProperties;
import cn.xjbpm.rule.repository.ChatAttachmentRepository;
import cn.xjbpm.rule.repository.entity.ChatAttachmentEntity;
import cn.xjbpm.rule.service.SessionContext;
import cn.xjbpm.rule.common.utils.OoxmlPackageGuard;
import cn.xjbpm.rule.service.UserContext;
import cn.xjbpm.rule.utils.PathSafety;
import cn.xjbpm.rule.utils.FileMimeTypes;
import io.modelcontextprotocol.server.McpSyncServerExchange;
import io.modelcontextprotocol.spec.McpSchema;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.poi.openxml4j.opc.OPCPackage;
import org.apache.poi.xssf.usermodel.XSSFRow;
import org.apache.poi.xssf.usermodel.XSSFSheet;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.apache.poi.xslf.usermodel.XMLSlideShow;
import org.apache.poi.xslf.usermodel.XSLFShape;
import org.apache.poi.xslf.usermodel.XSLFSlide;
import org.apache.poi.xslf.usermodel.XSLFTextShape;
import org.apache.poi.xwpf.usermodel.XWPFDocument;
import org.apache.poi.xwpf.usermodel.XWPFParagraph;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.*;
/**
 * 聊天文件读取工具处理器
 * <p>
 * 仅允许读取通过聊天系统上传的文件，通过数据库记录验证文件合法性，
 * 防止越权读取系统敏感文件。
 */
@Slf4j
@RequiredArgsConstructor
public class ChatFileToolHandler {

    private static final int MAX_CONTENT_LENGTH = 100 * 1024;

    private static final Set<String> TEXT_EXTENSIONS = Set.of(
            FileTypes.TXT, FileTypes.MD, FileTypes.CSV, FileTypes.JSON, FileTypes.XML, FileTypes.YAML, FileTypes.YML,
            "java", "py", FileTypes.JS, "ts", "tsx", "jsx", FileTypes.HTML, FileTypes.CSS,
            "sql", "sh", "bat", "properties", "conf", "log", "go", "rs", "c", "cpp", "h"
    );

    private final ChatAttachmentRepository attachmentRepository;
    private final RuleProperties ruleProperties;

    /**
     * 读取已上传文件的内容
     * <p>
     * 安全机制：通过文件 ID 从数据库查询记录，仅读取已注册的上传文件，
     * 路径由系统解析，不接受客户端传入的路径参数。
     * 同时校验文件是否属于当前会话，防止跨会话越权读取。
     */
    public McpSchema.CallToolResult readUploadedFile(McpSyncServerExchange exchange, Map<String, Object> args) {
        try {
            Long fileId = McpResponseConverter.getLongParam(args, "fileId");
            if (fileId == null) {
                return McpResponseConverter.error("缺少必填参数 fileId");
            }

            String currentSessionId = SessionContext.getSessionId();
            if (currentSessionId == null || currentSessionId.isBlank()) {
                return McpResponseConverter.error("无法验证会话，拒绝访问文件");
            }

            Optional<ChatAttachmentEntity> opt = attachmentRepository.findById(fileId);
            if (opt.isEmpty()) {
                return McpResponseConverter.error("文件不存在（ID: " + fileId + "），请确认文件已正确上传");
            }

            ChatAttachmentEntity entity = opt.get();
            if (!currentSessionId.equals(entity.getSessionId())) {
                return McpResponseConverter.error("无权访问此文件，该文件不属于当前会话");
            }
            if (!UserContext.canAccessOwner(entity.getOwnerId())) {
                return McpResponseConverter.error("无权访问此文件");
            }

            Path fullPath = PathSafety.resolveWithin(ruleProperties.getAttachmentPath(), entity.getStoragePath());

            if (!Files.exists(fullPath)) {
                return McpResponseConverter.error("文件在服务器上不存在或已被删除");
            }

            String extension = getExtension(entity.getOriginalName());
            log.info("AI 读取上传文件: id={}, name={}, ext={}, size={}", fileId, entity.getOriginalName(), extension, entity.getFileSize());

            boolean isImage = entity.getMimeType() != null && entity.getMimeType().startsWith(FileMimeTypes.IMAGE_PREFIX);

            Map<String, Object> result = new LinkedHashMap<>();
            result.put("fileId", entity.getId());
            result.put("fileName", entity.getOriginalName());
            result.put("mimeType", entity.getMimeType());
            result.put("fileSize", entity.getFileSize());

            if (isImage) {
                // 图片不返回 base64：体积大会撑爆上下文并被模型输出长度截断，导致后续 vision_understand 参数解析失败。
                // 引导 AI 确有需要时用 fileId 调用 vision_understand，由服务端读取图片字节；该接口按次计费，故不主动催调。
                result.put("content", "[这是图片文件，不返回二进制内容] 如确需图片中的视觉信息，调用 vision_understand 并传入 fileId="
                        + entity.getId() + "（按次计费，非必要不调用），不要把图片数据作为参数传递。");
                result.put("hint", "确需分析图片时用 vision_understand(fileId=" + entity.getId() + ")，无需读取 base64");
                return McpResponseConverter.success(result);
            }

            String content = readFileContent(fullPath, extension, entity.getMimeType());
            result.put("content", content);
            return McpResponseConverter.success(result);

        } catch (Exception e) {
            log.error("读取上传文件异常", e);
            return McpResponseConverter.error(e);
        }
    }

    /**
     * 列出当前会话的已上传文件
     * <p>
     * 返回文件 ID、名称、类型和大小，供 AI 了解可用的文件。
     * 仅列出属于当前会话的文件，实现会话级数据隔离。
     */
    public McpSchema.CallToolResult listUploadedFiles(McpSyncServerExchange exchange, Map<String, Object> args) {
        try {
            Long fileId = McpResponseConverter.getLongParam(args, "fileId");
            String currentSessionId = SessionContext.getSessionId();

            if (currentSessionId == null || currentSessionId.isBlank()) {
                return McpResponseConverter.error("无法验证会话，拒绝列出文件");
            }

            if (fileId != null) {
                Optional<ChatAttachmentEntity> opt = attachmentRepository.findById(fileId);
                if (opt.isEmpty()) {
                    return McpResponseConverter.error("文件不存在（ID: " + fileId + "）");
                }
                ChatAttachmentEntity entity = opt.get();
                if (!currentSessionId.equals(entity.getSessionId())) {
                    return McpResponseConverter.error("无权访问此文件，该文件不属于当前会话");
                }
                if (!UserContext.canAccessOwner(entity.getOwnerId())) {
                    return McpResponseConverter.error("无权访问此文件");
                }
                Map<String, Object> info = new LinkedHashMap<>();
                info.put("fileId", entity.getId());
                info.put("fileName", entity.getOriginalName());
                info.put("mimeType", entity.getMimeType());
                info.put("fileSize", entity.getFileSize());
                info.put("createTime", entity.getCreateTime() != null ? entity.getCreateTime().toString() : "");
                return McpResponseConverter.success(info);
            }

            List<ChatAttachmentEntity> files = attachmentRepository.findBySessionIdOrderByCreateTimeDesc(currentSessionId)
                    .stream()
                    .filter(e -> UserContext.canAccessOwner(e.getOwnerId()))
                    .toList();
            log.info("列出当前会话文件: sessionId={}, 数量={}", currentSessionId, files.size());

            List<Map<String, Object>> result = files.stream().map(e -> {
                Map<String, Object> info = new LinkedHashMap<>();
                info.put("fileId", e.getId());
                info.put("fileName", e.getOriginalName());
                info.put("mimeType", e.getMimeType());
                info.put("fileSize", e.getFileSize());
                info.put("createTime", e.getCreateTime() != null ? e.getCreateTime().toString() : "");
                return info;
            }).toList();

            return McpResponseConverter.success(result);

        } catch (Exception e) {
            log.error("列出上传文件异常", e);
            return McpResponseConverter.error(e);
        }
    }

    private String readFileContent(Path fullPath, String extension, String mimeType) throws Exception {
        String ext = extension.toLowerCase();

        if (FileTypes.DOCX.equals(ext)) {
            return readDocx(fullPath);
        }
        if (FileTypes.XLSX.equals(ext)) {
            return readXlsx(fullPath);
        }
        if (FileTypes.PPTX.equals(ext)) {
            return readPptx(fullPath);
        }
        if (TEXT_EXTENSIONS.contains(ext) || (mimeType != null && mimeType.startsWith("text/"))) {
            return readTextFile(fullPath);
        }
        if (FileTypes.JSON.equals(ext)) {
            return readTextFile(fullPath);
        }
        if (mimeType != null && mimeType.startsWith(FileMimeTypes.IMAGE_PREFIX)) {
            return readImageAsDataUri(fullPath, mimeType);
        }
        if (FileTypes.PDF.equals(ext) || (mimeType != null && mimeType.toLowerCase().startsWith(FileMimeTypes.PDF))) {
            return "[PDF 文件不通过此工具读取] 数字版 PDF 请调用 pdf_read_text(fileId=...) 提取文字；"
                    + "扫描版 PDF 请先调用 pdf_to_image 把页面渲染为图片，再用 baidu_ocr 或 vision_understand 识别页面 fileId。";
        }

        return String.format("[不支持读取的文件类型] 类型: %s, 请使用文本文件、CSV、Word(.docx)、Excel(.xlsx) 或图片格式", mimeType);
    }

    private String readTextFile(Path path) throws Exception {
        byte[] bytes = Files.readAllBytes(path);
        int length = Math.min(bytes.length, MAX_CONTENT_LENGTH);
        String content = new String(bytes, 0, length, StandardCharsets.UTF_8);
        if (bytes.length > MAX_CONTENT_LENGTH) {
            content += "\n\n... [文件内容已截断，总大小: " + formatSize(bytes.length) + "]";
        }
        return content;
    }

    private String readImageAsDataUri(Path path, String mimeType) throws Exception {
        byte[] bytes = Files.readAllBytes(path);
        String base64 = Base64.getEncoder().encodeToString(bytes);
        return "data:" + mimeType + ";base64," + base64;
    }

    private String readDocx(Path path) throws Exception {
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
            if (content.length() > MAX_CONTENT_LENGTH) {
                content = content.substring(0, MAX_CONTENT_LENGTH) + "\n\n... [文档内容已截断，总长度: " + content.length() + " 字符]";
            }
            return content;
        }
    }

    private String readXlsx(Path path) throws Exception {
        try (OPCPackage pkg = OoxmlPackageGuard.openRead(path);
             XSSFWorkbook workbook = new XSSFWorkbook(pkg)) {

            StringBuilder sb = new StringBuilder();
            int sheetCount = workbook.getNumberOfSheets();

            for (int s = 0; s < sheetCount; s++) {
                XSSFSheet sheet = workbook.getSheetAt(s);
                sb.append("## 工作表: ").append(sheet.getSheetName()).append("\n\n");

                int lastRow = sheet.getLastRowNum();
                int maxRows = Math.min(lastRow, 500);

                for (int r = 0; r <= maxRows; r++) {
                    XSSFRow row = sheet.getRow(r);
                    if (row == null) {
                        continue;
                    }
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
                    sb.append("\n... [工作表已截断，共 ").append(lastRow + 1).append(" 行，已读取 ").append(maxRows + 1).append(" 行]");
                }
                if (s < sheetCount - 1) {
                    sb.append("\n---\n\n");
                }
            }

            if (sb.isEmpty()) {
                return "[Excel 文件内容为空]";
            }

            String content = sb.toString();
            if (content.length() > MAX_CONTENT_LENGTH) {
                content = content.substring(0, MAX_CONTENT_LENGTH) + "\n\n... [表格内容已截断，总长度: " + content.length() + " 字符]";
            }
            return content;
        }
    }

    private String readPptx(Path path) throws Exception {
        try (OPCPackage pkg = OoxmlPackageGuard.openRead(path);
             XMLSlideShow pptx = new XMLSlideShow(pkg)) {

            StringBuilder sb = new StringBuilder();
            List<XSLFSlide> slides = pptx.getSlides();

            for (int i = 0; i < slides.size(); i++) {
                XSLFSlide slide = slides.get(i);
                sb.append("## 幻灯片 ").append(i + 1).append("\n\n");

                for (XSLFShape shape : slide.getShapes()) {
                    if (shape instanceof XSLFTextShape textShape) {
                        String text = textShape.getText();
                        if (text != null && !text.isBlank()) {
                            sb.append(text.trim()).append("\n");
                        }
                    }
                }
                sb.append("\n");
            }

            if (sb.toString().isBlank()) {
                return "[PPT 文件内容为空]";
            }

            String content = sb.toString();
            if (content.length() > MAX_CONTENT_LENGTH) {
                content = content.substring(0, MAX_CONTENT_LENGTH) + "\n\n... [PPT 内容已截断，总长度: " + content.length() + " 字符]";
            }
            return content;
        }
    }

    private String getExtension(String filename) {
        if (filename == null) return "";
        int dotIndex = filename.lastIndexOf('.');
        return dotIndex >= 0 ? filename.substring(dotIndex + 1) : "";
    }

    private String formatSize(long bytes) {
        if (bytes < 1024) return bytes + " B";
        if (bytes < 1024 * 1024) return String.format("%.1f KB", bytes / 1024.0);
        return String.format("%.1f MB", bytes / (1024.0 * 1024));
    }
}
