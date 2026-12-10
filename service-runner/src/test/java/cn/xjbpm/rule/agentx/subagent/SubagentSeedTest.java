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
package cn.xjbpm.rule.agentx.subagent;

import org.junit.jupiter.api.Test;

import java.util.HashSet;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 内置子智能体基线：内置标识唯一、正文已落到 classpath、工具范围不包含被排除项，
 * 写权限只授予负责交付文件的子代理。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
class SubagentSeedTest {

    private final SubagentSeed seed = new SubagentSeed();

    @Test
    void seedsCoverSixBuiltinsWithUniqueKeysAndOrder() {
        List<SubagentSeed.Seed> seeds = seed.all();

        assertEquals(6, seeds.size());
        assertEquals(Set.of("explorer", "data-analyst", "report-writer",
                        "research-analyst", "ruleflow-investigator", "document-extractor"),
                new HashSet<>(seeds.stream().map(SubagentSeed.Seed::agentKey).toList()));
        assertEquals(6, seeds.stream().map(SubagentSeed.Seed::sortOrder).distinct().count());
    }

    @Test
    void seedFieldsAreUsableAndBodiesLoadedFromClasspath() {
        for (SubagentSeed.Seed item : seed.all()) {
            assertNotNull(item.name(), item.agentKey());
            assertFalse(item.name().isBlank(), item.agentKey());
            assertFalse(item.description().isBlank(), item.agentKey());
            assertFalse(item.body().isBlank(), item.agentKey());
            assertFalse(item.toolScope().isEmpty(), item.agentKey());
            assertTrue(item.maxTurns() >= 1 && item.maxTurns() <= 20, item.agentKey());
        }
    }

    @Test
    void toolScopesNeverContainExcludedTools() {
        for (SubagentSeed.Seed item : seed.all()) {
            for (String tool : item.toolScope()) {
                assertFalse(SubagentToolPolicy.excluded(tool),
                        item.agentKey() + " 不应包含被排除工具 " + tool);
            }
        }
    }

    @Test
    void fileDeliverableSeedsHoldArtifactToolsAndWritePermission() {
        SubagentSeed.Seed analyst = seed.find("data-analyst");
        assertNotNull(analyst);
        assertTrue(analyst.allowWrite());
        assertTrue(analyst.toolScope().contains("write_file"));
        assertTrue(analyst.toolScope().contains("query_db"));
        assertTrue(analyst.toolScope().contains("aggregate_site_records"));
        assertTrue(analyst.body().toLowerCase().contains("echarts"));

        SubagentSeed.Seed writer = seed.find("report-writer");
        assertNotNull(writer);
        assertTrue(writer.allowWrite());
        assertTrue(writer.toolScope().contains("write_file"));
    }

    @Test
    void readOnlySeedsDoNotHoldWriteTools() {
        for (String key : List.of("research-analyst", "ruleflow-investigator", "document-extractor")) {
            SubagentSeed.Seed item = seed.find(key);
            assertNotNull(item);
            assertFalse(item.allowWrite(), key);
            assertFalse(item.toolScope().contains("write_file"), key);
            assertFalse(item.toolScope().contains("download_file"), key);
        }
    }
}
