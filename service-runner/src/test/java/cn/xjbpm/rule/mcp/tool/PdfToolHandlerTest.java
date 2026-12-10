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

import cn.xjbpm.rule.properties.RuleProperties;
import cn.xjbpm.rule.repository.ChatAttachmentRepository;
import cn.xjbpm.rule.repository.entity.ChatAttachmentEntity;
import cn.xjbpm.rule.service.ChatFileAttachmentService;
import cn.xjbpm.rule.service.FileAccessUrlHelper;
import cn.xjbpm.rule.service.SessionContext;
import cn.xjbpm.rule.service.UserContext;
import io.modelcontextprotocol.spec.McpSchema;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.pdmodel.encryption.AccessPermission;
import org.apache.pdfbox.pdmodel.encryption.StandardProtectionPolicy;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.rendering.PDFRenderer;
import org.json.JSONObject;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * PdfToolHandlerTest服务
 *
 * @author 黄川 huchuc@vip.qq.com
 */
class PdfToolHandlerTest {

    @TempDir
    Path tempDir;

    @AfterEach
    void clearSession() {
        SessionContext.clear();
        UserContext.clear();
    }

    @Test
    void selectPagesUsesAllPagesWithinCap() {
        PdfToolHandler.PageSelection selection = PdfToolHandler.selectPages(null, 5, 10);
        assertEquals(List.of(1, 2, 3, 4, 5), selection.pages());
        assertFalse(selection.truncated());

        PdfToolHandler.PageSelection capped = PdfToolHandler.selectPages("all", 25, 10);
        assertEquals(10, capped.pages().size());
        assertEquals(10, capped.pages().get(9));
        assertTrue(capped.truncated());
    }

    @Test
    void selectPagesSupportsRangesAndDeduplicates() {
        PdfToolHandler.PageSelection selection = PdfToolHandler.selectPages("1-3,5", 10, 10);
        assertEquals(List.of(1, 2, 3, 5), selection.pages());
        assertEquals("1-3,5", PdfToolHandler.formatPageRange(selection.pages()));

        PdfToolHandler.PageSelection unordered = PdfToolHandler.selectPages("3, 3, 2", 10, 10);
        assertEquals(List.of(2, 3), unordered.pages());
    }

    @Test
    void selectPagesRejectsInvalidInput() {
        assertThrows(IllegalArgumentException.class, () -> PdfToolHandler.selectPages("0", 10, 10));
        assertThrows(IllegalArgumentException.class, () -> PdfToolHandler.selectPages("5-3", 10, 10));
        assertThrows(IllegalArgumentException.class, () -> PdfToolHandler.selectPages("11", 10, 10));
        assertThrows(IllegalArgumentException.class, () -> PdfToolHandler.selectPages("abc", 10, 10));
        assertThrows(IllegalArgumentException.class, () -> PdfToolHandler.selectPages("all,1", 10, 10));
        assertThrows(IllegalArgumentException.class, () -> PdfToolHandler.selectPages("1-6", 10, 5));
    }

    @Test
    void renderPageProducesPngAndJpeg() throws Exception {
        try (PDDocument document = PDDocument.load(new ByteArrayInputStream(createPdf(1, "Hello")))) {
            PDFRenderer renderer = new PDFRenderer(document);

            PdfToolHandler.RenderedPage png = PdfToolHandler.renderPage(renderer, document, 0, 72, "png");
            assertEquals((byte) 0x89, png.data()[0]);
            assertEquals('P', png.data()[1]);
            assertEquals('N', png.data()[2]);
            assertEquals('G', png.data()[3]);
            BufferedImage image = ImageIO.read(new ByteArrayInputStream(png.data()));
            assertNotNull(image);
            assertTrue(image.getWidth() >= 590 && image.getWidth() <= 600, "width=" + image.getWidth());
            assertTrue(image.getHeight() >= 835 && image.getHeight() <= 850, "height=" + image.getHeight());

            PdfToolHandler.RenderedPage jpg = PdfToolHandler.renderPage(renderer, document, 0, 72, "jpg");
            assertEquals((byte) 0xFF, jpg.data()[0]);
            assertEquals((byte) 0xD8, jpg.data()[1]);
        }
    }

    @Test
    void extractPageTextReturnsPageContent() throws Exception {
        try (PDDocument document = PDDocument.load(new ByteArrayInputStream(createPdf(2, "Hello PDF")))) {
            String first = PdfToolHandler.extractPageText(document, 0);
            assertTrue(first.contains("Hello PDF"));
            assertTrue(PdfToolHandler.extractPageText(document, 1).contains("Hello PDF"));
        }
    }

    @Test
    void loadPdfRejectsEncryptedFile() throws Exception {
        byte[] encrypted;
        try (PDDocument document = PDDocument.load(new ByteArrayInputStream(createPdf(1, "Secret")));
             ByteArrayOutputStream output = new ByteArrayOutputStream()) {
            StandardProtectionPolicy policy = new StandardProtectionPolicy("owner", "user", new AccessPermission());
            policy.setEncryptionKeyLength(128);
            document.protect(policy);
            document.save(output);
            encrypted = output.toByteArray();
        }
        Path file = tempDir.resolve("encrypted.pdf");
        Files.write(file, encrypted);

        IllegalArgumentException exception = assertThrows(IllegalArgumentException.class,
                () -> PdfToolHandler.loadPdf(file));
        assertTrue(exception.getMessage().contains("加密"));
    }

