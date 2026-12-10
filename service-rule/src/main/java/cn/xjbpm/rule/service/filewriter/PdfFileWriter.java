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
import com.openhtmltopdf.pdfboxout.PdfRendererBuilder;
import org.commonmark.Extension;
import org.commonmark.ext.gfm.tables.TablesExtension;
import org.commonmark.node.Node;
import org.commonmark.parser.Parser;
import org.commonmark.renderer.html.HtmlRenderer;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.util.List;
import java.util.Map;

/**
 * PDF 文件写入器
 * <p>
 * 接受 markdown 或 html 内容，通过 openhtmltopdf 生成 PDF。
 * content 结构：
 * <pre>
 * { "markdown": "# 标题\n正文..." }
 * 或
 * { "html": "<h1>标题</h1><p>正文...</p>" }
 * </pre>
 */
@Slf4j
@Component
public class PdfFileWriter implements FileWriterStrategy {

    private static final String DEFAULT_CSS = """
            body { font-family: SimHei, SimSun, serif; font-size: 12pt; line-height: 1.6; margin: 2cm; }
            h1 { font-size: 22pt; font-weight: bold; margin-bottom: 12pt; }
            h2 { font-size: 18pt; font-weight: bold; margin-bottom: 10pt; }
            h3 { font-size: 15pt; font-weight: bold; margin-bottom: 8pt; }
            h4, h5, h6 { font-size: 13pt; font-weight: bold; margin-bottom: 6pt; }
            p { margin-bottom: 8pt; text-align: justify; }
            table { border-collapse: collapse; width: 100%%; margin-bottom: 12pt; }
            th, td { border: 1px solid #333; padding: 6px 8px; text-align: left; }
            th { background-color: #f0f0f0; font-weight: bold; }
            code { font-family: Consolas, monospace; background-color: #f5f5f5; padding: 1px 4px; font-size: 10pt; }
            pre { background-color: #f5f5f5; padding: 10px; border: 1px solid #ddd; overflow: auto; font-size: 10pt; }
            pre code { background: none; padding: 0; }
            blockquote { border-left: 3px solid #ccc; margin-left: 0; padding-left: 12px; color: #555; }
            ul, ol { margin-bottom: 8pt; padding-left: 24px; }
            li { margin-bottom: 4pt; }
            """;

    private static final List<Extension> MD_EXTENSIONS = List.of(TablesExtension.create());

    @Override
    public byte[] write(Map<String, Object> content) throws Exception {
        String htmlContent = resolveHtml(content);

        try (ByteArrayOutputStream bos = new ByteArrayOutputStream()) {
            PdfRendererBuilder builder = new PdfRendererBuilder();
            builder.useFastMode();
            registerChineseFonts(builder);
            builder.withHtmlContent(htmlContent, null);
            builder.toStream(bos);
            builder.run();
            return bos.toByteArray();
        }
    }

    private void registerChineseFonts(PdfRendererBuilder builder) {
        try {
            InputStream fontStream = getClass().getResourceAsStream("/fonts/simhei.ttf");
            if (fontStream != null) {
                builder.useFont(() -> fontStream, "SimHei");
            } else {
                log.warn("未找到中文字体 /fonts/simhei.ttf，PDF 中文可能无法正常显示");
            }
        } catch (Exception e) {
            log.warn("注册中文字体失败: {}", e.getMessage());
        }
    }

    private String resolveHtml(Map<String, Object> content) {
        String html = (String) content.get("html");
        if (html != null && !html.isBlank()) {
            return wrapFullHtml(html);
        }

        String markdown = (String) content.get("markdown");
        if (markdown != null && !markdown.isBlank()) {
            Parser parser = Parser.builder().extensions(MD_EXTENSIONS).build();
            HtmlRenderer renderer = HtmlRenderer.builder().extensions(MD_EXTENSIONS).build();
            Node document = parser.parse(markdown);
            String converted = renderer.render(document);
            return wrapFullHtml(converted);
        }

        throw new IllegalArgumentException("PDF 文件必须提供 markdown 或 html 字段");
    }

    private String wrapFullHtml(String bodyHtml) {
        return "<!DOCTYPE html><html><head><meta charset=\"UTF-8\"/><style>" + DEFAULT_CSS + "</style></head><body>" + bodyHtml + "</body></html>";
    }

    @Override
    public String supportedFileType() {
        return FileTypes.PDF;
    }
}
