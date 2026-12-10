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

import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.util.Map;

/**
 * 纯文本文件写入器（CSV / TXT / JSON）
 */
@Component
public class TextFileWriter implements FileWriterStrategy {

    /** 注册表里的策略标识，csv/txt/json/md 共用这一个写入器 */
    public static final String FILE_TYPE = "text";

    @Override
    public byte[] write(Map<String, Object> content) throws Exception {
        Object text = content.get("text");
        if (text == null) {
            throw new IllegalArgumentException("纯文本文件必须提供 text 字段");
        }
        return text.toString().getBytes(StandardCharsets.UTF_8);
    }

    @Override
    public String supportedFileType() {
        return FILE_TYPE;
    }
}
