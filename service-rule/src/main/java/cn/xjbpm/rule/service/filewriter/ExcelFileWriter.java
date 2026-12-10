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
import org.apache.poi.ss.usermodel.*;
import org.apache.poi.xssf.usermodel.*;
import org.springframework.stereotype.Component;

import java.io.ByteArrayOutputStream;
import java.util.List;
import java.util.Map;

/**
 * Excel (.xlsx) 文件写入器
 * <p>
 * content 结构：
 * <pre>
 * {
 *   "sheets": [
 *     {
 *       "name": "Sheet1",
 *       "headers": ["姓名", "年龄"],
 *       "rows": [["张三", "25"], ["李四", "30"]]
 *     }
 *   ]
 * }
 * </pre>
 */
@Component
public class ExcelFileWriter implements FileWriterStrategy {

    @Override
    @SuppressWarnings("unchecked")
    public byte[] write(Map<String, Object> content) throws Exception {
        Object sheetsObj = content.get("sheets");
        if (sheetsObj == null) {
            throw new IllegalArgumentException("Excel 文件必须提供 sheets 字段");
        }

        List<Map<String, Object>> sheets;
        if (sheetsObj instanceof List<?> rawList) {
            sheets = (List<Map<String, Object>>) rawList;
        } else {
            throw new IllegalArgumentException("sheets 必须是数组");
        }

        try (XSSFWorkbook workbook = new XSSFWorkbook()) {
            XSSFCellStyle headerStyle = createHeaderStyle(workbook);

            for (Map<String, Object> sheetDef : sheets) {
                String sheetName = (String) sheetDef.getOrDefault("name", "Sheet" + (workbook.getNumberOfSheets() + 1));
                XSSFSheet sheet = workbook.createSheet(sheetName);

                List<String> headers = (List<String>) sheetDef.get("headers");
                List<List<Object>> rows = (List<List<Object>>) sheetDef.get("rows");

                int rowIndex = 0;

                if (headers != null && !headers.isEmpty()) {
                    XSSFRow headerRow = sheet.createRow(rowIndex++);
                    for (int i = 0; i < headers.size(); i++) {
                        XSSFCell cell = headerRow.createCell(i);
                        cell.setCellValue(headers.get(i));
                        cell.setCellStyle(headerStyle);
                    }
                }

                if (rows != null) {
                    for (List<Object> rowData : rows) {
                        XSSFRow row = sheet.createRow(rowIndex++);
                        if (rowData == null) continue;
                        for (int i = 0; i < rowData.size(); i++) {
                            XSSFCell cell = row.createCell(i);
                            setCellValue(cell, rowData.get(i));
                        }
                    }
                }

                for (int i = 0; i < (headers != null ? headers.size() : 0); i++) {
                    sheet.autoSizeColumn(i);
                    int width = sheet.getColumnWidth(i);
                    sheet.setColumnWidth(i, Math.min(width + 512, 15000));
                }
            }

            try (ByteArrayOutputStream bos = new ByteArrayOutputStream()) {
                workbook.write(bos);
                return bos.toByteArray();
            }
        }
    }

    private XSSFCellStyle createHeaderStyle(XSSFWorkbook workbook) {
        XSSFCellStyle style = workbook.createCellStyle();
        XSSFFont font = workbook.createFont();
        font.setBold(true);
        style.setFont(font);
        style.setFillForegroundColor(IndexedColors.GREY_25_PERCENT.getIndex());
        style.setFillPattern(FillPatternType.SOLID_FOREGROUND);
        style.setBorderBottom(BorderStyle.THIN);
        style.setBorderTop(BorderStyle.THIN);
        style.setBorderLeft(BorderStyle.THIN);
        style.setBorderRight(BorderStyle.THIN);
        style.setAlignment(HorizontalAlignment.CENTER);
        return style;
    }

    private void setCellValue(XSSFCell cell, Object value) {
        if (value == null) {
            cell.setBlank();
        } else if (value instanceof Number num) {
            cell.setCellValue(num.doubleValue());
        } else if (value instanceof Boolean bool) {
            cell.setCellValue(bool);
        } else {
            cell.setCellValue(value.toString());
        }
    }

    @Override
    public String supportedFileType() {
        return FileTypes.XLSX;
    }
}
