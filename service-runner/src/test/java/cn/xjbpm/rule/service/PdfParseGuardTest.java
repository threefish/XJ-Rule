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

import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * PdfParseGuardTest服务
 *
 * @author 黄川 huchuc@vip.qq.com
 */
class PdfParseGuardTest {

    @TempDir
    Path tempDir;

    @Test
    void extractsTextAndMarksTruncation() throws Exception {
        Path pdf = writePdf(1, 5000);
        try (PDDocument document = PdfParseGuard.load(pdf, 10)) {
            String text = PdfParseGuard.extractText(document, 1, 1, 100);
            assertThat(text).startsWith("A");
            assertThat(text).contains("已截断");
            assertThat(text.length()).isLessThan(140);
        }
    }

    @Test
    void rejectsDocumentOverPageLimit() throws Exception {
        Path pdf = writePdf(2, 10);
        assertThatThrownBy(() -> PdfParseGuard.load(pdf, 1))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("页数");
    }

    @Test
    void normalPdfIsExtractedInFull() throws Exception {
        Path pdf = writePdf(1, 20);
        try (PDDocument document = PdfParseGuard.load(pdf, 10)) {
            String text = PdfParseGuard.extractText(document, 1, 1, 10_000);
            assertThat(text).contains("AAAAAAAAAAAAAAAAAAAA");
            assertThat(text).doesNotContain("已截断");
        }
    }

    private Path writePdf(int pages, int letters) throws Exception {
        Path path = tempDir.resolve("sample.pdf");
        try (PDDocument document = new PDDocument()) {
            for (int i = 0; i < pages; i++) {
                PDPage page = new PDPage();
                document.addPage(page);
                try (PDPageContentStream content = new PDPageContentStream(document, page)) {
                    content.beginText();
                    content.setFont(PDType1Font.HELVETICA, 10);
                    content.newLineAtOffset(50, 700);
                    content.showText("A".repeat(letters));
                    content.endText();
                }
            }
            document.save(path.toFile());
        }
        return path;
    }
}
