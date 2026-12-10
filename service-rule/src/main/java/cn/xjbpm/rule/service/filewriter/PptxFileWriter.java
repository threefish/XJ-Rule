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
import lombok.extern.slf4j.Slf4j;
import org.apache.poi.sl.usermodel.TextParagraph;
import org.apache.poi.xslf.usermodel.*;
import org.commonmark.Extension;
import org.commonmark.ext.gfm.tables.TablesExtension;
import org.commonmark.node.*;
import org.commonmark.parser.Parser;
import org.springframework.stereotype.Component;

import java.awt.*;
import java.awt.geom.Rectangle2D;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.util.List;
import java.util.Map;

/**
 * PPT (.pptx) 文件写入器
 * <p>
 * 推荐使用 slides 数组格式（结构化幻灯片），也支持 markdown 自动分页。
 * <pre>
 * { "slides": [
 *     {"title": "封面标题", "subtitle": "副标题"},
 *     {"title": "章节标题", "bullets": ["要点1", "要点2"]},
 *     {"title": "内容标题", "content": "段落文字..."},
 *     {"title": "表格标题", "headers": ["列1","列2"], "rows": [["值1","值2"]]}
 * ]}
 * </pre>
 */
@Slf4j
@Component
public class PptxFileWriter implements FileWriterStrategy {

    private static final List<Extension> MD_EXTENSIONS = List.of(TablesExtension.create());

    private static final Color BG_DARK = new Color(0x1B, 0x2A, 0x4A);
    private static final Color BG_LIGHT = new Color(0xF8, 0xF9, 0xFA);
    private static final Color ACCENT = new Color(0x2D, 0x7D, 0xD2);
    private static final Color ACCENT_LIGHT = new Color(0xE8, 0xF0, 0xFE);
    private static final Color TEXT_DARK = new Color(0x21, 0x21, 0x21);
    private static final Color TEXT_SECONDARY = new Color(0x5F, 0x63, 0x68);
    private static final Color TEXT_ON_DARK = Color.WHITE;
    private static final Color TABLE_HEADER_BG = new Color(0x2D, 0x7D, 0xD2);
    private static final Color TABLE_ALT_BG = new Color(0xF1, 0xF3, 0xF5);
    private static final Color BORDER_COLOR = new Color(0xDA, 0xDC, 0xE0);

    private static final double FONT_TITLE = 28.0;
    private static final double FONT_SUBTITLE = 18.0;
    private static final double FONT_BODY = 14.0;
    private static final double FONT_BULLET = 14.0;
    private static final double FONT_TABLE = 11.0;
    private static final double FONT_PAGE_NUM = 9.0;

    private static final String FONT_FAMILY = "SimHei";
    private static final int SLIDE_W = 960;
    private static final int SLIDE_H = 540;

    @Override
    public byte[] write(Map<String, Object> content) throws Exception {
        try (XMLSlideShow pptx = new XMLSlideShow();
             ByteArrayOutputStream bos = new ByteArrayOutputStream()) {

            pptx.setPageSize(new Dimension(SLIDE_W, SLIDE_H));
            registerChineseFonts(pptx);

            List<?> slides = (List<?>) content.get("slides");
            if (slides != null && !slides.isEmpty()) {
                buildFromSlides(pptx, slides);
            } else {
                String markdown = (String) content.get("markdown");
                if (markdown != null && !markdown.isBlank()) {
                    buildFromMarkdown(pptx, markdown);
                } else {
                    throw new IllegalArgumentException("PPT 文件必须提供 slides 或 markdown 字段");
                }
            }

            pptx.write(bos);
            return bos.toByteArray();
        }
    }

    private void registerChineseFonts(XMLSlideShow pptx) {
        try {
            InputStream fontStream = getClass().getResourceAsStream("/fonts/simhei.ttf");
            if (fontStream != null) {
                pptx.addFont(fontStream);
                fontStream.close();
            } else {
                log.warn("未找到中文字体 /fonts/simhei.ttf");
            }
        } catch (Exception e) {
            log.warn("注册中文字体失败: {}", e.getMessage());
        }
    }

