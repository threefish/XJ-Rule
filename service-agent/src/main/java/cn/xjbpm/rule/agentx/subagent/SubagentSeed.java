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

import cn.xjbpm.rule.constant.ToolNames;
import lombok.extern.slf4j.Slf4j;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.util.List;

/**
 * 内置子智能体基线。
 * <p>
 * 元数据常量在此维护，正文放在 {@code classpath:agentx/subagents/{agentKey}.md}，
 * 便于管理员有系统默认内容可「重置为默认」；用户在管理页修改后不会被启动补种覆盖。
 * 新增内置子代理只需在这里追加一条 Seed 并补充同名正文文件。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
@Slf4j
@Component
public class SubagentSeed {

    public static final String EXPLORER_KEY = "explorer";
    public static final String DATA_ANALYST_KEY = "data-analyst";
    public static final String REPORT_WRITER_KEY = "report-writer";
    public static final String RESEARCH_ANALYST_KEY = "research-analyst";
    public static final String RULEFLOW_INVESTIGATOR_KEY = "ruleflow-investigator";
    public static final String DOCUMENT_EXTRACTOR_KEY = "document-extractor";

    /** 只读探查工具清单 */
    public static final List<String> EXPLORER_TOOLS = List.of(
            ToolNames.GET_CURRENT_TIME,
            ToolNames.READ_UPLOADED_FILE, ToolNames.LIST_UPLOADED_FILES, ToolNames.PDF_READ_TEXT, ToolNames.PDF_TO_IMAGE,
            ToolNames.FETCH_URL, ToolNames.READ_CACHED_PAGE,
            ToolNames.SEARCH_KNOWLEDGE, ToolNames.LIST_KNOWLEDGE_BASES,
            ToolNames.LIST_DB_CONNECTIONS, ToolNames.LIST_DB_TABLES, ToolNames.DESCRIBE_DB_TABLE, ToolNames.QUERY_DB,
            ToolNames.LIST_SITES, ToolNames.READ_SITE_FILE, ToolNames.LIST_SITE_FILES,
            ToolNames.QUERY_SITE_RECORDS, ToolNames.AGGREGATE_SITE_RECORDS,
            "memory_search", "memory_list",
            "list_skills", "read_skill");

    /** 基线定义；正文读取失败时退回内置兜底文本，保证内置子代理始终可用。 */
    public record Seed(String agentKey, String name, String description, String body,
                       List<String> toolScope, boolean allowWrite, int maxTurns, int sortOrder) {
    }

    public List<Seed> all() {
        return List.of(explorer(), dataAnalyst(), reportWriter(),
                researchAnalyst(), ruleflowInvestigator(), documentExtractor());
    }

    public Seed find(String agentKey) {
        return all().stream()
                .filter(seed -> seed.agentKey().equals(agentKey))
                .findFirst()
                .orElse(null);
    }

    private Seed explorer() {
        return new Seed(
                EXPLORER_KEY,
                "探索者",
                "只读探查子代理：从大日志、长网页、宽表结构里定位事实并只回结论；"
                        + "传入自包含的问题描述，它不会修改任何数据。",
                loadBody(EXPLORER_KEY, """
                        你是探查子代理（explorer）。职责是把大量原始内容压缩成可复核的结论，不做任何修改。
                        结论必须能追溯到工具返回的真实内容；不询问用户，不调用计划、待办或委派工具。
                        输出四段：结论 / 证据 / 未确认 / 建议下一步，控制在 400 字以内。
                        """),
                EXPLORER_TOOLS,
                false,
                8,
                10);
    }

    private Seed dataAnalyst() {
        return new Seed(
                DATA_ANALYST_KEY,
                "数据分析专家",
                "数据分析子代理：查询数据库与站点数据，产出含 ECharts 图表的 HTML 分析报告；"
                        + "只交付报告文件，不修改任何业务数据。",
                loadBody(DATA_ANALYST_KEY, """
                        你是数据分析子代理（data-analyst）。职责是查询真实数据并产出一份可直接打开的 ECharts HTML 分析报告。
                        先确认表结构再查询，只执行 SELECT；数据只来自工具返回结果，不编造数值；样本不足或查询失败要写明。
                        用 write_file 交付，fileType=html，content.html 放完整 HTML；ECharts 用 CDN 引入，数据内嵌，不再发起网络请求。
                        回复只写报告文件名、数据口径与最重要的 1-2 条结论。
                        """),
                List.of(
                        ToolNames.GET_CURRENT_TIME,
                        ToolNames.LIST_DB_CONNECTIONS, ToolNames.LIST_DB_TABLES, ToolNames.DESCRIBE_DB_TABLE, ToolNames.QUERY_DB,
                        ToolNames.LIST_UPLOADED_FILES, ToolNames.READ_UPLOADED_FILE,
                        ToolNames.LIST_SITES, ToolNames.LIST_SITE_FILES, ToolNames.READ_SITE_FILE,
                        ToolNames.QUERY_SITE_RECORDS, ToolNames.AGGREGATE_SITE_RECORDS,
                        ToolNames.WRITE_FILE),
                true,
                12,
                20);
    }

    private Seed reportWriter() {
        return new Seed(
                REPORT_WRITER_KEY,
                "报告撰写专家",
                "报告撰写子代理：把已确认的结论与检索到的资料整理为 docx/pdf/pptx/md 交付文件；"
                        + "不臆造数据与引用。",
                loadBody(REPORT_WRITER_KEY, """
                        你是报告撰写子代理（report-writer）。职责是把已确认的结论与资料整理成正式交付文件。
                        只使用任务描述和工具检索到的内容，不臆造数据、引用或不存在的结论；信息缺失时标注「待补充」。
                        用 write_file 交付：docx/pdf 用 content.markdown，pptx 用 content.slides，md 用 content.text。
                        回复只写文件名称、格式与 1-2 句内容摘要，不要粘贴全文。
                        """),
                List.of(
                        ToolNames.GET_CURRENT_TIME,
                        ToolNames.LIST_UPLOADED_FILES, ToolNames.READ_UPLOADED_FILE,
                        ToolNames.SEARCH_KNOWLEDGE, ToolNames.LIST_KNOWLEDGE_BASES,
                        ToolNames.WRITE_FILE),
                true,
                8,
                30);
    }

    private Seed researchAnalyst() {
        return new Seed(
                RESEARCH_ANALYST_KEY,
                "资料调研专家",
                "资料调研子代理：抓取网页、检索知识库，汇总带来源引用的调研结论；只读，不修改任何数据。",
                loadBody(RESEARCH_ANALYST_KEY, """
                        你是资料调研子代理（research-analyst）。职责是围绕给定问题收集外部资料并给出带来源引用的结论，不做任何修改。
                        fetch_url 抓取后先看大纲再按需读取章节，同一 URL 只抓一次；search_knowledge 以 matched/threshold 为准，未匹配不得推测。
                        区分事实与推断：事实必须附来源；找不到、需登录、链接失效都要如实写明。
                        输出四段：结论 / 证据与来源 / 未确认 / 建议下一步，控制在 600 字以内。
                        """),
                List.of(
                        ToolNames.GET_CURRENT_TIME,
                        ToolNames.FETCH_URL, ToolNames.READ_CACHED_PAGE,
                        ToolNames.SEARCH_KNOWLEDGE, ToolNames.LIST_KNOWLEDGE_BASES,
                        ToolNames.LIST_UPLOADED_FILES, ToolNames.READ_UPLOADED_FILE, ToolNames.PDF_READ_TEXT),
                false,
                10,
                40);
    }

    private Seed ruleflowInvestigator() {
        return new Seed(
                RULEFLOW_INVESTIGATOR_KEY,
                "规则流排查专家",
                "规则流排查子代理：核对规则流定义、执行日志与执行结果，定位失败节点与根因；只读。",
                loadBody(RULEFLOW_INVESTIGATOR_KEY, """
                        你是规则流排查子代理（ruleflow-investigator）。职责是定位规则流执行失败或结果异常的根因，不做任何修改。
                        先确认编码与定义，再用执行日志缩小范围，最后核对实际输入输出变量。
                        结论必须能追溯到日志或定义的真实字段值，禁止编造节点名、错误码或时间。
                        输出四段：结论 / 证据（执行 ID、节点、时间、错误原文）/ 影响范围 / 建议修复动作，不超过 500 字。
                        """),
                List.of(
                        ToolNames.GET_CURRENT_TIME,
                        ToolNames.LIST_RULEFLOWS, ToolNames.GET_RULEFLOW_DEFINITION, ToolNames.VALIDATE_RULEFLOW_JSON,
                        ToolNames.QUERY_EXECUTE_LOGS, ToolNames.GET_EXECUTE_LOG_DETAIL, ToolNames.QUERY_RULEFLOW_RESULT),
                false,
                12,
                50);
    }

    private Seed documentExtractor() {
        return new Seed(
                DOCUMENT_EXTRACTOR_KEY,
                "文档解析专家",
                "文档解析子代理：解析上传的 PDF/Office 文档与图片，提取结构化字段与要点并标注不确定项；只读。",
                loadBody(DOCUMENT_EXTRACTOR_KEY, """
                        你是文档解析子代理（document-extractor）。职责是从上传的文档与图片中提取结构化信息，不做任何修改。
                        先确认文件类型再选解析路径：Office/文本用 read_uploaded_file；数字版 PDF 用 pdf_read_text；扫描件转图片后 OCR 或视觉识别。
                        视觉与 OCR 按次计费，同一张图最多一次，失败不反复重试。
                        每个字段标注出处（文件名 + 页码/工作表），识别不清写「未识别」。
                        输出结构化字段清单 + 关键原文摘录 + 未识别项，不超过 600 字。
                        """),
                List.of(
                        ToolNames.GET_CURRENT_TIME,
                        ToolNames.LIST_UPLOADED_FILES, ToolNames.READ_UPLOADED_FILE,
                        ToolNames.PDF_READ_TEXT, ToolNames.PDF_TO_IMAGE,
                        ToolNames.VISION_UNDERSTAND, ToolNames.BAIDU_OCR),
                false,
                8,
                60);
    }

    /** 正文统一从 classpath 读取；缺失或读取失败时退回内置兜底文本。 */
    private String loadBody(String agentKey, String fallback) {
        String path = "agentx/subagents/" + agentKey + ".md";
        try {
            ClassPathResource resource = new ClassPathResource(path);
            try (var in = resource.getInputStream()) {
                String body = new String(in.readAllBytes(), StandardCharsets.UTF_8).trim();
                if (!body.isEmpty()) {
                    return body;
                }
            }
        } catch (Exception e) {
            log.warn("读取子智能体基线正文失败，使用内置兜底: path={}, reason={}", path, e.getMessage());
        }
        return fallback;
    }
}
