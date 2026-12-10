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

package cn.xjbpm.rule.service.knowledge;

import cn.xjbpm.rule.common.utils.OoxmlPackageGuard;
import cn.xjbpm.rule.constant.FileTypes;
import cn.xjbpm.rule.service.PdfParseGuard;
import lombok.extern.slf4j.Slf4j;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.poi.openxml4j.opc.OPCPackage;
import org.apache.poi.xwpf.extractor.XWPFWordExtractor;
import org.apache.poi.xwpf.usermodel.XWPFDocument;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * 文档解析服务
 * <p>
 * 从各类文件中提取纯文本，供后续分块和向量化。
 * 支持: txt, md, html, htm, docx, pdf
 */
@Slf4j
@Service
public class DocumentParserService {

    /**
     * 根据文件类型解析文件内容
     *
     * @param filePath 文件路径
     * @param fileType 文件类型（扩展名，不含点）
     * @return 提取的纯文本
     */
    public String parse(String filePath, String fileType) {
        if (fileType == null) {
            fileType = "";
        }
        return switch (fileType.toLowerCase()) {
            case FileTypes.TXT, "text" -> parseText(filePath);
            case FileTypes.MD, "markdown" -> parseMarkdown(filePath);
            case FileTypes.HTML, FileTypes.HTM -> parseHtml(filePath);
            case FileTypes.DOCX -> parseDocx(filePath);
            case FileTypes.PDF -> parsePdf(filePath);
            default -> parseText(filePath);
        };
    }

    private String parseText(String filePath) {
        try {
            return Files.readString(Path.of(filePath), StandardCharsets.UTF_8);
        } catch (Exception e) {
            log.error("读取文本文件失败: {}", filePath, e);
            throw new RuntimeException("读取文本文件失败: " + e.getMessage(), e);
        }
    }

    private String parseMarkdown(String filePath) {
        // Markdown 直接作为文本读取，保留结构
        return parseText(filePath);
    }

    private String parseHtml(String filePath) {
        try {
            String html = Files.readString(Path.of(filePath), StandardCharsets.UTF_8);
            Document doc = Jsoup.parse(html);
            // 移除 script 和 style
            doc.select("script, style, head").remove();
            return doc.body() != null ? doc.body().text() : doc.text();
        } catch (Exception e) {
            log.error("解析 HTML 文件失败: {}", filePath, e);
            throw new RuntimeException("解析 HTML 文件失败: " + e.getMessage(), e);
        }
    }

    private String parseDocx(String filePath) {
        try (OPCPackage pkg = OoxmlPackageGuard.openRead(Path.of(filePath));
             XWPFDocument doc = new XWPFDocument(pkg);
             XWPFWordExtractor extractor = new XWPFWordExtractor(doc)) {
            return extractor.getText();
        } catch (Exception e) {
            log.error("解析 Word 文件失败: {}", filePath, e);
            throw new RuntimeException("解析 Word 文件失败: " + e.getMessage(), e);
        }
    }

    private String parsePdf(String filePath) {
        try (PDDocument document = PdfParseGuard.load(Path.of(filePath), PdfParseGuard.MAX_KNOWLEDGE_PAGES)) {
            return PdfParseGuard.extractText(document, 1, document.getNumberOfPages(),
                    PdfParseGuard.MAX_KNOWLEDGE_CHARS);
        } catch (Exception e) {
            log.error("解析 PDF 文件失败: {}", filePath, e);
            throw new RuntimeException("解析 PDF 文件失败: " + e.getMessage(), e);
        }
    }
}
