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

package cn.xjbpm.rule.service.filewriter;

import cn.xjbpm.rule.constant.FileTypes;
import org.apache.poi.xwpf.usermodel.*;
import org.commonmark.Extension;
import org.commonmark.ext.gfm.tables.TablesExtension;
import org.commonmark.node.Node;
import org.commonmark.parser.Parser;
import org.commonmark.renderer.html.HtmlRenderer;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;
import org.jsoup.select.Elements;
import org.openxmlformats.schemas.wordprocessingml.x2006.main.CTTblWidth;
import org.openxmlformats.schemas.wordprocessingml.x2006.main.STTblWidth;
import org.springframework.stereotype.Component;

import java.io.ByteArrayOutputStream;
import java.math.BigInteger;
import java.util.List;
import java.util.Map;

/**
 * Word (.docx) 文件写入器
 * <p>
 * 接受 markdown 或 html 内容，解析后通过 Apache POI XWPF 生成 Word 文档。
 * content 结构：
 * <pre>
 * { "markdown": "# 标题\n正文..." }
 * 或
 * { "html": "<h1>标题</h1><p>正文...</p>" }
 * </pre>
 */
@Component
public class DocxFileWriter implements FileWriterStrategy {

    private static final List<Extension> MD_EXTENSIONS = List.of(TablesExtension.create());

    @Override
    public byte[] write(Map<String, Object> content) throws Exception {
        String htmlContent = resolveHtml(content);
        Document doc = Jsoup.parse(htmlContent);

        try (XWPFDocument workbook = new XWPFDocument();
             ByteArrayOutputStream bos = new ByteArrayOutputStream()) {

            Element body = doc.body();
            if (body != null) {
                for (Element child : body.children()) {
                    processElement(workbook, child);
                }
            }

            workbook.write(bos);
            return bos.toByteArray();
        }
    }

    private void processElement(XWPFDocument document, Element element) {
        String tag = element.tagName().toLowerCase();

        switch (tag) {
            case "h1" -> addParagraph(document, element.text(), ParagraphAlignment.LEFT, "Heading1");
            case "h2" -> addParagraph(document, element.text(), ParagraphAlignment.LEFT, "Heading2");
            case "h3" -> addParagraph(document, element.text(), ParagraphAlignment.LEFT, "Heading3");
            case "h4", "h5", "h6" -> addParagraph(document, element.text(), ParagraphAlignment.LEFT, "Heading4");
            case "p" -> addRichParagraph(document, element);
            case "table" -> addTable(document, element);
            case "ul" -> addList(document, element, false);
            case "ol" -> addList(document, element, true);
            case "blockquote" -> addBlockquote(document, element);
            case "pre" -> addCodeBlock(document, element);
            case "hr" -> addHorizontalRule(document);
            default -> {
                if (element.children().isEmpty() && !element.text().isBlank()) {
                    addRichParagraph(document, element);
                } else {
                    for (Element child : element.children()) {
                        processElement(document, child);
                    }
                }
            }
        }
    }

    private void addParagraph(XWPFDocument document, String text, ParagraphAlignment alignment, String style) {
        XWPFParagraph paragraph = document.createParagraph();
        paragraph.setAlignment(alignment);
        if (style != null) {
            paragraph.setStyle(style);
        }
        XWPFRun run = paragraph.createRun();
        run.setText(text);
    }

    private void addRichParagraph(XWPFDocument document, Element element) {
        XWPFParagraph paragraph = document.createParagraph();
        paragraph.setSpacingAfter(120);
        processInlineContent(paragraph, element);
    }

    private void processInlineContent(XWPFParagraph paragraph, Element element) {
        for (org.jsoup.nodes.Node node : element.childNodes()) {
            if (node instanceof org.jsoup.nodes.TextNode textNode) {
                String text = textNode.getWholeText();
                if (!text.isEmpty()) {
                    XWPFRun run = paragraph.createRun();
                    run.setText(text);
                }
            } else if (node instanceof Element el) {
                addInlineRun(paragraph, el);
            }
        }
    }

