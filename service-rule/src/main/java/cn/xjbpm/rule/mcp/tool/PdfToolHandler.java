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

import cn.xjbpm.rule.constant.FileTypes;
import cn.xjbpm.rule.mcp.converter.McpResponseConverter;
import cn.xjbpm.rule.properties.RuleProperties;
import cn.xjbpm.rule.repository.ChatAttachmentRepository;
import cn.xjbpm.rule.repository.entity.ChatAttachmentEntity;
import cn.xjbpm.rule.service.ChatFileAttachmentService;
import cn.xjbpm.rule.service.FileAccessUrlHelper;
import cn.xjbpm.rule.service.PdfParseGuard;
import cn.xjbpm.rule.service.SessionContext;
import cn.xjbpm.rule.service.UserContext;
import cn.xjbpm.rule.utils.FileNameUtil;
import cn.xjbpm.rule.utils.PathSafety;
import cn.xjbpm.rule.utils.FileMimeTypes;
import io.modelcontextprotocol.server.McpSyncServerExchange;
import io.modelcontextprotocol.spec.McpSchema;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.pdmodel.encryption.InvalidPasswordException;
import org.apache.pdfbox.rendering.ImageType;
import org.apache.pdfbox.rendering.PDFRenderer;
import org.springframework.stereotype.Component;

import javax.imageio.IIOImage;
import javax.imageio.ImageIO;
import javax.imageio.ImageWriteParam;
import javax.imageio.ImageWriter;
import javax.imageio.stream.ImageOutputStream;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeSet;