    @Test
    void pdfReadTextReturnsPageText() throws Exception {
        Files.write(tempDir.resolve("demo.pdf"), createPdf(2, "Hello PDF"));
        PdfToolHandler handler = newHandler(attachment(1L, "demo.pdf", "application/pdf"));

        McpSchema.CallToolResult result = handler.pdfReadText(null, Map.of("fileId", 1L));

        assertFalse(Boolean.TRUE.equals(result.isError()));
        JSONObject json = json(result);
        assertEquals(2, json.getInt("totalPages"));
        assertFalse(json.getBoolean("empty"));
        assertTrue(json.getString("text").contains("Hello PDF"));
        assertTrue(json.getString("text").contains("[第1页]"));
    }

    @Test
    void pdfReadTextReportsScannedPdfHint() throws Exception {
        Files.write(tempDir.resolve("demo.pdf"), createPdf(1, null));
        PdfToolHandler handler = newHandler(attachment(1L, "demo.pdf", "application/pdf"));

        McpSchema.CallToolResult result = handler.pdfReadText(null, Map.of("fileId", 1L));

        JSONObject json = json(result);
        assertTrue(json.getBoolean("empty"));
        assertTrue(json.getString("hint").contains("pdf_to_image"));
    }

    @Test
    void pdfReadTextRejectsNonPdfAttachment() throws Exception {
        Files.write(tempDir.resolve("demo.txt"), "hello".getBytes());
        PdfToolHandler handler = newHandler(attachment(2L, "demo.txt", "text/plain"));

        McpSchema.CallToolResult result = handler.pdfReadText(null, Map.of("fileId", 2L));

        assertTrue(Boolean.TRUE.equals(result.isError()));
        assertTrue(text(result).contains("不是 PDF"));
    }

    @Test
    void pdfToImageSavesPageAttachments() throws Exception {
        Files.write(tempDir.resolve("demo.pdf"), createPdf(2, "Hello PDF"));
        ChatAttachmentRepository repository = mock(ChatAttachmentRepository.class);
        when(repository.findById(1L)).thenReturn(Optional.of(attachment(1L, "demo.pdf", "application/pdf")));

        ChatFileAttachmentService attachmentService = mock(ChatFileAttachmentService.class);
        when(attachmentService.saveGeneratedFile(anyString(), anyString(), any(byte[].class), eq("s1")))
                .thenAnswer(invocation -> {
                    ChatAttachmentEntity saved = new ChatAttachmentEntity();
                    saved.setId(99L);
                    saved.setOriginalName(invocation.getArgument(0));
                    saved.setMimeType(invocation.getArgument(1));
                    saved.setFileSize((long) ((byte[]) invocation.getArgument(2)).length);
                    saved.setAccessCode("ABC123");
                    return saved;
                });
        FileAccessUrlHelper urlHelper = mock(FileAccessUrlHelper.class);
        when(urlHelper.buildAccessUrl("ABC123")).thenReturn("http://host/access/ABC123");

        RuleProperties properties = new RuleProperties();
        properties.setAttachmentPath(tempDir.toString());
        SessionContext.setSessionId("s1");
        UserContext.setUsername("tester");
        PdfToolHandler handler = new PdfToolHandler(repository, properties, attachmentService, urlHelper);

        McpSchema.CallToolResult result = handler.pdfToImage(null,
                Map.of("fileId", 1L, "pages", "1", "dpi", 72, "format", "png"));

        assertFalse(Boolean.TRUE.equals(result.isError()));
        JSONObject json = json(result);
        assertEquals(2, json.getInt("totalPages"));
        assertEquals(1, json.getInt("renderedCount"));
        assertFalse(json.has("downloadUrl"));
        assertEquals(1, json.getJSONArray("fileIds").length());
        JSONObject page = json.getJSONArray("fileAttachments").getJSONObject(0);
        assertEquals(99, page.getInt("fileId"));
        assertEquals(1, page.getInt("page"));
        assertEquals("http://host/access/ABC123", page.getString("downloadUrl"));
        assertTrue(json.getString("visionHint").contains("vision_understand"));
    }

    private PdfToolHandler newHandler(ChatAttachmentEntity entity) {
        ChatAttachmentRepository repository = mock(ChatAttachmentRepository.class);
        when(repository.findById(entity.getId())).thenReturn(Optional.of(entity));
        RuleProperties properties = new RuleProperties();
        properties.setAttachmentPath(tempDir.toString());
        SessionContext.setSessionId(entity.getSessionId());
        UserContext.setUsername("tester");
        return new PdfToolHandler(repository, properties,
                mock(ChatFileAttachmentService.class), mock(FileAccessUrlHelper.class));
    }

    private static ChatAttachmentEntity attachment(long id, String fileName, String mimeType) {
        ChatAttachmentEntity entity = new ChatAttachmentEntity();
        entity.setId(id);
        entity.setSessionId("s1");
        entity.setOwnerId("tester");
        entity.setOriginalName(fileName);
        entity.setStoragePath(fileName);
        entity.setMimeType(mimeType);
        entity.setFileSize(1024L);
        entity.setAccessCode("ABC123");
        return entity;
    }

    private static byte[] createPdf(int pages, String text) throws Exception {
        try (PDDocument document = new PDDocument(); ByteArrayOutputStream output = new ByteArrayOutputStream()) {
            for (int i = 0; i < pages; i++) {
                PDPage page = new PDPage(PDRectangle.A4);
                document.addPage(page);
                if (text != null) {
                    try (PDPageContentStream stream = new PDPageContentStream(document, page)) {
                        stream.beginText();
                        stream.setFont(PDType1Font.HELVETICA, 12);
                        stream.newLineAtOffset(72, 700);
                        stream.showText(text);
                        stream.endText();
                    }
                }
            }
            document.save(output);
            return output.toByteArray();
        }
    }

    private static JSONObject json(McpSchema.CallToolResult result) {
        return new JSONObject(text(result));
    }

    private static String text(McpSchema.CallToolResult result) {
        McpSchema.Content content = result.content().get(0);
        return ((McpSchema.TextContent) content).text();
    }
}
