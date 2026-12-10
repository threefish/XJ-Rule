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

package cn.xjbpm.rule.channel;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/**
 * 长文本分段：按段落与换行切，绝不切在句子中间或代码块中间。
 * <p>
 * IM 消息发出去收不回来，收尾后也没有「编辑消息」的能力，
 * 所以一段被切坏的股票代码块会永久留在那里。这里保证每一段的代码围栏都是闭合的。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
public final class ChannelTextSplitter {

    private static final String FENCE = "```";

    private ChannelTextSplitter() {
    }

    /**
     * 按字符上限分段。
     */
    public static List<String> split(String text, int maxChars) {
        return chunk(text, maxChars, false);
    }

    /**
     * 按 UTF-8 字节上限分段。
     * <p>
     * IM 的长度限制多数按字节计（企微 markdown 就是），而一个汉字占三个字节，
     * 按字符数放行会让整条消息被服务端直接拒绝——表现为「回复发不出去」而不是「被截断」。
     */
    public static List<String> splitBytes(String text, int maxBytes) {
        return chunk(text, maxBytes, true);
    }

    private static List<String> chunk(String text, int maxLen, boolean byBytes) {
        List<String> parts = new ArrayList<>();
        if (text == null || text.isBlank()) {
            return parts;
        }
        // 补闭合围栏本身也占长度，先留出余量，避免「恰好到上限、再补围栏就超限」。
        // 这里不能给下限：上限是调用方按通道硬限给的，反过来把它放大就等于让那个硬限形同虚设
        int limit = Math.max(1, maxLen - FENCE.length() - 2);
        String[] paragraphs = text.split("\n\s*\n");
        StringBuilder buffer = new StringBuilder();
        int openFences = 0;
        for (String paragraph : paragraphs) {
            int fences = countFences(paragraph);
            String piece = paragraph.strip();
            if (piece.isEmpty()) {
                continue;
            }
            if (exceeds(buffer, piece, limit, byBytes)) {
                flush(parts, buffer);
                buffer.setLength(0);
                openFences = 0;
            }
            if (buffer.length() > 0) {
                buffer.append("\n\n");
            }
            buffer.append(piece);
            openFences += fences;
            if (size(buffer.toString(), byBytes) >= limit || openFences % 2 != 0) {
                // 段内代码围栏还没闭合，就地补一个闭合围栏，下一段重新开一段，
                // 避免出现「前半截有 ```、后半截没有」的坏渲染
                String closed = closeOpenFence(buffer.toString(), openFences);
                parts.add(closed);
                buffer.setLength(0);
                openFences = 0;
            }
        }
        if (buffer.length() > 0) {
            parts.add(closeOpenFence(buffer.toString(), openFences));
        }
        return hardCutOverflow(parts, limit, byBytes);
    }

    private static int size(String value, boolean byBytes) {
        return byBytes ? value.getBytes(StandardCharsets.UTF_8).length : value.length();
    }

    /**
     * 纯文本软换行：优先在句末与空白处断开，实在没有就硬切。
     * <p>
     * 与 {@link #split} 用途不同：提问与审批这类提示要求原样呈现（编号、命令内容都不能被
     * 重新排版），只需要保证不超限，因此按字符数切、不碰段落结构。
     *
     * @param text   原文
     * @param maxLen 每段上限（字符）
     * @return 分段结果，text 为空时返回空列表
     */
    public static List<String> wrapPlain(String text, int maxLen) {
        List<String> parts = new ArrayList<>();
        if (text == null || text.isBlank()) {
            return parts;
        }
        int limit = Math.max(50, maxLen);
        String remaining = text.strip();
        while (remaining.length() > limit) {
            int cut = breakPoint(remaining.substring(0, limit));
            parts.add(remaining.substring(0, cut).strip());
            remaining = remaining.substring(cut).strip();
        }
        if (!remaining.isBlank()) {
            parts.add(remaining);
        }
        return parts;
    }

    /**
     * 在预算内找最后一个可断位置：换行 > 中文句末 > 空白，都没有就按预算硬切。
     */
    private static int breakPoint(String window) {
        int cut = window.lastIndexOf('\n');
        if (cut > window.length() / 2) {
            return cut + 1;
        }
        for (char mark : new char[]{'。', '！', '？', '；', '.'}) {
            int at = window.lastIndexOf(mark);
            if (at > window.length() / 2) {
                return at + 1;
            }
        }
        int space = window.lastIndexOf(' ');
        return space > window.length() / 2 ? space + 1 : window.length();
    }

    private static boolean exceeds(StringBuilder buffer, String piece, int limit, boolean byBytes) {
        return size(buffer + "\n\n" + piece, byBytes) > limit;
    }

    private static void flush(List<String> parts, StringBuilder buffer) {
        if (buffer.length() > 0) {
            parts.add(buffer.toString());
        }
    }

    private static int countFences(String text) {
        int count = 0;
        int index = text.indexOf(FENCE);
        while (index >= 0) {
            count++;
            index = text.indexOf(FENCE, index + FENCE.length());
        }
        return count;
    }

    private static String closeOpenFence(String chunk, int openFences) {
        if (openFences % 2 == 0) {
            return chunk;
        }
        return chunk.endsWith("\n") ? chunk + FENCE : chunk + "\n" + FENCE;
    }

    /**
     * 兜底：单个超长段落（没有换行的一整块）仍然按行、再按上限切开，保证不会超限。
     * 按字节计时逐码点累加，不能把 emoji 这类代理对从中间切开。
     */
    private static List<String> hardCutOverflow(List<String> parts, int limit, boolean byBytes) {
        List<String> result = new ArrayList<>(parts.size());
        for (String part : parts) {
            if (size(part, byBytes) <= limit) {
                result.add(part);
                continue;
            }
            int start = 0;
            while (start < part.length()) {
                int end = byBytes ? byteBound(part, start, limit) : Math.min(start + limit, part.length());
                if (end < part.length()) {
                    int newline = part.lastIndexOf('\n', end);
                    if (newline > start && size(part.substring(start, newline), byBytes) >= limit / 2) {
                        end = newline + 1;
                    }
                }
                result.add(part.substring(start, end));
                start = end;
            }
        }
        return result;
    }

    /**
     * 从 start 起最多还能放 maxBytes 个字节的位置（按码点推进）
     */
    private static int byteBound(String part, int start, int maxBytes) {
        int used = 0;
        int index = start;
        while (index < part.length()) {
            int codePoint = part.codePointAt(index);
            int width = Character.charCount(codePoint);
            int bytes = utf8Bytes(codePoint);
            if (used + bytes > maxBytes) {
                break;
            }
            used += bytes;
            index += width;
        }
        return index == start ? Math.min(start + Character.charCount(part.codePointAt(start)), part.length()) : index;
    }

    /**
     * 单个码点的 UTF-8 字节数
     */
    private static int utf8Bytes(int codePoint) {
        if (codePoint < 0x80) {
            return 1;
        }
        if (codePoint < 0x800) {
            return 2;
        }
        if (codePoint < 0x10000) {
            return 3;
        }
        return 4;
    }
}
