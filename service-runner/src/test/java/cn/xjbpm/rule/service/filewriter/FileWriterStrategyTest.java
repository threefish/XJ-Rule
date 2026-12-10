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

import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.apache.poi.xwpf.usermodel.XWPFDocument;
import org.apache.poi.xwpf.usermodel.XWPFParagraph;
import org.apache.poi.xwpf.usermodel.XWPFTable;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/**
 * FileWriterStrategyTest服务
 *
 * @author 黄川 huchuc@vip.qq.com
 */
class FileWriterStrategyTest {

    @Test
    void testTextFileWriter_csv() throws Exception {
        TextFileWriter writer = new TextFileWriter();
        byte[] result = writer.write(Map.of("text", "姓名,年龄\n张三,25\n李四,30"));

        String content = new String(result, StandardCharsets.UTF_8);
        assertEquals("姓名,年龄\n张三,25\n李四,30", content);
        assertEquals("text", writer.supportedFileType());
    }

    @Test
    void testTextFileWriter_missingText() {
        TextFileWriter writer = new TextFileWriter();
        assertThrows(IllegalArgumentException.class, () -> writer.write(Map.of()));
    }

    @Test
    void testExcelFileWriter() throws Exception {
        ExcelFileWriter writer = new ExcelFileWriter();
        byte[] result = writer.write(Map.of(
                "sheets", List.of(
                        Map.of(
                                "name", "测试表",
                                "headers", List.of("姓名", "年龄", "城市"),
                                "rows", List.of(
                                        List.of("张三", 25, "北京"),
                                        List.of("李四", 30, "上海")
                                )
                        )
                )
        ));

        assertNotNull(result);
        assertTrue(result.length > 0);

        try (XSSFWorkbook workbook = new XSSFWorkbook(new ByteArrayInputStream(result))) {
            assertEquals(1, workbook.getNumberOfSheets());
            assertEquals("测试表", workbook.getSheetName(0));

            var sheet = workbook.getSheetAt(0);
            var headerRow = sheet.getRow(0);
            assertEquals("姓名", headerRow.getCell(0).getStringCellValue());
            assertEquals("年龄", headerRow.getCell(1).getStringCellValue());
            assertEquals("城市", headerRow.getCell(2).getStringCellValue());

            var dataRow1 = sheet.getRow(1);
            assertEquals("张三", dataRow1.getCell(0).getStringCellValue());
            assertEquals(25.0, dataRow1.getCell(1).getNumericCellValue());

            var dataRow2 = sheet.getRow(2);
            assertEquals("李四", dataRow2.getCell(0).getStringCellValue());
            assertEquals("上海", dataRow2.getCell(2).getStringCellValue());
        }

        assertEquals("xlsx", writer.supportedFileType());
    }

    @Test
    void testExcelFileWriter_multipleSheets() throws Exception {
        ExcelFileWriter writer = new ExcelFileWriter();
        byte[] result = writer.write(Map.of(
                "sheets", List.of(
                        Map.of("name", "Sheet1", "headers", List.of("A"), "rows", List.of(List.of("1"))),
                        Map.of("name", "Sheet2", "headers", List.of("B"), "rows", List.of(List.of("2")))
                )
        ));

        try (XSSFWorkbook workbook = new XSSFWorkbook(new ByteArrayInputStream(result))) {
            assertEquals(2, workbook.getNumberOfSheets());
            assertEquals("Sheet1", workbook.getSheetName(0));
            assertEquals("Sheet2", workbook.getSheetName(1));
        }
    }

    @Test
    void testPdfFileWriter_fromMarkdown() throws Exception {
        PdfFileWriter writer = new PdfFileWriter();
        byte[] result = writer.write(Map.of(
                "markdown", "# 测试标题\n\n这是一段测试内容。\n\n## 子标题\n\n- 列表项1\n- 列表项2"
        ));

        assertNotNull(result);
        assertTrue(result.length > 0);
        assertEquals("%PDF".getBytes(StandardCharsets.US_ASCII)[0], result[0]);
        assertEquals("pdf", writer.supportedFileType());
    }

    @Test
    void testPdfFileWriter_fromHtml() throws Exception {
        PdfFileWriter writer = new PdfFileWriter();
        byte[] result = writer.write(Map.of(
                "html", "<h1>标题</h1><p>正文内容</p><table><tr><th>列1</th></tr><tr><td>数据</td></tr></table>"
        ));

        assertNotNull(result);
        assertTrue(result.length > 0);
    }

    @Test
    void testPdfFileWriter_missingContent() {
        PdfFileWriter writer = new PdfFileWriter();
        assertThrows(IllegalArgumentException.class, () -> writer.write(Map.of()));
    }

    @Test
    void testDocxFileWriter_fromMarkdown() throws Exception {
        DocxFileWriter writer = new DocxFileWriter();
        byte[] result = writer.write(Map.of(
                "markdown", "# 报告标题\n\n这是一段正文，包含**加粗**和*斜体*。\n\n## 数据表格\n\n| 姓名 | 年龄 |\n|------|------|\n| 张三 | 25 |\n| 李四 | 30 |\n\n## 列表\n\n- 项目一\n- 项目二\n- 项目三"
        ));

        assertNotNull(result);
        assertTrue(result.length > 0);

        try (XWPFDocument document = new XWPFDocument(new ByteArrayInputStream(result))) {
            List<XWPFParagraph> paragraphs = document.getParagraphs();
            assertFalse(paragraphs.isEmpty());

            boolean hasHeading = paragraphs.stream()
                    .anyMatch(p -> "Heading1".equals(p.getStyle()));
            assertTrue(hasHeading, "应包含 Heading1 样式段落");

            List<XWPFTable> tables = document.getTables();
            assertFalse(tables.isEmpty(), "应包含表格");
        }

        assertEquals("docx", writer.supportedFileType());
    }

    @Test
    void testDocxFileWriter_fromHtml() throws Exception {
        DocxFileWriter writer = new DocxFileWriter();
        byte[] result = writer.write(Map.of(
                "html", "<h1>标题</h1><p>正文 <strong>加粗</strong> <em>斜体</em></p><table><tr><th>列1</th><th>列2</th></tr><tr><td>A</td><td>B</td></tr></table><ul><li>项目1</li><li>项目2</li></ul><ol><li>第一</li><li>第二</li></ol>"
        ));

        assertNotNull(result);
        assertTrue(result.length > 0);

        try (XWPFDocument document = new XWPFDocument(new ByteArrayInputStream(result))) {
            assertFalse(document.getParagraphs().isEmpty());
            assertFalse(document.getTables().isEmpty());
        }
    }

    @Test
    void testDocxFileWriter_missingContent() {
        DocxFileWriter writer = new DocxFileWriter();
        assertThrows(IllegalArgumentException.class, () -> writer.write(Map.of()));
    }
}
