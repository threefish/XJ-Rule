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
package cn.xjbpm.rule.agentx.tools.platform;

import cn.xjbpm.rule.agentx.kernel.AgentXTool;
import cn.xjbpm.rule.agentx.kernel.AgentXToolContext;
import cn.xjbpm.rule.agentx.knowledge.AgentXKnowledgeCitations;
import cn.xjbpm.rule.constant.FileTypes;
import cn.xjbpm.rule.constant.ToolNames;
import cn.xjbpm.rule.mcp.tool.BaiduOcrToolHandler;
import cn.xjbpm.rule.mcp.tool.CachedPageToolHandler;
import cn.xjbpm.rule.mcp.tool.ChatFileToolHandler;
import cn.xjbpm.rule.mcp.tool.DbToolHandler;
import cn.xjbpm.rule.mcp.tool.FetchUrlToolHandler;
import cn.xjbpm.rule.mcp.tool.ModelAsToolHandler;
import cn.xjbpm.rule.mcp.tool.PdfToolHandler;
import cn.xjbpm.rule.mcp.tool.SearchKnowledgeToolHandler;
import cn.xjbpm.rule.properties.KnowledgeProperties;
import cn.xjbpm.rule.service.DbConnectionService;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.agentscope.core.tool.Toolkit;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;

