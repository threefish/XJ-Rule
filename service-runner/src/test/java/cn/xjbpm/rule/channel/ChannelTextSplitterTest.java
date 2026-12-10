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

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 长文本分段的三条硬约束：不超限、不切断代码围栏、不切断代理对。
 * <p>
 * IM 消息发出去收不回来，也没有「编辑已发消息」的能力，所以切坏的代码块会永久留在聊天记录里。
 */
class ChannelTextSplitterTest {

    private static final String FENCE = "```";

    @Test
    void splitsLongMarkdownByParagraphAndKeepsEveryFenceClosed() {
        String body = "回答如下。\n\n前言段落。\n\n" + codeBlock(20) + "\n\n结尾段落。\n\n" + codeBlock(20);
        List<String> parts = ChannelTextSplitter.split(body, 600);

        assertThat(parts).hasSizeGreaterThan(1);
        // 每一段自己就是一段合法 markdown：围栏成对
        parts.forEach(part -> assertThat(countFences(part) % 2).isZero());
        parts.forEach(part -> assertThat(part.length()).isLessThanOrEqualTo(600));
        // 代码块整体落在同一段里，不会被拆成「前半截有 ```、后半截没有」
        assertThat(parts).anyMatch(part -> part.contains("```java") && part.endsWith("```"));
    }

    @Test
    void closesUnterminatedFenceInsideOnePart() {
        // 模型漏写了闭合围栏：分段必须替它补上，否则整段渲染成裸文本
        String text = "说明。\n\n```java\n" + "int a = 1;\n".repeat(8) + "\n\n后续说明。";
        List<String> parts = ChannelTextSplitter.split(text, 300);

        assertThat(parts).hasSizeGreaterThan(1);
        parts.forEach(part -> assertThat(countFences(part) % 2).isZero());
        assertThat(parts).anyMatch(part -> part.endsWith("```"));
    }

    @Test
    void splitsByBytesBecauseOneChineseCharacterIsThreeBytes() {
        String text = "企微对超长消息直接拒绝而不是截断。".repeat(120);
        int maxBytes = 800;
        List<String> parts = ChannelTextSplitter.splitBytes(text, maxBytes);

        assertThat(parts).hasSizeGreaterThan(1);
        parts.forEach(part -> assertThat(part.getBytes(StandardCharsets.UTF_8).length).isLessThanOrEqualTo(maxBytes));
        assertThat(String.join("", parts)).isEqualTo(text);
    }

    @Test
    void neverSplitsSurrogatePairWhenCuttingByBytes() {
        String text = "🙂".repeat(120);
        List<String> parts = ChannelTextSplitter.splitBytes(text, 300);

        assertThat(parts).hasSizeGreaterThan(1);
        parts.forEach(part -> {
            assertThat(part.getBytes(StandardCharsets.UTF_8).length).isLessThanOrEqualTo(300);
            // 半个代理对会让整条消息变成非法 UTF-8，服务端直接丢弃
            assertThat(part.codePoints().noneMatch(cp -> cp >= 0xD800 && cp <= 0xDFFF)).isTrue();
            assertThat(new String(part.getBytes(StandardCharsets.UTF_8), StandardCharsets.UTF_8)).isEqualTo(part);
        });
        assertThat(String.join("", parts)).isEqualTo(text);
    }

    @Test
    void blankInputProducesNoParts() {
        assertThat(ChannelTextSplitter.split(null, 100)).isEmpty();
        assertThat(ChannelTextSplitter.splitBytes("   ", 100)).isEmpty();
        assertThat(ChannelTextSplitter.wrapPlain("", 100)).isEmpty();
    }

    @Test
    void hardCutsSingleOversizedParagraphInsteadOfLettingItOverflow() {
        String text = "很长的一行".repeat(300);
        List<String> parts = ChannelTextSplitter.split(text, 500);

        assertThat(parts).hasSizeGreaterThan(1);
        parts.forEach(part -> assertThat(part.length()).isLessThanOrEqualTo(500));
        assertThat(String.join("", parts)).isEqualTo(text);
    }

    @Test
    void wrapPlainBreaksAtSentenceEndAndKeepsEveryLineInBudget() {
        StringBuilder text = new StringBuilder();
        for (int i = 0; i < 40; i++) {
            text.append("第").append(i).append("条命令执行成功。");
        }
        List<String> parts = ChannelTextSplitter.wrapPlain(text.toString(), 120);

        assertThat(parts).hasSizeGreaterThan(1);
        parts.forEach(part -> assertThat(part.length()).isLessThanOrEqualTo(120));
        // 软换行只断不开重排版：原文拼回去必须一字不差
        assertThat(String.join("", parts)).isEqualTo(text.toString());
        parts.forEach(part -> assertThat(part).endsWith("。"));
    }

    @Test
    void wrapPlainHardCutsWhenThereIsNoBreakPoint() {
        String text = "a".repeat(500);
        List<String> parts = ChannelTextSplitter.wrapPlain(text, 120);

        assertThat(parts).hasSizeGreaterThan(1);
        parts.forEach(part -> assertThat(part.length()).isLessThanOrEqualTo(120));
        assertThat(String.join("", parts)).isEqualTo(text);
    }

    private static String codeBlock(int lines) {
        StringBuilder builder = new StringBuilder("```java\n");
        for (int i = 0; i < lines; i++) {
            builder.append("int value").append(i).append(" = ").append(i).append(";\n");
        }
        return builder.append("```").toString();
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
}
