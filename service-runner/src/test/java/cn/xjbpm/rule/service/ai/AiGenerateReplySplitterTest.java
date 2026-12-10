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

package cn.xjbpm.rule.service.ai;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

/**
 * 流式正文 / JSON 代码块切分测试。
 */
class AiGenerateReplySplitterTest {

    @Test
    void splitsProseAndFenceAcrossChunks() {
        AiGenerateReplySplitter splitter = new AiGenerateReplySplitter();
        StringBuilder prose = new StringBuilder();
        String[] chunks = {"已为全部参数", "补充中文字段名。\n", "``", "`json\n", "{\"payload\":[{\"value\":\"a\"}],", " \"note\":\"ok\"}\n```"};

        for (String chunk : chunks) {
            prose.append(splitter.accept(chunk));
        }

        Assertions.assertEquals("已为全部参数补充中文字段名。\n", prose.toString());
        Assertions.assertEquals("{\"payload\":[{\"value\":\"a\"}], \"note\":\"ok\"}", AiGenerateReplySplitter.extractJson(splitter.raw()));
        Assertions.assertEquals(prose.toString(), splitter.prose());
    }

    @Test
    void keepsWholeTextWhenNoFence() {
        AiGenerateReplySplitter splitter = new AiGenerateReplySplitter();
        StringBuilder prose = new StringBuilder();
        prose.append(splitter.accept("没有结构化结果"));
        prose.append(splitter.accept("，请补充说明。"));
        prose.append(splitter.flush());

        Assertions.assertEquals("没有结构化结果，请补充说明。", prose.toString());
        Assertions.assertEquals("没有结构化结果，请补充说明。", splitter.prose());
        Assertions.assertNull(AiGenerateReplySplitter.extractJson(splitter.raw()));
    }

    @Test
    void extractsJsonWithoutFence() {
        String raw = "已新增 2 个参数。\n{\"payload\":[{\"value\":\"a\",\"label\":\"甲\"}],\"note\":\"ok\"}";
        Assertions.assertEquals("{\"payload\":[{\"value\":\"a\",\"label\":\"甲\"}],\"note\":\"ok\"}",
                AiGenerateReplySplitter.extractJson(raw));
    }

    @Test
    void extractsBareArrayWithoutFence() {
        Assertions.assertEquals("[{\"value\":\"a\"}]",
                AiGenerateReplySplitter.extractJson("结果如下：[{\"value\":\"a\"}] 请确认"));
    }

    @Test
    void ignoresBracesInsideStrings() {
        Assertions.assertEquals("{\"note\":\"含 } 括号\"}",
                AiGenerateReplySplitter.extractJson("说明 {\"note\":\"含 } 括号\"} 结束"));
    }

    @Test
    void returnsNullWhenFenceHasNoBody() {
        Assertions.assertNull(AiGenerateReplySplitter.extractJson("说明\n```json\n```"));
        Assertions.assertNull(AiGenerateReplySplitter.extractJson("  "));
        Assertions.assertNull(AiGenerateReplySplitter.extractJson(null));
        Assertions.assertNull(AiGenerateReplySplitter.extractJson("纯中文说明，没有任何结构"));
    }

    @Test
    void readsPayloadWhenNoteBreaksJson() {
        String broken = "{\"payload\":\"0 30 9 ? * MON-FRI\",\"note\":\"日字段用 ? 以满足\"日与周不能同时指定\"的约束\"}";
        Assertions.assertEquals("\"0 30 9 ? * MON-FRI\"", AiGenerateReplySplitter.memberLiteral(broken, "payload"));
    }

    @Test
    void readsObjectPayloadAndKeepsEscapes() {
        Assertions.assertEquals("{\"url\":\"/a\",\"body\":\"x\"}",
                AiGenerateReplySplitter.memberLiteral("{\"payload\":{\"url\":\"/a\",\"body\":\"x\"},\"note\":\"坏\"的\"说明\"}", "payload"));
        Assertions.assertEquals("\"a\\\"b\"",
                AiGenerateReplySplitter.memberLiteral("{\"payload\":\"a\\\"b\",\"note\":\"ok\"}", "payload"));
    }

    @Test
    void returnsNullWhenPayloadMissing() {
        Assertions.assertNull(AiGenerateReplySplitter.memberLiteral("{\"note\":\"ok\"}", "payload"));
        Assertions.assertNull(AiGenerateReplySplitter.memberLiteral(null, "payload"));
    }
}
