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
package cn.xjbpm.rule.common.utils;

import org.apache.poi.xssf.usermodel.XSSFSheet;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/**
 * 测试夹具：构造真实可解压的 OOXML 压缩炸弹与正常 xlsx
 */
public final class OoxmlZipBombs {

    private OoxmlZipBombs() {
    }

    /**
     * 中央目录看着正常、解压后体积爆炸的 xlsx 外壳。
     * 重复文本的压缩率极高，压缩后只有 KB 级，解压后是 entrySize × entries
     */
    public static byte[] bombWorkbook(int entrySize, int entries) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (ZipOutputStream zip = new ZipOutputStream(out)) {
            writeText(zip, "[Content_Types].xml",
                    "<Types xmlns=\"http://schemas.openxmlformats.org/package/2006/content-types\"/>");
            writeText(zip, "_rels/.rels",
                    "<?xml version=\"1.0\"?><Relationships xmlns=\"http://schemas.openxmlformats.org/package/2006/relationships\"/>");
            byte[] block = "<row r=\"1\"><c>0</c></row>".getBytes(StandardCharsets.UTF_8);
            for (int i = 1; i <= entries; i++) {
                zip.putNextEntry(new ZipEntry("xl/worksheets/sheet" + i + ".xml"));
                int written = 0;
                while (written < entrySize) {
                    int chunk = Math.min(block.length, entrySize - written);
                    zip.write(block, 0, chunk);
                    written += chunk;
                }
                zip.closeEntry();
            }
        }
        return out.toByteArray();
    }

    /** 只包含若干空条目的包，用于条目数上限 */
    public static byte[] manyEntries(int count) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (ZipOutputStream zip = new ZipOutputStream(out)) {
            writeText(zip, "[Content_Types].xml", "<Types/>");
            for (int i = 0; i < count; i++) {
                writeText(zip, "xl/worksheets/sheet" + i + ".xml", "<worksheet/>");
            }
        }
        return out.toByteArray();
    }

    /** POI 自己写出的正常 xlsx */
    public static byte[] legitWorkbook(String firstCell, String secondCell) throws IOException {
        try (XSSFWorkbook workbook = new XSSFWorkbook();
             ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            XSSFSheet sheet = workbook.createSheet("表1");
            sheet.createRow(0).createCell(0).setCellValue(firstCell);
            sheet.createRow(1).createCell(0).setCellValue(secondCell);
            workbook.write(out);
            return out.toByteArray();
        }
    }

    private static void writeText(ZipOutputStream zip, String name, String content) throws IOException {
        zip.putNextEntry(new ZipEntry(name));
        zip.write(content.getBytes(StandardCharsets.UTF_8));
        zip.closeEntry();
    }
}