    @SuppressWarnings("unchecked")
    private void buildFromSlides(XMLSlideShow pptx, List<?> slides) {
        for (int i = 0; i < slides.size(); i++) {
            Map<String, Object> slide = (Map<String, Object>) slides.get(i);
            String title = (String) slide.get("title");

            if (i == 0 && slide.containsKey("subtitle")) {
                addTitleSlide(pptx, title, (String) slide.get("subtitle"));
            } else if (slide.containsKey("headers") && slide.containsKey("rows")) {
                addTableSlide(pptx, title,
                        (List<String>) slide.get("headers"),
                        (List<List<String>>) slide.get("rows"));
            } else if (slide.containsKey("bullets")) {
                addBulletSlide(pptx, title, (List<String>) slide.get("bullets"));
            } else {
                addContentSlide(pptx, title, (String) slide.get("content"));
            }
        }
        addPageNumbers(pptx);
    }

    private void buildFromMarkdown(XMLSlideShow pptx, String markdown) {
        Parser parser = Parser.builder().extensions(MD_EXTENSIONS).build();
        Node document = parser.parse(markdown);

        java.util.List<Node> topNodes = new java.util.ArrayList<>();
        Node child = document.getFirstChild();
        while (child != null) {
            topNodes.add(child);
            child = child.getNext();
        }

        boolean isFirst = true;
        String currentTitle = null;
        java.util.List<Node> currentBody = new java.util.ArrayList<>();

        for (Node node : topNodes) {
            if (node instanceof Heading heading && heading.getLevel() <= 2) {
                if (currentTitle != null || !currentBody.isEmpty()) {
                    renderSlide(pptx, currentTitle, currentBody);
                    currentBody.clear();
                }
                currentTitle = cleanEmoji(extractText(node));
                if (isFirst) {
                    addTitleSlide(pptx, currentTitle, null);
                    currentTitle = null;
                    isFirst = false;
                }
                continue;
            }
            isFirst = false;
            currentBody.add(node);
        }

        if (currentTitle != null || !currentBody.isEmpty()) {
            renderSlide(pptx, currentTitle, currentBody);
        }

        if (pptx.getSlides().isEmpty()) {
            addContentSlide(pptx, null, extractText(document));
        }

        addPageNumbers(pptx);
    }

    private void renderSlide(XMLSlideShow pptx, String title, java.util.List<Node> bodyNodes) {
        boolean hasTable = bodyNodes.stream().anyMatch(n -> n instanceof org.commonmark.ext.gfm.tables.TableBlock);

        if (hasTable) {
            XSLFSlide slide = pptx.createSlide();
            addSlideTitle(slide, title);
            for (Node node : bodyNodes) {
                if (node instanceof org.commonmark.ext.gfm.tables.TableBlock table) {
                    renderMarkdownTable(slide, table);
                }
            }
        } else {
            java.util.List<String> bullets = new java.util.ArrayList<>();
            StringBuilder textContent = new StringBuilder();

            for (Node node : bodyNodes) {
                if (node instanceof BulletList list) {
                    Node item = list.getFirstChild();
                    while (item != null) {
                        bullets.add(cleanEmoji(extractText(item)));
                        item = item.getNext();
                    }
                } else if (node instanceof OrderedList list) {
                    int idx = 1;
                    Node item = list.getFirstChild();
                    while (item != null) {
                        bullets.add((idx++) + ". " + cleanEmoji(extractText(item)));
                        item = item.getNext();
                    }
                } else {
                    String text = cleanEmoji(extractText(node));
                    if (!text.isBlank()) {
                        textContent.append(text).append("\n");
                    }
                }
            }

            if (!bullets.isEmpty()) {
                addBulletSlide(pptx, title, bullets);
            } else {
                addContentSlide(pptx, title, textContent.toString().trim());
            }
        }
    }

    private void addTitleSlide(XMLSlideShow pptx, String title, String subtitle) {
        XSLFSlide slide = pptx.createSlide();

        XSLFAutoShape bg = slide.createAutoShape();
        bg.setAnchor(new Rectangle2D.Double(0, 0, SLIDE_W, SLIDE_H));
        bg.setFillColor(BG_DARK);
        bg.setLineWidth(0);

        XSLFAutoShape accentBar = slide.createAutoShape();
        accentBar.setAnchor(new Rectangle2D.Double(60, 230, 80, 4));
        accentBar.setFillColor(ACCENT);
        accentBar.setLineWidth(0);

        addTextRun(slide, title != null ? title : "", 60, 140, 840, 80, 36.0, true, TEXT_ON_DARK);
        if (subtitle != null && !subtitle.isBlank()) {
            addTextRun(slide, subtitle, 60, 250, 840, 40, FONT_SUBTITLE, false, new Color(0xA0, 0xC4, 0xF0));
        }
    }

