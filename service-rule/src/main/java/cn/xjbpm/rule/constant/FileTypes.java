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

package cn.xjbpm.rule.constant;

import cn.xjbpm.rule.utils.FileMimeTypes;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 文件扩展名与可写类型清单。
 * <p>
 * 扩展名统一小写、不含点。{@code WRITABLE_*} 是 write_file 与产物落盘共用的可写类型集合，
 * 两处必须同源，否则会出现“工具声明支持、落盘却不认”的情况。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
public final class FileTypes {

    public static final String PNG = "png";
    public static final String JPG = "jpg";
    public static final String JPEG = "jpeg";
    public static final String GIF = "gif";
    public static final String WEBP = "webp";
    public static final String SVG = "svg";
    public static final String BMP = "bmp";
    public static final String ICO = "ico";
    public static final String WOFF = "woff";

    public static final String PDF = "pdf";
    public static final String CSV = "csv";
    public static final String JSON = "json";
    public static final String MD = "md";
    public static final String TXT = "txt";
    public static final String HTML = "html";
    public static final String HTM = "htm";
    public static final String XML = "xml";
    public static final String YAML = "yaml";
    public static final String YML = "yml";
    public static final String JS = "js";
    public static final String CSS = "css";

    public static final String DOCX = "docx";
    public static final String XLSX = "xlsx";
    public static final String PPTX = "pptx";

    public static final String MP3 = "mp3";
    public static final String WAV = "wav";
    public static final String MP4 = "mp4";
    public static final String WEBM = "webm";
    public static final String OGG = "ogg";

    /** write_file 支持的类型，顺序即工具 schema 中 enum 的顺序 */
    public static final List<String> WRITABLE_LIST =
            List.of(CSV, TXT, JSON, MD, XLSX, PDF, DOCX, PPTX, HTML);

    public static final String WRITABLE_HINT = "，支持的类型: " + String.join(", ", WRITABLE_LIST);

    public static final Map<String, String> WRITABLE_MIME = writableMime();

    private static Map<String, String> writableMime() {
        Map<String, String> map = new LinkedHashMap<>();
        map.put(CSV, FileMimeTypes.TEXT_CSV);
        map.put(TXT, FileMimeTypes.TEXT_PLAIN);
        map.put(JSON, FileMimeTypes.JSON);
        map.put(MD, FileMimeTypes.TEXT_MARKDOWN);
        map.put(XLSX, FileMimeTypes.XLSX);
        map.put(PDF, FileMimeTypes.PDF);
        map.put(DOCX, FileMimeTypes.DOCX);
        map.put(PPTX, FileMimeTypes.PPTX);
        map.put(HTML, FileMimeTypes.TEXT_HTML);
        return Map.copyOf(map);
    }

    private FileTypes() {
    }
}