/**
 * 平台工具目录：文件/PDF、网页、视觉/OCR、知识库、数据库查询与写入。
 * <p>
 * 业务逻辑全部复用现有处理器，这里只做三件事：声明只读属性、提供输入 schema、
 * 把处理器结果转成文本。数据库写与 DDL 声明为强制审批工具。
 * 数据库工具仅在当前用户存在可用数据源时注册。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class AgentXPlatformToolCatalog {

    /** 以下处理器由 McpServerConfig 提供，rule.mcp.enabled=false 时不存在，按需取。 */
    private final ObjectProvider<ChatFileToolHandler> chatFileToolHandler;
    private final ObjectProvider<FetchUrlToolHandler> fetchUrlToolHandler;
    private final ObjectProvider<CachedPageToolHandler> cachedPageToolHandler;
    private final PdfToolHandler pdfToolHandler;
    private final ModelAsToolHandler modelAsToolHandler;
    private final BaiduOcrToolHandler baiduOcrToolHandler;
    private final DbToolHandler dbToolHandler;
    private final DbConnectionService dbConnectionService;
    private final ObjectProvider<SearchKnowledgeToolHandler> knowledgeToolHandler;
    private final KnowledgeProperties knowledgeProperties;
    private final ObjectMapper objectMapper;

    /** 工具结果里给模型的引用规则；编号由 {@link AgentXKnowledgeCitations} 在轮次内保证稳定。 */
    private static final String CITATION_RULE =
            "引用规则：documents[].citationIndex 是该文档在本轮对话中的固定编号。"
                    + "正文使用了某个文档的内容时，必须在该句或该段末尾紧跟 [编号]，"
                    + "例如 [1]；同时使用多篇写 [1][3]。只允许引用 documents 里出现过的编号，不得编造编号。"
                    + "未使用文档内容时不要标注。不要在正文里重复文档名、知识库名或切分信息。"
                    + "时效规则：uploadedAt 是入库时间，updatedAt 是内容最近更新时间，ageDays 是距今天数。"
                    + "作答前核对文档时间与片段中出现的日期、版本号；对政策、价格、版本、流程等时效敏感的结论，"
                    + "若 ageDays 偏大或片段日期明显滞后，必须提醒用户内容可能已过时、建议核实最新资料，"
                    + "不得把旧内容当作当前结论。多篇文档冲突时优先采用 updatedAt 较新的依据，并说明差异。";

    public void register(Toolkit toolkit, AgentXToolContext context) {
        registerFileTools(toolkit, context);
        registerWebTools(toolkit, context);
        registerVisionTools(toolkit, context);
        registerKnowledgeTools(toolkit, context);
        registerDbTools(toolkit, context);
    }

    private void registerFileTools(Toolkit toolkit, AgentXToolContext context) {
        ChatFileToolHandler fileHandler = chatFileToolHandler.getIfAvailable();
        if (fileHandler != null) {
            registerUploadedFileTools(toolkit, context, fileHandler);
        }
        registerPdfTools(toolkit, context);
    }

    private void registerUploadedFileTools(Toolkit toolkit, AgentXToolContext context,
                                           ChatFileToolHandler fileHandler) {
        toolkit.registerAgentTool(readOnly(ToolNames.READ_UPLOADED_FILE,
                "读取当前会话中已上传文件的内容（txt/csv/json/md/docx/xlsx/pptx）。"
                        + "PDF 用 pdf_read_text（数字版）或 pdf_to_image（扫描版）；图片不返回二进制，需要视觉信息时用 vision_understand 传 fileId。",
                schema(props(
                        "fileId", prop("integer", "文件 ID，来自会话附件或工具返回")),
                        List.of("fileId")),
                context, input -> AgentXMcpBridge.call(fileHandler::readUploadedFile, input)));

        toolkit.registerAgentTool(readOnly(ToolNames.LIST_UPLOADED_FILES,
                "列出当前会话的文件（ID、名称、类型、大小）；传 fileId 时返回单个文件详情。",
                schema(props(
                        "fileId", prop("integer", "可选，查看单个文件")),
                        List.of()),
                context, input -> AgentXMcpBridge.call(fileHandler::listUploadedFiles, input)));
    }

    private void registerPdfTools(Toolkit toolkit, AgentXToolContext context) {
        toolkit.registerAgentTool(readOnly(ToolNames.PDF_TO_IMAGE,
                "把会话中的 PDF 逐页渲染为图片附件，返回每页的 fileId 与下载地址，可直接传给 baidu_ocr 或 vision_understand。"
                        + "只读取文字时优先 pdf_read_text；单次最多 10 页。",
                schema(props(
                        "fileId", prop("integer", "PDF 文件 ID"),
                        "pages", prop("string", "页码，如 1-3,5；不传则从第 1 页起"),
                        "dpi", prop("integer", "渲染分辨率 72-300，默认 150"),
                        "format", enumProp("string", List.of(FileTypes.JPG, FileTypes.PNG), "图片格式，默认 jpg")),
                        List.of("fileId")),
                context, input -> AgentXMcpBridge.call(pdfToolHandler::pdfToImage, input)));

        toolkit.registerAgentTool(readOnly(ToolNames.PDF_READ_TEXT,
                "提取数字版 PDF 的按页文字。返回 empty=true 表示扫描版，改用 pdf_to_image + OCR/视觉；单次最多 50 页。",
                schema(props(
                        "fileId", prop("integer", "PDF 文件 ID"),
                        "pages", prop("string", "页码，如 1-3,5；不传则全部"),
                        "maxChars", prop("integer", "返回字符上限 1000-50000，默认 20000")),
                        List.of("fileId")),
                context, input -> AgentXMcpBridge.call(pdfToolHandler::pdfReadText, input)));
    }

    private void registerWebTools(Toolkit toolkit, AgentXToolContext context) {
        FetchUrlToolHandler fetchHandler = fetchUrlToolHandler.getIfAvailable();
        CachedPageToolHandler cachedHandler = cachedPageToolHandler.getIfAvailable();
        if (fetchHandler == null || cachedHandler == null) {
            log.debug("网页缓存服务未启用，跳过 fetch_url/read_cached_page");
            return;
        }
        toolkit.registerAgentTool(readOnly(ToolNames.FETCH_URL,
                "抓取网页并转成 Markdown 缓存。只返回元数据、标题大纲和开头片段，全文用 read_cached_page 按需读取，不要重复抓同一 URL。",
                schema(props(
                        "url", prop("string", "必须以 http:// 或 https:// 开头"),
                        "extractMode", enumProp("string", List.of("markdown", "text", "html"), "提取模式，默认 markdown"),
                        "maxLength", prop("integer", "开头片段最大字符数，默认 2000"),
                        "forceRefresh", prop("boolean", "忽略缓存强制重抓，默认 false"),
                        "headers", prop("object", "自定义请求头")),
                        List.of("url")),
                context, input -> AgentXMcpBridge.call(fetchHandler::fetchUrl, input)));

        toolkit.registerAgentTool(readOnly(ToolNames.READ_CACHED_PAGE,
                "读取 fetch_url 缓存全文：offset+maxLength 分页，或 heading 按大纲标题读取章节。",
                schema(props(
                        "cacheId", prop("string", "来自 fetch_url 返回值"),
                        "offset", prop("integer", "起始字符偏移，默认 0"),
                        "maxLength", prop("integer", "最大字符数，默认 8000"),
                        "heading", prop("string", "章节标题；传入后忽略 offset")),
                        List.of("cacheId")),
                context, input -> AgentXMcpBridge.call(cachedHandler::readCachedPage, input)));
    }

    private void registerVisionTools(Toolkit toolkit, AgentXToolContext context) {
        toolkit.registerAgentTool(readOnly(ToolNames.VISION_UNDERSTAND,
                "用视觉模型理解图片内容（按次计费）。仅在必须依赖图中视觉信息时调用；图片优先传 fileId，同一张图一次回答最多调用一次，失败不要反复重试。",
                schema(props(
                        "fileId", prop("integer", "会话图片附件 ID，推荐，与 imageUrl/imageData 三选一"),
                        "imageUrl", prop("string", "图片 URL"),
                        "imageData", prop("string", "base64 或 data URI，仅无 fileId/URL 时使用"),
                        "question", prop("string", "关于图片的问题，缺省描述图片")),
                        List.of()),
                context, input -> AgentXMcpBridge.call(modelAsToolHandler::visionUnderstand, input)));

        toolkit.registerAgentTool(readOnly(ToolNames.BAIDU_OCR,
                "用百度 OCR 识别图片文字与卡证票据，返回 fullText 与结构化 fields（按次计费）。"
                        + "图片优先传 fileId；ocrType 支持 general_basic/accurate_basic/idcard/bankcard/vat_invoice/business_license/driving_license/vehicle_license。",
                schema(props(
                        "fileId", prop("integer", "会话图片附件 ID，推荐"),
                        "imageUrl", prop("string", "公网图片 URL"),
                        "imageBase64", prop("string", "base64 或 data URI，仅无 fileId/URL 时使用"),
                        "credentialId", prop("string", "百度 OCR 凭据 ID；只有一个凭据时自动使用"),
                        "ocrType", enumProp("string", List.of("general_basic", "accurate_basic", "idcard",
                                "bankcard", "vat_invoice", "business_license", "driving_license",
                                "vehicle_license"), "识别类型，默认 general_basic"),
                        "side", enumProp("string", List.of("front", "back"), "证件正反面，默认 front"),
                        "languageType", prop("string", "文字语种，默认 CHN_ENG"),
                        "detectDirection", prop("boolean", "检测图片方向，默认 true"),
                        "detectLanguage", prop("boolean", "检测语种，默认 false")),
                        List.of()),
                context, input -> AgentXMcpBridge.call(baiduOcrToolHandler::baiduOcr, input)));
    }

    private void registerKnowledgeTools(Toolkit toolkit, AgentXToolContext context) {
        if (!knowledgeProperties.isEnabled()) {
            return;
        }
        SearchKnowledgeToolHandler handler = knowledgeToolHandler.getIfAvailable();
        if (handler == null) {
            log.debug("知识库未启用，跳过 search_knowledge/list_knowledge_bases");
            return;
        }
        toolkit.registerAgentTool(readOnly(ToolNames.SEARCH_KNOWLEDGE,
                "语义检索知识库。返回的 documents 已按文档合并命中片段，每篇带固定的 citationIndex、"
                        + "uploadedAt（入库时间）、updatedAt（最近更新时间）、ageDays（距今天数）。"
                        + "以 matched/threshold 为准：matched=false 时必须告知用户未找到依据，不得推测作答。"
                        + "正文引用检索到的内容时，必须在句末标注 [citationIndex]；"
                        + "内容可能过时时必须提醒用户核实最新资料。",
                schema(props(
                        "query", prop("string", "检索词或问题"),
                        "knowledgeBaseIds", arrayProp("integer", "知识库 ID 列表，缺省检索全部"),
                        "topK", prop("integer", "返回条数，默认 5"),
                        "minScore", prop("number", "可选，调整达标线")),
                        List.of("query")),
                context, input -> searchKnowledgeWithCitations(handler, context.knowledgeCitations(), input)));

        toolkit.registerAgentTool(readOnly(ToolNames.LIST_KNOWLEDGE_BASES,
                "列出可用知识库（ID、名称、文档数、分块数），检索前可先查看。",
                schema(props(), List.of()),
                context, input -> AgentXMcpBridge.call(handler::listKnowledgeBases, input)));
    }

    /**
     * 检索结果按文档归并后再交给模型：同一文档的多个命中片段合并成一条，
     * 编号写回固定 citationIndex，供正文角标与引用列表对齐。
     * 解析失败时退回原始结果，检索本身不受影响。
     */
    private String searchKnowledgeWithCitations(SearchKnowledgeToolHandler handler,
                                                AgentXKnowledgeCitations citations,
                                                Map<String, Object> input) {
        String text = AgentXMcpBridge.call(handler::searchKnowledge, input);
        try {
            JsonNode root = objectMapper.readTree(text);
            if (!(root instanceof ObjectNode result) || !result.path("matched").asBoolean(false)) {
                return text;
            }
            List<Map<String, Object>> documents = citations.register(result.path("results"));
            result.remove("results");
            result.put("documentCount", documents.size());
            result.set("documents", objectMapper.valueToTree(documents));
            result.put("citationRule", CITATION_RULE);
            return objectMapper.writeValueAsString(result);
        } catch (Exception e) {
            log.warn("知识库引用注册失败，返回原始检索结果: {}", e.getMessage());
            return text;
        }
    }

    private void registerDbTools(Toolkit toolkit, AgentXToolContext context) {
        // 没有任何可用数据源时整组 DB 工具都不下发，避免模型对着空清单反复试探
        if (!dbConnectionService.anyAccessible(context.snapshot().user())) {
            log.debug("无可用数据源，跳过 DB 工具注册: sessionId={}", context.sessionId());
            return;
        }

        toolkit.registerAgentTool(readOnly(ToolNames.LIST_DB_CONNECTIONS,
                "列出当前可用的数据库连接（名称、类型、读/写/DDL 开关）。使用 db 工具前先确认 connection 名称。",
                schema(props(), List.of()),
                context, input -> AgentXMcpBridge.call(dbToolHandler::listConnections, input)));

        toolkit.registerAgentTool(readOnly(ToolNames.LIST_DB_TABLES,
                "列出数据源中的表/视图与注释。不确定表名时先调它，再 describe_db_table 看字段。",
                schema(props(
                        "connection", prop("string", "数据源名称，来自 list_db_connections"),
                        "keyword", prop("string", "按表名模糊过滤"),
                        "limit", prop("integer", "最多返回表数量，最大 200")),
                        List.of("connection")),
                context, input -> AgentXMcpBridge.call(dbToolHandler::listTables, input)));

        toolkit.registerAgentTool(readOnly(ToolNames.DESCRIBE_DB_TABLE,
                "查看表结构（字段类型、可空、默认值、主键、索引、外键、注释）。写 SQL 前必须先确认字段名。",
                schema(props(
                        "connection", prop("string", "数据源名称"),
                        "table", prop("string", "表名或视图名")),
                        List.of("connection", "table")),
                context, input -> AgentXMcpBridge.call(dbToolHandler::describeTable, input)));

        toolkit.registerAgentTool(readOnly(ToolNames.QUERY_DB,
                "执行单条只读 SQL（SELECT/EXPLAIN SELECT/DESC），结果按行数与字符数自动截断。"
                        + "写 SQL 前，本次会话未 describe 过的表必须先 describe_db_table 确认字段（JOIN/UNION 逐表），已确认过的表直接复用，禁止按其他表推断列名。"
                        + "不支持 SHOW/SET/CALL/多语句。",
                schema(props(
                        "connection", prop("string", "数据源名称"),
                        "sql", prop("string", "单条只读 SQL，不要带末尾分号"),
                        "limit", prop("integer", "返回行数上限，缺省按连接配置"),
                        "timeoutSeconds", prop("integer", "超时秒数，缺省按连接配置")),
                        List.of("connection", "sql")),
                context, input -> AgentXMcpBridge.call(dbToolHandler::query, input)));

        toolkit.registerAgentTool(approval(ToolNames.EXECUTE_DB_WRITE,
                "执行单条写语句（INSERT/UPDATE/DELETE/REPLACE），返回影响行数与自增主键。"
                        + "UPDATE/DELETE 必须带顶层 WHERE；不支持事务与多语句。每次执行都需要用户审批。",
                schema(props(
                        "connection", prop("string", "数据源名称"),
                        "sql", prop("string", "单条写语句，不要带末尾分号")),
                        List.of("connection", "sql")),
                context, input -> AgentXMcpBridge.call(dbToolHandler::executeWrite, input),
                "数据库写操作会改动真实数据，需逐次确认"));

        toolkit.registerAgentTool(approval(ToolNames.EXECUTE_DB_DDL,
                "执行单条表结构变更（CREATE/ALTER/DROP/TRUNCATE/RENAME 作用于 TABLE/VIEW/INDEX）。"
                        + "禁止用户、权限、存储过程等对象；每次执行都需要用户审批。",
                schema(props(
                        "connection", prop("string", "数据源名称"),
                        "sql", prop("string", "单条结构变更语句")),
                        List.of("connection", "sql")),
                context, input -> AgentXMcpBridge.call(dbToolHandler::executeDdl, input),
                "表结构变更不可撤销，需逐次确认"));
    }

    private AgentXTool approval(String name, String description, Map<String, Object> inputSchema,
                                AgentXToolContext context, Function<Map<String, Object>, String> body,
                                String reason) {
        return new AgentXPlatformTool(
                AgentXTool.Spec.write(name, description, inputSchema), context, body, reason);
    }

    private AgentXTool readOnly(String name, String description, Map<String, Object> inputSchema,
                                AgentXToolContext context,
                                Function<Map<String, Object>, String> body) {
        return new AgentXPlatformTool(
                AgentXTool.Spec.readOnly(name, description, inputSchema), context, body);
    }

    private static Map<String, Object> schema(Map<String, Object> properties, List<String> required) {
        Map<String, Object> schema = new LinkedHashMap<>();
        schema.put("type", "object");
        schema.put("properties", properties);
        if (!required.isEmpty()) {
            schema.put("required", required);
        }
        return schema;
    }

    private static Map<String, Object> props(Object... pairs) {
        Map<String, Object> properties = new LinkedHashMap<>();
        for (int i = 0; i + 1 < pairs.length; i += 2) {
            properties.put((String) pairs[i], pairs[i + 1]);
        }
        return properties;
    }

    private static Map<String, Object> prop(String type, String description) {
        Map<String, Object> property = new LinkedHashMap<>();
        property.put("type", type);
        property.put("description", description);
        return property;
    }

    private static Map<String, Object> enumProp(String type, List<String> values, String description) {
        Map<String, Object> property = prop(type, description);
        property.put("enum", values);
        return property;
    }

    private static Map<String, Object> arrayProp(String itemType, String description) {
        Map<String, Object> property = prop("array", description);
        property.put("items", Map.of("type", itemType));
        return property;
    }
}