    private void addSlideTitle(XSLFSlide slide, String title) {
        if (title == null || title.isBlank()) return;

        XSLFAutoShape titleBar = slide.createAutoShape();
        titleBar.setAnchor(new Rectangle2D.Double(0, 0, SLIDE_W, 64));
        titleBar.setFillColor(BG_DARK);
        titleBar.setLineWidth(0);

        addTextRun(slide, title, 40, 14, 880, 40, 22.0, true, TEXT_ON_DARK);

        XSLFAutoShape accentLine = slide.createAutoShape();
        accentLine.setAnchor(new Rectangle2D.Double(0, 64, SLIDE_W, 3));
        accentLine.setFillColor(ACCENT);
        accentLine.setLineWidth(0);
    }

    private void addBulletSlide(XMLSlideShow pptx, String title, List<String> bullets) {
        XSLFSlide slide = pptx.createSlide();
        addSlideTitle(slide, title);

        int startY = title != null ? 84 : 20;
        int availHeight = SLIDE_H - startY - 30;

        XSLFTextBox textBox = slide.createTextBox();
        textBox.setAnchor(new Rectangle2D.Double(50, startY, 860, availHeight));
        textBox.setLineWidth(0);
        textBox.setWordWrap(true);
        textBox.clearText();

        for (int i = 0; i < bullets.size(); i++) {
            XSLFTextParagraph para = textBox.addNewTextParagraph();
            para.setIndentLevel(0);
            para.setSpaceAfter(8.0);
            para.setSpaceBefore(i > 0 ? 4.0 : 0.0);

            XSLFTextRun bulletRun = para.addNewTextRun();
            bulletRun.setText("\u25CF");
            bulletRun.setFontSize(8.0);
            bulletRun.setFontColor(ACCENT);
            bulletRun.setFontFamily(FONT_FAMILY);

            XSLFTextRun textRun = para.addNewTextRun();
            textRun.setText("   " + bullets.get(i));
            textRun.setFontSize(FONT_BULLET);
            textRun.setFontColor(TEXT_DARK);
            textRun.setFontFamily(FONT_FAMILY);
        }
    }

    private void addContentSlide(XMLSlideShow pptx, String title, String body) {
        XSLFSlide slide = pptx.createSlide();
        addSlideTitle(slide, title);

        if (body != null && !body.isBlank()) {
            int startY = title != null ? 84 : 20;
            addTextRun(slide, body, 50, startY, 860, SLIDE_H - startY - 30, FONT_BODY, false, TEXT_DARK);
        }
    }

    private void addTableSlide(XMLSlideShow pptx, String title, List<String> headers, List<List<String>> rows) {
        XSLFSlide slide = pptx.createSlide();
        addSlideTitle(slide, title);

        int startY = title != null ? 80 : 20;
        renderTable(slide, headers, rows, 40, startY, 880);
    }

    private void renderMarkdownTable(XSLFSlide slide, org.commonmark.ext.gfm.tables.TableBlock table) {
        List<String> headers = new java.util.ArrayList<>();
        List<List<String>> rows = new java.util.ArrayList<>();

        Node tableChild = table.getFirstChild();
        while (tableChild != null) {
            if (tableChild instanceof org.commonmark.ext.gfm.tables.TableHead) {
                Node row = tableChild.getFirstChild();
                while (row != null) {
                    Node cell = row.getFirstChild();
                    while (cell != null) {
                        headers.add(cleanEmoji(extractText(cell)));
                        cell = cell.getNext();
                    }
                    row = row.getNext();
                }
            } else if (tableChild instanceof org.commonmark.ext.gfm.tables.TableBody) {
                Node row = tableChild.getFirstChild();
                while (row != null) {
                    List<String> rowData = new java.util.ArrayList<>();
                    Node cell = row.getFirstChild();
                    while (cell != null) {
                        rowData.add(cleanEmoji(extractText(cell)));
                        cell = cell.getNext();
                    }
                    rows.add(rowData);
                    row = row.getNext();
                }
            }
            tableChild = tableChild.getNext();
        }

        if (!headers.isEmpty()) {
            renderTable(slide, headers, rows, 40, 80, 880);
        }
    }

