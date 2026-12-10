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

import java.util.Map;

/**
 * 文件写入策略接口
 * <p>
 * 每种文件格式对应一个实现，将结构化内容转换为字节数组。
 */
public interface FileWriterStrategy {

    /**
     * 将结构化内容写入字节数组
     *
     * @param content 结构化内容（不同格式有不同的字段约定）
     * @return 生成的文件字节
     * @throws Exception 写入异常
     */
    byte[] write(Map<String, Object> content) throws Exception;

    /**
     * 该策略支持的文件类型标识
     */
    String supportedFileType();
}
