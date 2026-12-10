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
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.util.Map;

/**
 * HTML 文件写入器
 */
@Component
public class HtmlFileWriter implements FileWriterStrategy {

    @Override
    public byte[] write(Map<String, Object> content) throws Exception {
        Object html = content.get("html");
        if (html == null) {
            throw new IllegalArgumentException("HTML文件必须提供 html 字段");
        }
        String htmlStr = html.toString();
        if (!htmlStr.strip().toLowerCase().startsWith("<!doctype") && !htmlStr.strip().toLowerCase().startsWith("<html")) {
            htmlStr = """
                    <!DOCTYPE html>
                    <html lang="zh-CN">
                    <head>
                    <meta charset="UTF-8">
                    <meta name="viewport" content="width=device-width, initial-scale=1.0">
                    <title>Document</title>
                    <style>
                    body { font-family: -apple-system, BlinkMacSystemFont, 'Segoe UI', Roboto, sans-serif; max-width: 960px; margin: 0 auto; padding: 24px; color: #333; line-height: 1.6; }
                    table { border-collapse: collapse; width: 100%%; margin: 16px 0; }
                    th, td { border: 1px solid #e0e0e0; padding: 10px 14px; text-align: left; }
                    th { background: #fafafa; font-weight: 600; }
                    h1, h2, h3, h4 { color: #1a1a1a; }
                    </style>
                    </head>
                    <body>
                    %s
                    </body>
                    </html>
                    """.formatted(htmlStr);
        }
        return htmlStr.getBytes(StandardCharsets.UTF_8);
    }

    @Override
    public String supportedFileType() {
        return FileTypes.HTML;
    }
}