    private void renderTable(XSLFSlide slide, List<String> headers, List<List<String>> rows, int x, int y, int width) {
        int cols = headers.size();
        int totalRows = rows.size() + 1;
        int rowHeight = Math.min(32, Math.max(22, (SLIDE_H - y - 30) / totalRows));
        int tableHeight = totalRows * rowHeight;

        XSLFTable table = slide.createTable(totalRows, cols);
        table.setAnchor(new Rectangle2D.Double(x, y, width, tableHeight));

        for (int c = 0; c < cols; c++) {
            XSLFTableCell cell = table.getCell(0, c);
            cell.clearText();
            XSLFTextParagraph para = cell.addNewTextParagraph();
            para.setTextAlign(TextParagraph.TextAlign.CENTER);
            XSLFTextRun run = para.addNewTextRun();
            run.setText(headers.get(c));
            run.setFontSize(FONT_TABLE);
            run.setBold(true);
            run.setFontColor(TEXT_ON_DARK);
            run.setFontFamily(FONT_FAMILY);
            cell.setFillColor(TABLE_HEADER_BG);
            cell.setStrokeStyle(0.5, BORDER_COLOR);
        }

        for (int r = 0; r < rows.size(); r++) {
            List<String> rowData = rows.get(r);
            for (int c = 0; c < cols; c++) {
                XSLFTableCell cell = table.getCell(r + 1, c);
                cell.clearText();
                XSLFTextParagraph para = cell.addNewTextParagraph();
                XSLFTextRun run = para.addNewTextRun();
                run.setText(c < rowData.size() ? rowData.get(c) : "");
                run.setFontSize(FONT_TABLE);
                run.setFontColor(TEXT_DARK);
                run.setFontFamily(FONT_FAMILY);
                cell.setFillColor(r % 2 == 1 ? TABLE_ALT_BG : Color.WHITE);
                cell.setStrokeStyle(0.5, BORDER_COLOR);
            }
        }
    }

    private void addTextRun(XSLFSlide slide, String text, double x, double y, double w, double h,
                            double fontSize, boolean bold, Color color) {
        XSLFTextBox textBox = slide.createTextBox();
        textBox.setAnchor(new Rectangle2D.Double(x, y, w, h));
        textBox.setLineWidth(0);
        textBox.setWordWrap(true);
        textBox.clearText();
        XSLFTextParagraph para = textBox.addNewTextParagraph();
        XSLFTextRun run = para.addNewTextRun();
        run.setText(text);
        run.setFontSize(fontSize);
        run.setBold(bold);
        run.setFontColor(color);
        run.setFontFamily(FONT_FAMILY);
    }

    private void addPageNumbers(XMLSlideShow pptx) {
        List<XSLFSlide> slides = pptx.getSlides();
        for (int i = 1; i < slides.size(); i++) {
            XSLFSlide slide = slides.get(i);
            XSLFTextBox textBox = slide.createTextBox();
            textBox.setAnchor(new Rectangle2D.Double(SLIDE_W - 70, SLIDE_H - 24, 50, 18));
            textBox.setLineWidth(0);
            textBox.clearText();
            XSLFTextParagraph para = textBox.addNewTextParagraph();
            para.setTextAlign(TextParagraph.TextAlign.RIGHT);
            XSLFTextRun run = para.addNewTextRun();
            run.setText((i + 1) + " / " + slides.size());
            run.setFontSize(FONT_PAGE_NUM);
            run.setFontColor(TEXT_SECONDARY);
            run.setFontFamily(FONT_FAMILY);
        }
    }

    private String cleanEmoji(String text) {
        if (text == null) return "";
        return text.replaceAll("[\\x{1F300}-\\x{1F9FF}]|[\\x{2600}-\\x{26FF}]|[\\x{2700}-\\x{27BF}]|[\\x{1F600}-\\x{1F64F}]|[\\x{1F680}-\\x{1F6FF}]|[\\x{1F1E0}-\\x{1F1FF}]|[\\x{2300}-\\x{23FF}]|[\\x{2B50}]|[\\x{2705}]|[\\x{274C}]|[\\x{26A0}]|[\\x{2728}]|[\\x{1F910}-\\x{1F93A}]|[\\x{1F93C}-\\x{1F945}]|[\\x{1F947}-\\x{1F9FF}]", "").trim();
    }

    private String extractText(Node node) {
        StringBuilder sb = new StringBuilder();
        extractTextRecursive(node, sb);
        return sb.toString().trim();
    }

    private void extractTextRecursive(Node node, StringBuilder sb) {
        if (node instanceof Text text) {
            sb.append(text.getLiteral());
        } else if (node instanceof Code code) {
            sb.append(code.getLiteral());
        } else {
            Node child = node.getFirstChild();
            while (child != null) {
                extractTextRecursive(child, sb);
                child = child.getNext();
            }
        }
    }

    @Override
    public String supportedFileType() {
        return FileTypes.PPTX;
    }
}