/**
 * PDF 工具处理器
 * <p>
 * 提供两个内置 Tool：
 * <ul>
 *     <li>{@code pdf_to_image}：把会话中的 PDF 逐页渲染为 jpg/png 并注册为图片附件，
 *     前端以图片卡片展示，AI 可继续用 vision_understand / baidu_ocr 读取页面。</li>
 *     <li>{@code pdf_read_text}：用 PDFBox 提取数字版 PDF 的文字，按页返回；扫描件提示改用转图链路。</li>
 * </ul>
 * 两者都依赖 {@link SessionContext}，仅注册给内部 Agent，不暴露给外部 MCP 客户端。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class PdfToolHandler {

    private static final int MAX_IMAGE_PAGES_PER_CALL = 10;
    private static final int MAX_TEXT_PAGES_PER_CALL = 50;
    private static final int MIN_DPI = 72;
    private static final int MAX_DPI = 300;
    private static final int DEFAULT_DPI = 150;
    /** RGB 渲染每像素 4 字节，40MP 单页就要 160MB；A4@150dpi 约 1.7MP */
    private static final long MAX_PIXELS_PER_PAGE = 12_000_000L;
    private static final long MAX_IMAGE_BYTES = 10 * 1024 * 1024;
    private static final long MAX_PDF_BYTES = 25 * 1024 * 1024;
    private static final int DEFAULT_MAX_CHARS = 20_000;
    private static final int MIN_MAX_CHARS = 1_000;
    private static final int MAX_MAX_CHARS = 50_000;
    private static final int MAX_ERROR_MESSAGE_LENGTH = 200;
    private static final float JPEG_QUALITY = 0.85f;

    private final ChatAttachmentRepository attachmentRepository;
    private final RuleProperties ruleProperties;
    private final ChatFileAttachmentService chatFileAttachmentService;
    private final FileAccessUrlHelper fileAccessUrlHelper;

    public McpSchema.CallToolResult pdfToImage(McpSyncServerExchange exchange, Map<String, Object> args) {
        long start = System.currentTimeMillis();
        try {
            PdfAttachment pdf = resolvePdf(args);
            int dpi = McpResponseConverter.getIntParam(args, "dpi", DEFAULT_DPI);
            if (dpi < MIN_DPI || dpi > MAX_DPI) {
                throw new IllegalArgumentException("dpi 需在 " + MIN_DPI + "-" + MAX_DPI + " 之间");
            }
            String format = normalizeImageFormat(McpResponseConverter.getStringParam(args, "format"));
            String pagesArg = McpResponseConverter.getStringParam(args, "pages");

            try (PDDocument document = loadPdf(pdf.path())) {
                int totalPages = document.getNumberOfPages();
                if (totalPages <= 0) {
                    throw new IllegalArgumentException("PDF 没有可渲染的页面");
                }
                PageSelection selection = selectPages(pagesArg, totalPages, MAX_IMAGE_PAGES_PER_CALL);
                PDFRenderer renderer = new PDFRenderer(document);
                String stem = safeFileStem(pdf.entity().getOriginalName());
                String mimeType = FileTypes.PNG.equals(format) ? FileMimeTypes.IMAGE_PNG : FileMimeTypes.IMAGE_JPEG;

                List<Map<String, Object>> attachments = new ArrayList<>();
                List<Map<String, Object>> errors = new ArrayList<>();
                for (int pageNo : selection.pages()) {
                    try {
                        RenderedPage rendered = renderPage(renderer, document, pageNo - 1, dpi, format);
                        if (rendered.data().length > MAX_IMAGE_BYTES) {
                            throw new IllegalStateException("图片超过 " + (MAX_IMAGE_BYTES / 1024 / 1024)
                                    + "MB，请降低 dpi 或改用 jpg");
                        }
                        String fileName = stem + "-page-" + pageNo + "." + format;
                        ChatAttachmentEntity saved = chatFileAttachmentService.saveGeneratedFile(
                                fileName, mimeType, rendered.data(), pdf.sessionId());

                        Map<String, Object> info = new LinkedHashMap<>();
                        info.put("fileId", saved.getId());
                        info.put("fileName", saved.getOriginalName());
                        info.put("mimeType", saved.getMimeType());
                        info.put("fileSize", saved.getFileSize());
                        info.put("accessCode", saved.getAccessCode());
                        info.put("downloadUrl", fileAccessUrlHelper.buildAccessUrl(saved.getAccessCode()));
                        info.put("page", pageNo);
                        info.put("width", rendered.width());
                        info.put("height", rendered.height());
                        attachments.add(info);
                    } catch (Exception e) {
                        String message = abbreviate(e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName());
                        log.warn("PDF 第 {} 页渲染失败: {}", pageNo, message);
                        errors.add(Map.of("page", pageNo, "message", message));
                    }
                }

                if (attachments.isEmpty()) {
                    String firstError = errors.isEmpty() ? "未知原因" : String.valueOf(errors.get(0).get("message"));
                    return McpResponseConverter.error("PDF 页面渲染全部失败: " + firstError);
                }

                Map<String, Object> result = new LinkedHashMap<>();
                result.put("success", true);
                result.put("fileId", pdf.entity().getId());
                result.put("fileName", pdf.entity().getOriginalName());
                result.put("totalPages", totalPages);
                result.put("pages", formatPageRange(selection.pages()));
                result.put("renderedCount", attachments.size());
                result.put("dpi", dpi);
                result.put("format", format);
                result.put("truncated", selection.truncated());
                result.put("fileIds", attachments.stream().map(a -> a.get("fileId")).toList());
                result.put("fileAttachments", attachments);
                if (!errors.isEmpty()) {
                    result.put("errors", errors);
                }
                result.put("visionHint", "已将 PDF 页面保存为当前会话图片附件。识别文字请调用 baidu_ocr 并传对应页面的 fileId；"
                        + "理解版面/图表请调用 vision_understand 并传页面 fileId。两者按次计费，非必要不调用；"
                        + "不要传 imageUrl 或 base64，服务端会直接读取本地文件。");
                if (selection.truncated()) {
                    int lastPage = selection.pages().get(selection.pages().size() - 1);
                    int nextEnd = Math.min(totalPages, lastPage + MAX_IMAGE_PAGES_PER_CALL);
                    result.put("hint", "本次渲染第 " + selection.pages().get(0) + "-" + lastPage + " 页，共 " + totalPages
                            + " 页；继续请传 pages=" + (lastPage + 1) + "-" + nextEnd + "。");
                }

                log.info("pdf_to_image 完成: fileId={}, pages={}, format={}, dpi={}, rendered={}, failed={}, elapsed={}ms",
                        pdf.entity().getId(), result.get("pages"), format, dpi, attachments.size(), errors.size(),
                        System.currentTimeMillis() - start);
                return McpResponseConverter.success(result);
            }

        } catch (IllegalArgumentException e) {
            return McpResponseConverter.error(e.getMessage());
        } catch (Exception e) {
            log.error("pdf_to_image 执行异常", e);
            return McpResponseConverter.error(e);
        }
    }

    public McpSchema.CallToolResult pdfReadText(McpSyncServerExchange exchange, Map<String, Object> args) {
        try {
            PdfAttachment pdf = resolvePdf(args);
            int maxChars = McpResponseConverter.getIntParam(args, "maxChars", DEFAULT_MAX_CHARS);
            if (maxChars < MIN_MAX_CHARS || maxChars > MAX_MAX_CHARS) {
                throw new IllegalArgumentException("maxChars 需在 " + MIN_MAX_CHARS + "-" + MAX_MAX_CHARS + " 之间");
            }
            String pagesArg = McpResponseConverter.getStringParam(args, "pages");

            try (PDDocument document = loadPdf(pdf.path())) {
                int totalPages = document.getNumberOfPages();
                if (totalPages <= 0) {
                    throw new IllegalArgumentException("PDF 没有可提取的页面");
                }
                PageSelection selection = selectPages(pagesArg, totalPages, MAX_TEXT_PAGES_PER_CALL);

                StringBuilder text = new StringBuilder();
                List<Integer> extractedPages = new ArrayList<>();
                boolean hasText = false;
                boolean charTruncated = false;
                Integer nextPage = null;
                for (int pageNo : selection.pages()) {
                    String pageText = extractPageText(document, pageNo - 1);
                    hasText |= !pageText.strip().isEmpty();
                    String block = "[第" + pageNo + "页]\n" + pageText.strip() + "\n\n";
                    if (text.length() + block.length() > maxChars) {
                        int remain = maxChars - text.length();
                        if (remain > 0) {
                            text.append(block, 0, remain);
                            extractedPages.add(pageNo);
                        }
                        charTruncated = true;
                        nextPage = pageNo;
                        break;
                    }
                    text.append(block);
                    extractedPages.add(pageNo);
                }

                boolean pageCapTruncated = selection.truncated() && nextPage == null;
                if (pageCapTruncated) {
                    nextPage = selection.pages().get(selection.pages().size() - 1) + 1;
                }
                boolean empty = !hasText;
                if (empty) {
                    text.setLength(0);
                }

                Map<String, Object> result = new LinkedHashMap<>();
                result.put("success", true);
                result.put("fileId", pdf.entity().getId());
                result.put("fileName", pdf.entity().getOriginalName());
                result.put("totalPages", totalPages);
                result.put("pages", formatPageRange(selection.pages()));
                result.put("extractedPages", extractedPages);
                result.put("charCount", text.length());
                result.put("truncated", charTruncated || pageCapTruncated);
                result.put("empty", empty);
                result.put("text", text.toString());

                if (empty) {
                    result.put("hint", "未提取到任何文字，可能是扫描版/图片型 PDF。请调用 pdf_to_image 把页面渲染为图片，"
                            + "再用 baidu_ocr 或 vision_understand 识别对应页面的 fileId。");
                } else if (charTruncated) {
                    result.put("nextPage", nextPage);
                    int nextEnd = Math.min(totalPages, nextPage + MAX_TEXT_PAGES_PER_CALL);
                    result.put("hint", "内容超过 maxChars（" + maxChars + " 字符），已截断；从第 " + nextPage
                            + " 页继续请传 pages=" + nextPage + "-" + nextEnd + "（该页可能包含部分重复内容）。");
                } else if (pageCapTruncated) {
                    result.put("nextPage", nextPage);
                    int nextEnd = Math.min(totalPages, nextPage + MAX_TEXT_PAGES_PER_CALL);
                    result.put("hint", "本次最多处理 " + MAX_TEXT_PAGES_PER_CALL + " 页，共 " + totalPages
                            + " 页；继续请传 pages=" + nextPage + "-" + nextEnd + "。");
                }

                log.info("pdf_read_text 完成: fileId={}, pages={}, chars={}, empty={}, truncated={}",
                        pdf.entity().getId(), result.get("pages"), text.length(), empty, result.get("truncated"));
                return McpResponseConverter.success(result);
            }

        } catch (IllegalArgumentException e) {
            return McpResponseConverter.error(e.getMessage());
        } catch (Exception e) {
            log.error("pdf_read_text 执行异常", e);
            return McpResponseConverter.error(e);
        }
    }

    private PdfAttachment resolvePdf(Map<String, Object> args) {
        Long fileId = McpResponseConverter.getLongParam(args, "fileId");
        if (fileId == null) {
            throw new IllegalArgumentException("缺少必填参数 fileId");
        }
        String sessionId = SessionContext.getSessionId();
        if (sessionId == null || sessionId.isBlank()) {
            throw new IllegalArgumentException("无法验证会话，PDF 工具仅支持聊天会话中的附件");
        }
        ChatAttachmentEntity entity = attachmentRepository.findById(fileId).orElseThrow(
                () -> new IllegalArgumentException("文件不存在（ID: " + fileId + "），请确认文件已正确上传"));
        if (!sessionId.equals(entity.getSessionId())) {
            throw new IllegalArgumentException("无权访问此文件，该文件不属于当前会话");
        }
        if (!UserContext.canAccessOwner(entity.getOwnerId())) {
            throw new IllegalArgumentException("无权访问此文件");
        }

        String extension = FileNameUtil.extension(entity.getOriginalName());
        boolean pdfMime = entity.getMimeType() != null
                && entity.getMimeType().toLowerCase(Locale.ROOT).startsWith(FileMimeTypes.PDF);
        if (!pdfMime && !FileTypes.PDF.equals(extension)) {
            throw new IllegalArgumentException("该文件不是 PDF（" + entity.getMimeType() + "）");
        }

        Path path = PathSafety.resolveWithin(ruleProperties.getAttachmentPath(), entity.getStoragePath());
        if (!Files.exists(path)) {
            throw new IllegalArgumentException("文件在服务器上不存在或已被删除");
        }
        try {
            if (Files.size(path) > MAX_PDF_BYTES) {
                throw new IllegalArgumentException("PDF 超过 " + (MAX_PDF_BYTES / 1024 / 1024) + "MB，暂不支持处理");
            }
        } catch (IOException e) {
            throw new IllegalArgumentException("无法读取文件: " + e.getMessage());
        }
        return new PdfAttachment(entity, path, sessionId);
    }

    static PDDocument loadPdf(Path path) {
        try {
            return PdfParseGuard.load(path, PdfParseGuard.MAX_ON_DEMAND_PAGES);
        } catch (InvalidPasswordException e) {
            throw new IllegalArgumentException("PDF 已加密，暂不支持处理");
        } catch (IllegalArgumentException e) {
            throw e;
        } catch (IOException e) {
            throw new IllegalArgumentException("PDF 文件损坏或格式不正确: " + e.getMessage());
        }
    }

    /**
     * 解析页码参数。空值 / all 表示从第 1 页起，受 maxPages 限制；
     * 显式指定时支持 {@code 1-3,5}，超上限直接报错，避免一次渲染过多页面。
     */
    static PageSelection selectPages(String pagesArg, int totalPages, int maxPages) {
        String value = pagesArg == null ? "" : pagesArg.trim();
        if (value.isEmpty() || "all".equalsIgnoreCase(value) || "全部".equals(value)) {
            int limit = Math.min(totalPages, maxPages);
            List<Integer> pages = new ArrayList<>(limit);
            for (int i = 1; i <= limit; i++) {
                pages.add(i);
            }
            return new PageSelection(pages, totalPages > maxPages);
        }

        TreeSet<Integer> selected = new TreeSet<>();
        for (String token : value.split("[,，\\s]+")) {
            if (token.isEmpty()) {
                continue;
            }
            if ("all".equalsIgnoreCase(token) || "全部".equals(token)) {
                throw new IllegalArgumentException("pages 不能与 all 混用");
            }
            int start;
            int end;
            int dash = token.indexOf('-');
            if (dash > 0) {
                start = parsePageNumber(token.substring(0, dash), token);
                end = parsePageNumber(token.substring(dash + 1), token);
            } else {
                start = parsePageNumber(token, token);
                end = start;
            }
            if (start > end) {
                throw new IllegalArgumentException("页码范围不正确: " + token + "（起始页大于结束页）");
            }
            for (int page = start; page <= end; page++) {
                if (page > totalPages) {
                    throw new IllegalArgumentException("页码超出范围: " + page + "（共 " + totalPages + " 页）");
                }
                selected.add(page);
            }
        }
        if (selected.isEmpty()) {
            throw new IllegalArgumentException("pages 未包含有效页码");
        }
        if (selected.size() > maxPages) {
            throw new IllegalArgumentException("单次最多处理 " + maxPages + " 页，本次选择了 " + selected.size()
                    + " 页，请用 pages 分段处理");
        }
        return new PageSelection(new ArrayList<>(selected), false);
    }

    private static int parsePageNumber(String raw, String token) {
        int page;
        try {
            page = Integer.parseInt(raw.trim());
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("页码格式不正确: " + token);
        }
        if (page < 1) {
            throw new IllegalArgumentException("页码必须从 1 开始: " + token);
        }
        return page;
    }

    static RenderedPage renderPage(PDFRenderer renderer, PDDocument document, int pageIndex,
                                   int dpi, String format) throws IOException {
        PDPage page = document.getPage(pageIndex);
        PDRectangle box = page.getCropBox();
        float scale = dpi / 72f;
        boolean rotated = page.getRotation() == 90 || page.getRotation() == 270;
        long width = Math.round((rotated ? box.getHeight() : box.getWidth()) * scale);
        long height = Math.round((rotated ? box.getWidth() : box.getHeight()) * scale);
        if (width <= 0 || height <= 0) {
            throw new IOException("页面尺寸无效");
        }
        if (width * height > MAX_PIXELS_PER_PAGE) {
            throw new IOException("页面像素过大（" + width + "x" + height + "），请降低 dpi");
        }

        BufferedImage image = renderer.renderImageWithDPI(pageIndex, dpi, ImageType.RGB);
        try {
            return new RenderedPage(encodeImage(image, format), image.getWidth(), image.getHeight());
        } finally {
            image.flush();
        }
    }

    static byte[] encodeImage(BufferedImage image, String format) throws IOException {
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        if (FileTypes.PNG.equals(format)) {
            ImageIO.write(image, FileTypes.PNG, output);
            return output.toByteArray();
        }

        Iterator<ImageWriter> writers = ImageIO.getImageWritersByFormatName(FileTypes.JPEG);
        if (!writers.hasNext()) {
            throw new IOException("缺少 JPEG 编码器");
        }
        ImageWriter writer = writers.next();
        try (ImageOutputStream imageOutput = ImageIO.createImageOutputStream(output)) {
            writer.setOutput(imageOutput);
            ImageWriteParam param = writer.getDefaultWriteParam();
            if (param.canWriteCompressed()) {
                param.setCompressionMode(ImageWriteParam.MODE_EXPLICIT);
                param.setCompressionQuality(JPEG_QUALITY);
            }
            writer.write(null, new IIOImage(image, null, null), param);
        } finally {
            writer.dispose();
        }
        return output.toByteArray();
    }

    static String extractPageText(PDDocument document, int pageIndex) throws IOException {
        return PdfParseGuard.extractText(document, pageIndex + 1, pageIndex + 1,
                PdfParseGuard.MAX_PAGE_TEXT_CHARS);
    }

    static String normalizeImageFormat(String raw) {
        if (raw == null || raw.isBlank()) {
            return FileTypes.JPG;
        }
        String format = raw.trim().toLowerCase(Locale.ROOT);
        if (FileTypes.JPG.equals(format) || FileTypes.JPEG.equals(format)) {
            return FileTypes.JPG;
        }
        if (FileTypes.PNG.equals(format)) {
            return FileTypes.PNG;
        }
        throw new IllegalArgumentException("format 仅支持 jpg 或 png");
    }

    static String formatPageRange(List<Integer> pages) {
        StringBuilder sb = new StringBuilder();
        int index = 0;
        while (index < pages.size()) {
            int start = pages.get(index);
            int end = start;
            while (index + 1 < pages.size() && pages.get(index + 1) == end + 1) {
                end++;
                index++;
            }
            if (sb.length() > 0) {
                sb.append(',');
            }
            sb.append(start);
            if (end > start) {
                sb.append('-').append(end);
            }
            index++;
        }
        return sb.toString();
    }

    private static String safeFileStem(String fileName) {
        String stem = FileNameUtil.baseName(FileNameUtil.sanitize(fileName));
        if (stem.isBlank()) {
            stem = "pdf";
        }
        return stem.length() > 40 ? stem.substring(0, 40) : stem;
    }

    private static String abbreviate(String message) {
        return message.length() <= MAX_ERROR_MESSAGE_LENGTH
                ? message
                : message.substring(0, MAX_ERROR_MESSAGE_LENGTH) + "...";
    }

    private record PdfAttachment(ChatAttachmentEntity entity, Path path, String sessionId) {
    }

    record PageSelection(List<Integer> pages, boolean truncated) {
    }

    record RenderedPage(byte[] data, int width, int height) {
    }
}