    private void addInlineRun(XWPFParagraph paragraph, Element el) {
        String tag = el.tagName().toLowerCase();
        switch (tag) {
            case "strong", "b" -> {
                XWPFRun run = paragraph.createRun();
                run.setBold(true);
                run.setText(el.text());
            }
            case "em", "i" -> {
                XWPFRun run = paragraph.createRun();
                run.setItalic(true);
                run.setText(el.text());
            }
            case "code" -> {
                XWPFRun run = paragraph.createRun();
                run.setFontFamily("Consolas");
                run.setFontSize(10);
                run.setText(el.text());
            }
            case "br" -> paragraph.createRun().addBreak();
            case "a" -> {
                XWPFRun run = paragraph.createRun();
                run.setColor("0563C1");
                run.setUnderline(UnderlinePatterns.SINGLE);
                run.setText(el.text());
            }
            case "img" -> {
                // skip images for now
            }
            default -> {
                if (!el.children().isEmpty()) {
                    for (Element child : el.children()) {
                        addInlineRun(paragraph, child);
                    }
                } else {
                    XWPFRun run = paragraph.createRun();
                    run.setText(el.text());
                }
            }
        }
    }

    private void addTable(XWPFDocument document, Element tableElement) {
        Elements rows = tableElement.select("tr");
        if (rows.isEmpty()) return;

        int maxCols = 0;
        for (Element row : rows) {
            int cols = row.select("th, td").size();
            maxCols = Math.max(maxCols, cols);
        }
        if (maxCols == 0) return;

        XWPFTable table = document.createTable(rows.size(), maxCols);
        table.setWidth("100%");

        CTTblWidth tblWidth = table.getCTTbl().addNewTblPr().addNewTblW();
        tblWidth.setType(STTblWidth.PCT);
        tblWidth.setW(BigInteger.valueOf(5000));

        for (int r = 0; r < rows.size(); r++) {
            Elements cells = rows.get(r).select("th, td");
            XWPFTableRow tableRow = table.getRow(r);
            boolean isHeader = rows.get(r).select("th").size() > 0;

            for (int c = 0; c < cells.size() && c < maxCols; c++) {
                XWPFTableCell cell = tableRow.getCell(c);
                cell.removeParagraph(0);
                XWPFParagraph paragraph = cell.addParagraph();
                paragraph.setSpacingAfter(0);
                XWPFRun run = paragraph.createRun();
                run.setText(cells.get(c).text());

                if (isHeader) {
                    run.setBold(true);
                    cell.setColor("D9E2F3");
                }
            }
        }

        document.createParagraph().setSpacingAfter(60);
    }

    private void addList(XWPFDocument document, Element listElement, boolean ordered) {
        Elements items = listElement.children();
        int index = 1;
        for (Element item : items) {
            if (!"li".equalsIgnoreCase(item.tagName())) continue;
            XWPFParagraph paragraph = document.createParagraph();
            paragraph.setIndentationLeft(480);
            paragraph.setSpacingAfter(40);

            String prefix = ordered ? (index + ". ") : "  \u2022  ";
            XWPFRun prefixRun = paragraph.createRun();
            prefixRun.setText(prefix);

            processInlineContent(paragraph, item);
            index++;
        }
    }

    private void addBlockquote(XWPFDocument document, Element element) {
        XWPFParagraph paragraph = document.createParagraph();
        paragraph.setIndentationLeft(480);
        paragraph.setBorderLeft(Borders.SINGLE);
        XWPFRun run = paragraph.createRun();
        run.setColor("555555");
        run.setItalic(true);
        run.setText(element.text());
    }

    private void addCodeBlock(XWPFDocument document, Element preElement) {
        Element codeElement = preElement.selectFirst("code");
        String code = codeElement != null ? codeElement.text() : preElement.text();

        for (String line : code.split("\n")) {
            XWPFParagraph paragraph = document.createParagraph();
            paragraph.setSpacingAfter(0);
            XWPFRun run = paragraph.createRun();
            run.setFontFamily("Consolas");
            run.setFontSize(10);
            run.setText(line.isEmpty() ? " " : line);
        }
    }

    private void addHorizontalRule(XWPFDocument document) {
        XWPFParagraph paragraph = document.createParagraph();
        paragraph.setBorderBottom(Borders.SINGLE);
        paragraph.setSpacingAfter(120);
    }

    private String resolveHtml(Map<String, Object> content) {
        String html = (String) content.get("html");
        if (html != null && !html.isBlank()) {
            return html;
        }

        String markdown = (String) content.get("markdown");
        if (markdown != null && !markdown.isBlank()) {
            Parser parser = Parser.builder().extensions(MD_EXTENSIONS).build();
            HtmlRenderer renderer = HtmlRenderer.builder().extensions(MD_EXTENSIONS).build();
            Node document = parser.parse(markdown);
            return renderer.render(document);
        }

        throw new IllegalArgumentException("Word 文件必须提供 markdown 或 html 字段");
    }

    @Override
    public String supportedFileType() {
        return FileTypes.DOCX;
    }
}
