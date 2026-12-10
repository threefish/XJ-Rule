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

import org.apache.pdfbox.io.MemoryUsageSetting;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.text.PDFTextStripper;

import java.io.IOException;
import java.io.Writer;
import java.nio.file.Path;

/**
 * PDF 解析预算。
 * <p>
 * PDFBox 没有 ZIP 那样的条目/压缩比预检，一个 10MB 的 PDF 可以通过 Flate 流、巨型页面或超长文本
 * 在解析/提取时放大成数倍内存。这里统一限制页数与提取字符数，并把流数据落到临时文件，
 * 避免所有解析入口各自漏掉限制。
 */
public final class PdfParseGuard {

    /** 聊天内 PDF 工具单次可打开的页数上限 */
    public static final int MAX_ON_DEMAND_PAGES = 5000;

    /** 知识库文档解析页数上限 */
    public static final int MAX_KNOWLEDGE_PAGES = 1000;

    /** 知识库单文档提取字符上限 */
    public static final int MAX_KNOWLEDGE_CHARS = 2_000_000;

    /** 规则流产出附件只保留摘要，页数无需放宽 */
    public static final int MAX_REGISTRAR_PAGES = 200;

    /** 聊天 PDF 单页文本上限 */
    public static final int MAX_PAGE_TEXT_CHARS = 50_000;

    private PdfParseGuard() {
    }

    /**
     * 以临时文件内存模式打开 PDF，并在把文档交给调用方之前校验页数。
     * 超限时关闭文档再抛出，避免句柄和临时文件泄漏。
     *
     * @throws IllegalArgumentException 页数超过上限
     */
    public static PDDocument load(Path path, int maxPages) throws IOException {
        PDDocument document = PDDocument.load(path.toFile(), MemoryUsageSetting.setupTempFileOnly());
        try {
            int pages = document.getNumberOfPages();
            if (pages > maxPages) {
                document.close();
                throw new IllegalArgumentException("PDF 页数 " + pages + " 超过上限 " + maxPages);
            }
            return document;
        } catch (RuntimeException | IOException e) {
            document.close();
            throw e;
        }
    }

    /**
     * 提取指定页范围的文本，超过 maxChars 立即中断并返回部分内容。
     * 用 {@link PDFTextStripper#writeText(PDDocument, Writer)} 而不是 getText，
     * 后者会自建 StringWriter，字符上限无法生效。
     */
    public static String extractText(PDDocument document, int startPage, int endPage, int maxChars)
            throws IOException {
        if (maxChars <= 0) {
            return "";
        }
        BoundedWriter writer = new BoundedWriter(maxChars);
        PDFTextStripper stripper = new PDFTextStripper();
        stripper.setSortByPosition(true);
        stripper.setStartPage(Math.max(1, startPage));
        stripper.setEndPage(Math.max(startPage, endPage));
        boolean truncated = false;
        try {
            stripper.writeText(document, writer);
        } catch (TextLimitExceededException e) {
            truncated = true;
        }
        String text = writer.text();
        return truncated ? text + "\n...[已截断]" : text;
    }

    private static final class BoundedWriter extends Writer {

        private final StringBuilder text = new StringBuilder();
        private final int limit;

        private BoundedWriter(int limit) {
            this.limit = limit;
        }

        @Override
        public void write(char[] cbuf, int off, int len) throws IOException {
            if (len <= 0) {
                return;
            }
            int remaining = limit - text.length();
            if (len > remaining) {
                if (remaining > 0) {
                    text.append(cbuf, off, remaining);
                }
                throw new TextLimitExceededException();
            }
            text.append(cbuf, off, len);
        }

        @Override
        public void write(String str, int off, int len) throws IOException {
            if (len <= 0) {
                return;
            }
            int remaining = limit - text.length();
            if (len > remaining) {
                if (remaining > 0) {
                    text.append(str, off, off + remaining);
                }
                throw new TextLimitExceededException();
            }
            text.append(str, off, off + len);
        }

        @Override
        public void write(int c) throws IOException {
            if (text.length() >= limit) {
                throw new TextLimitExceededException();
            }
            text.append((char) c);
        }

        @Override
        public void flush() {
        }

        @Override
        public void close() {
        }

        private String text() {
            return text.toString();
        }
    }

    private static final class TextLimitExceededException extends IOException {
        private TextLimitExceededException() {
            super("PDF 文本超过上限");
        }
    }
}
