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

package cn.xjbpm.rule.service.knowledge;

import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.List;

/**
 * 文本分块服务
 * <p>
 * 按固定字符数分块，支持重叠（overlap），保证上下文连贯。
 * 优先在段落/句子边界处切分。
 */
@Slf4j
@Service
public class TextChunkingService {

    private static final int MAX_CHUNKS = 10000;

    /**
     * 对文本进行分块
     *
     * @param text      原始文本
     * @param chunkSize 每块最大字符数
     * @param overlap   相邻块重叠字符数
     * @return 分块列表
     */
    public List<String> chunk(String text, int chunkSize, int overlap) {
        if (text == null || text.isBlank()) {
            return List.of();
        }

        text = normalizeWhitespace(text);

        if (text.length() <= chunkSize) {
            return List.of(text.trim());
        }

        if (overlap >= chunkSize) {
            overlap = chunkSize / 2;
        }

        List<String> chunks = new ArrayList<>();
        int pos = 0;

        while (pos < text.length() && chunks.size() < MAX_CHUNKS) {
            int remaining = text.length() - pos;

            if (remaining <= chunkSize) {
                String last = text.substring(pos).trim();
                if (!last.isEmpty()) {
                    chunks.add(last);
                }
                break;
            }

            int idealEnd = pos + chunkSize;
            int searchFrom = pos + chunkSize / 2;
            int end = findNaturalBoundary(text, searchFrom, idealEnd);

            if (end <= pos) {
                end = idealEnd;
            }

            String chunk = text.substring(pos, end).trim();
            if (!chunk.isEmpty()) {
                chunks.add(chunk);
            }

            pos = end - overlap;
            if (pos <= 0 || pos >= text.length()) {
                break;
            }
        }

        log.info("文本分块完成: 原文 {} 字符, 分为 {} 块 (chunkSize={}, overlap={})",
                text.length(), chunks.size(), chunkSize, overlap);
        return chunks;
    }

    /**
     * 在 [searchStart, searchEnd] 范围内寻找自然切分点（段落 > 句子 > 逗号）
     * 返回切分点位置（切分点之前的内容属于当前块）。
     * 如果找不到自然边界，返回 searchEnd。
     */
    private int findNaturalBoundary(String text, int searchStart, int searchEnd) {
        if (searchStart >= text.length()) {
            return searchEnd;
        }
        if (searchEnd > text.length()) {
            searchEnd = text.length();
        }
        if (searchStart >= searchEnd) {
            return searchEnd;
        }

        int bestPos = -1;

        for (int i = searchEnd - 1; i >= searchStart; i--) {
            char c = text.charAt(i);

            if (c == '\n' && i + 1 < text.length() && text.charAt(i + 1) == '\n') {
                return i + 2;
            }

            if (c == '\n' && bestPos < 0) {
                bestPos = i + 1;
            }

            if ((c == '。' || c == '！' || c == '？' || c == '.' || c == '!' || c == '?') && bestPos < 0) {
                bestPos = i + 1;
            }

            if ((c == '，' || c == '；' || c == ',' || c == ';') && bestPos < 0) {
                bestPos = i + 1;
            }
        }

        return bestPos > 0 ? bestPos : searchEnd;
    }

    private String normalizeWhitespace(String text) {
        return text.replace("\r\n", "\n").replace("\r", "\n");
    }
}
