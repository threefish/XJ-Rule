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

package cn.xjbpm.rule.service;

import cn.xjbpm.rule.constant.FileTypes;
import cn.xjbpm.rule.constant.ToolNames;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 规则引擎工具定义（共享）
 * <p>
 * 同时供 MCP Server 注册与 AgentX 能力目录使用，保证工具定义完全一致。
 */
public final class RuleFlowToolDefinitions {

    private RuleFlowToolDefinitions() {
    }

    /**
     * 受 rule.mcp.execute-enabled 开关控制的执行类工具
     */
    public static final Set<String> EXECUTE_TOOLS = Set.of(
            ToolNames.EXECUTE_RULEFLOW, ToolNames.QUERY_RULEFLOW_RESULT, ToolNames.RETRY_RULEFLOW);

    /**
     * 管理类工具。deploy/disable 只供平台内部使用，不再对外暴露：
     * 授权 Key 一旦能部署，就能改写自己被授权规则流的内容，等同于绕过授权范围。
     */
    public static final Set<String> MANAGE_TOOLS = Set.of(
            ToolNames.LIST_RULEFLOWS, ToolNames.GET_RULEFLOW_DEFINITION, ToolNames.DEPLOY_RULEFLOW,
            ToolNames.DISABLE_RULEFLOW, ToolNames.VALIDATE_RULEFLOW_JSON);

    /**
     * 管理类中的只读工具，对外暴露并受 Key 的规则流授权范围约束
     */
    public static final Set<String> READ_ONLY_MANAGE_TOOLS = Set.of(
            ToolNames.LIST_RULEFLOWS, ToolNames.GET_RULEFLOW_DEFINITION, ToolNames.VALIDATE_RULEFLOW_JSON);

    /**
     * 执行日志工具
     */
    public static final Set<String> LOG_TOOLS = Set.of(
            ToolNames.QUERY_EXECUTE_LOGS, ToolNames.GET_EXECUTE_LOG_DETAIL);

    /**
     * 受 rule.knowledge.enabled 开关控制的知识库工具
     */
    public static final Set<String> KNOWLEDGE_TOOLS = Set.of(
            ToolNames.SEARCH_KNOWLEDGE, ToolNames.LIST_KNOWLEDGE_BASES);

    /**
     * AI 直连数据库工具：只在内部 Agent 中可用，不进入对外 MCP 暴露白名单
     */
    public static final Set<String> DB_TOOLS = Set.of(
            ToolNames.LIST_DB_CONNECTIONS, ToolNames.LIST_DB_TABLES, ToolNames.DESCRIBE_DB_TABLE,
            ToolNames.QUERY_DB, ToolNames.EXECUTE_DB_WRITE, ToolNames.EXECUTE_DB_DDL);

    /**
     * 对外 MCP Server 暴露的工具白名单（规则流执行 / 只读管理 / 执行日志 / 知识库）。
     * <p>
     * 未列入的工具只在内部 Agent 中可用，新增工具默认不对外暴露。
     */
    public static final Set<String> MCP_EXPOSED_TOOLS =
            union(EXECUTE_TOOLS, READ_ONLY_MANAGE_TOOLS, LOG_TOOLS, KNOWLEDGE_TOOLS);

    @SafeVarargs
    private static Set<String> union(Set<String>... sets) {
        Set<String> result = new LinkedHashSet<>();
        for (Set<String> set : sets) {
            result.addAll(set);
        }
        return Collections.unmodifiableSet(result);
    }

    public record ToolDef(String name, String description, Map<String, Object> properties, List<String> required) {
    }

    public static List<ToolDef> allDefinitions() {
        return allDefinitions(true);
    }

    /**
     * @param knowledgeEnabled 是否包含知识库工具定义
     */
    public static List<ToolDef> allDefinitions(boolean knowledgeEnabled) {
        List<ToolDef> defs = new ArrayList<>();

        defs.add(new ToolDef(ToolNames.EXECUTE_RULEFLOW,
                "执行指定的规则流。传入规则流编码(key)和变量(variables)，返回执行结果。支持同步和异步两种模式。" +
                "如果规则流执行过程中产生了文件（如Word、PDF、Excel、CSV生成或文件下载），" +
                "返回结果会包含 generatedFiles 数组，每个元素含 fileId、fileName、accessCode、downloadUrl，" +
                "downloadUrl 为带访问码的完整公开链接，可直接用于消息推送；也可通过 read_uploaded_file 工具使用 fileId 读取文件内容。",
                props(
                        prop("key", "string", "规则流编码（必填）"),
                        prop("variables", "object", "规则流输入变量（JSON对象）"),
                        prop("asyncExecute", "boolean", "是否异步执行，默认false"),
                        prop("debugMode", "boolean", "是否调试模式，默认false")
                ),
                List.of("key")));

        defs.add(new ToolDef(ToolNames.QUERY_RULEFLOW_RESULT,
                "查询规则流执行结果。通过 requestId 或 id 查询。",
                props(
                        prop("requestId", "string", "请求ID"),
                        prop("id", "integer", "执行记录ID")
                ),
                List.of()));

        defs.add(new ToolDef(ToolNames.RETRY_RULEFLOW,
                "重试失败的规则流。自动跳过已成功执行的节点，仅重新执行失败节点。",
                props(
                        prop("id", "integer", "执行日志ID（必填）"),
                        prop("useLatest", "boolean", "是否使用最新的规则定义，默认false")
                ),
                List.of("id")));

        defs.add(new ToolDef(ToolNames.LIST_RULEFLOWS,
                "分页列出所有规则流。可按编码、名称、状态筛选。",
                props(
                        prop("key", "string", "规则流编码（可选）"),
                        prop("name", "string", "规则流名称（模糊匹配，可选）"),
                        prop("status", "string", "状态: DEPLOYED/UNDEPLOYED/DISABLED（可选）"),
                        prop("page", "integer", "页码，从0开始，默认0"),
                        prop("size", "integer", "每页大小，默认20")
                ),
                List.of()));

        defs.add(new ToolDef(ToolNames.GET_RULEFLOW_DEFINITION,
                "获取规则流的完整定义（JSON格式），包含节点配置、变量定义等。",
                props(
                        prop("key", "string", "规则流编码（必填）")
                ),
                List.of("key")));

        defs.add(new ToolDef(ToolNames.DEPLOY_RULEFLOW,
                "部署规则流。将草稿内容发布为正式版本，使其可被执行。",
                props(
                        prop("id", "integer", "规则流ID（必填）")
                ),
                List.of("id")));

        defs.add(new ToolDef(ToolNames.DISABLE_RULEFLOW,
                "禁用规则流。禁用后将无法执行，同时清除定时任务和MQ触发器。",
                props(
                        prop("id", "integer", "规则流ID（必填）")
                ),
                List.of("id")));

        defs.add(new ToolDef(ToolNames.VALIDATE_RULEFLOW_JSON,
                "校验规则流JSON定义的合法性。返回校验结果和基本信息。",
                props(
                        prop("content", "string", "规则流JSON内容（必填）")
                ),
                List.of("content")));

        defs.add(new ToolDef("list_credentials",
                "分页列出所有凭据。仅返回凭据ID、名称和类型，不返回敏感认证数据。",
                props(
                        prop("name", "string", "凭据名称（模糊匹配，可选）"),
                        prop("type", "string", "凭据类型（可选）"),
                        prop("page", "integer", "页码，从0开始，默认0"),
                        prop("size", "integer", "每页大小，默认20")
                ),
                List.of()));

        defs.add(new ToolDef("get_credential_types",
                "获取系统支持的所有凭据类型列表。",
                props(),
                List.of()));

        defs.add(new ToolDef(ToolNames.QUERY_EXECUTE_LOGS,
                "分页查询规则流执行日志。可按规则流编码或请求ID筛选。",
                props(
                        prop("ruleFlowKey", "string", "规则流编码（可选）"),
                        prop("requestId", "string", "请求ID（可选）"),
                        prop("page", "integer", "页码，从0开始，默认0"),
                        prop("size", "integer", "每页大小，默认20")
                ),
                List.of()));

        defs.add(new ToolDef(ToolNames.GET_EXECUTE_LOG_DETAIL,
                "获取执行日志详情，包含各节点的执行状态、耗时和错误信息。",
                props(
                        prop("id", "integer", "执行日志ID（必填）")
                ),
                List.of("id")));

        defs.add(new ToolDef("list_node_types",
                "列出规则引擎支持的所有节点类型（36种），包括流程控制、数据处理、消息队列、AI等。",
                props(),
                List.of()));

        defs.add(new ToolDef("list_aviator_functions",
                "列出所有可用的 Aviator 自定义函数文档，包含函数名、描述和使用示例。",
                props(),
                List.of()));

        defs.add(new ToolDef(ToolNames.READ_UPLOADED_FILE,
                "读取聊天会话中的文件内容。支持文本文件（txt, csv, json, md 等）、Word 文档（.docx）、Excel 表格（.xlsx）、PPT 演示文稿（.pptx）。" +
                "PDF 不通过本工具读取：数字版 PDF 请用 pdf_read_text 提取文字，扫描版 PDF 请先用 pdf_to_image 渲染成图片再识别。" +
                "图片文件不会返回二进制内容；确需图片中的视觉信息时，再调用 vision_understand 并传入该图片的 fileId（该接口按次计费，非必要不调用）。" +
                "文件 ID 可从 execute_ruleflow 返回的 generatedFiles 或对话上下文的附件信息中获取。",
                props(
                        prop("fileId", "integer", "文件 ID（必填，从 generatedFiles 或对话附件中获取）")
                ),
                List.of("fileId")));

        defs.add(new ToolDef(ToolNames.LIST_UPLOADED_FILES,
                "列出当前聊天会话中的所有文件，包括用户上传的文件和规则流执行产生的文件，返回文件 ID、名称、类型和大小。" +
                "也可通过传入 fileId 查询单个文件的详细信息。",
                props(
                        prop("fileId", "integer", "文件 ID（可选，不传则列出所有文件）")
                ),
                List.of()));

        defs.add(new ToolDef(ToolNames.WRITE_FILE,
                "生成并写入文件，支持 CSV、TXT、JSON、Markdown(.md)、Excel(.xlsx)、PDF、Word(.docx)、PPT(.pptx)、HTML，" +
                "保存后返回文件 ID 和下载链接。content 只填与 fileType 对应的键。",
                props(
                        prop("fileName", "string", "文件名，含扩展名（必填），如 report.xlsx、summary.pdf、slides.pptx、page.html、plan.md"),
                        prop("fileType", "string", "文件类型（必填）: csv / txt / json / md / xlsx / pdf / docx / pptx / html"),
                        propObject("content", "文件内容（必填），按 fileType 只填对应的一个键",
                                props(
                                        prop("text", "string", "csv/txt/json/md 的纯文本内容"),
                                        propObjectArray("sheets", "xlsx 的工作表数组",
                                                props(
                                                        prop("name", "string", "工作表名，默认 Sheet1"),
                                                        propArray("headers", "表头列名", "string"),
                                                        propArray("rows", "数据行，每行值的顺序与 headers 一致", "array")
                                                ),
                                                List.of("headers", "rows")),
                                        prop("markdown", "string", "pdf/docx 的 Markdown 正文（与 html 二选一）"),
                                        prop("html", "string", "html 文件的正文；pdf/docx 也可用它替代 markdown"),
                                        propObjectArray("slides", "pptx 的幻灯片数组，按顺序渲染，每页用 title 加下列任一组字段；不要用 markdown 生成 PPT",
                                                props(
                                                        prop("title", "string", "幻灯片标题"),
                                                        prop("subtitle", "string", "副标题（封面页）"),
                                                        propArray("bullets", "要点列表（要点页，最常用）", "string"),
                                                        prop("content", "string", "段落文字（内容页）"),
                                                        propArray("headers", "表格列名（表格页，需同时给 rows）", "string"),
                                                        propArray("rows", "表格数据行（表格页，与 headers 对应）", "array")
                                                ),
                                                List.of("title"))
                                ),
                                List.of())
                ),
                List.of("fileName", "fileType", "content")));

        defs.add(new ToolDef(ToolNames.DOWNLOAD_FILE,
                "从外部 URL 下载文件并保存到系统中。支持两种存储目标：\n" +
                "1) type=site：保存到指定站点的文件目录，可作为站点资源访问；\n" +
                "2) type=chat：保存为当前会话的聊天附件，可通过 read_uploaded_file 读取或获取下载链接。\n" +
                "下载前会进行安全校验（SSRF 防护、文件大小限制、扩展名白名单），确保来源合法。",
                props(
                        prop("url", "string", "要下载的文件 URL（必填），必须以 http:// 或 https:// 开头"),
                        prop("type", "string", "存储类型（必填）: site（保存到站点）或 chat（保存为聊天附件）"),
                        prop("siteKey", "string", "站点标识（type=site 时必填），来自 list_sites 或 create_site"),
                        prop("filePath", "string", "站点内保存路径（type=site 时必填），如 assets/report.pdf"),
                        prop("maxFileSize", "integer", "允许的最大文件大小（字节），超过则拒绝下载。系统上限：chat 10MB，site 按文件类别限制"),
                        prop("allowedFormats", "string", "允许的文件扩展名（逗号分隔），如 png,jpg,pdf。URL 或响应文件的扩展名不在列表中则拒绝"),
                        prop("fileName", "string", "覆盖文件名（仅 type=chat 时有效）。不填则从 URL 或 Content-Disposition 提取")
                ),
                List.of("url", "type")));

        defs.add(new ToolDef(ToolNames.FETCH_URL,
                "抓取远程 URL 的页面内容，默认转换为结构化 Markdown 并写入本地网页缓存。" +
                "返回值仅包含元数据（cacheId、title 等）、标题大纲（outline）和开头片段（默认 2000 字符），" +
                "全文留在缓存中；需要更多内容时使用 read_cached_page 工具按 cacheId 分页或按标题读取，避免重复抓取同一 URL。" +
                "TTL 内重复抓取同一 URL 会直接命中缓存（可用 forceRefresh 强制重新抓取）。",
                props(
                        prop("url", "string", "要抓取的 URL（必填），必须以 http:// 或 https:// 开头"),
                        prop("extractMode", "string", "提取模式: markdown（转换为 Markdown，默认）/ text（提取纯文本）/ html（返回原始 HTML）"),
                        prop("maxLength", "integer", "返回的开头片段最大字符数，默认 2000（全文通过 read_cached_page 读取）"),
                        prop("forceRefresh", "boolean", "是否忽略缓存强制重新抓取，默认 false"),
                        propStringMap("headers", "自定义请求头（可选），如 {\"Authorization\": \"Bearer xxx\"}")
                ),
                List.of("url")));

        defs.add(new ToolDef(ToolNames.READ_CACHED_PAGE,
                "读取 fetch_url 缓存的网页全文。cacheId 来自 fetch_url 的返回值。" +
                "两种读取方式：1) offset + maxLength 分页读取；2) heading 指定标题读取对应章节" +
                "（标题取自 fetch_url 返回的 outline）。优先按章节/分页读取所需部分，不要一次性读取超长全文。",
                props(
                        prop("cacheId", "string", "缓存ID（必填），来自 fetch_url 返回值"),
                        prop("offset", "integer", "起始字符偏移量，默认 0"),
                        prop("maxLength", "integer", "最大返回字符数，默认 8000"),
                        prop("heading", "string", "章节标题（可选），传入后忽略 offset，返回该标题对应的章节内容")
                ),
                List.of("cacheId")));

        defs.add(new ToolDef(ToolNames.LIST_MESSAGE_CHANNELS,
                "列出当前用户自己名下已启用的消息推送通道。返回通道名称、平台类型和备注。" +
                "只能查看和使用自己的通道，无法访问其他用户的通道。" +
                "supportsAttachments 为 true 表示该通道（邮件）支持 fileIds 附件。" +
                "在调用 send_message 发送消息前，可先调用此工具查看可用的通道名称。",
                props(),
                List.of()));

        defs.add(new ToolDef(ToolNames.SEND_MESSAGE,
                "发送消息到当前用户自己名下的消息通道（钉钉、飞书、企业微信、Slack、Discord、Telegram、Teams、自定义 Webhook 或邮件）。" +
                "通道必须预先由当前用户在消息推送管理中配置好名称，不能使用他人的通道。" +
                "支持 text（默认）、markdown、html（邮件）等消息格式。" +
                "邮件通道可用 to 指定本次收件人（覆盖通道默认收件人，不填则用默认值），可用 fileIds 携带真实附件；" +
                "其他通道涉及文件时必须使用工具返回的完整 downloadUrl，以 markdown 链接嵌入。" +
                "IM 会话中的最终回答会自动发回原聊天，本工具只用于推送到其他通道。",
                props(
                        prop("channel", "string", "消息通道名称（必填，必须是当前用户自己在消息推送管理中配置的通道）"),
                        prop("content", "string", "消息内容（必填）"),
                        prop("msgType", "string", "消息格式: text（默认）、markdown、html（仅邮件）（可选）"),
                        prop("title", "string", "消息标题，用于 markdown 或 link 格式（可选）"),
                        prop("to", "string", "邮件收件人（可选，仅邮件通道）：逗号分隔的邮箱地址，仅对本次发送生效；不填则使用通道中配置的默认收件人"),
                        propArray("fileIds", "邮件附件文件ID数组（可选，仅邮件通道支持；最多 10 个，合计不超过 15MB）。fileId 来自会话附件或 write_file 等工具返回结果", "integer")
                ),
                List.of("channel", "content")));

        defs.add(new ToolDef(ToolNames.VISION_UNDERSTAND,
                "识别和理解图片内容，系统会自动选择一个支持图片理解的模型来处理。" +
                "这是按次计费的视觉模型接口，只有在必须依赖图片中的视觉信息才能完成任务时才调用。" +
                "以下情形一律不调用：上下文已有该图片的分析结果、你能直接看到图片、仅凭文件名或用户描述就足以回答。" +
                "同一张图片一次回答中最多调用一次，调用失败或结果不理想时不要更换参数反复重试。" +
                "图片输入方式（优先级从高到低）：1) fileId —— 会话中已上传/生成的图片附件ID，推荐方式，服务端会自行读取图片，无需你传递图片数据；" +
                "2) imageUrl —— 网络图片 URL；3) imageData —— 图片 base64/data URI（仅在无 fileId 且无 URL 时使用）。" +
                "重要：不要把大段 base64 图片数据作为 imageData 传入，那会超出参数长度限制导致调用失败；有 fileId 时一律用 fileId。",
                props(
                        prop("fileId", "integer", "会话图片附件的文件ID（推荐，与 imageUrl/imageData 三选一）。用户上传图片或规则流生成图片时，附件信息中的 fileId 可直接传入"),
                        prop("imageUrl", "string", "图片的 URL 地址（与 fileId/imageData 三选一）"),
                        prop("imageData", "string", "图片的 base64 编码数据或 data URI（不推荐，仅无 fileId/URL 时使用；勿传大段数据）"),
                        prop("question", "string", "关于图片的问题（可选，不填则默认描述图片内容）")
                ),
                List.of()));

        defs.add(new ToolDef(ToolNames.BAIDU_OCR,
                "使用百度OCR识别图片中的文字和卡证/票据信息，返回 fullText（纯文本）与 fields（结构化字段）。" +
                "适用于用户上传的截图、照片、身份证、银行卡、增值税发票、营业执照、驾驶证、行驶证等。" +
                "图片输入方式（优先级从高到低）：1) fileId —— 会话中已上传图片的附件ID，推荐，服务端自行读取，无需传递图片数据；" +
                "2) imageUrl —— 公网图片 URL，服务端下载后识别；3) imageBase64 —— Base64/data URI（仅在无 fileId 且无 URL 时使用，勿传大段数据）。" +
                "ocrType 指定识别类型：general_basic（通用文字，默认）、accurate_basic（高精度文字）、idcard（身份证）、" +
                "bankcard（银行卡）、vat_invoice（增值税发票）、business_license（营业执照）、driving_license（驾驶证）、vehicle_license（行驶证）。" +
                "身份证/驾驶证/行驶证通过 side=front/back 指定正反面。" +
                "凭据自动选择：系统中只有一个百度OCR凭据时自动使用，存在多个时需传 credentialId。" +
                "不支持表格识别（异步接口），需要表格结构化时请说明。",
                props(
                        prop("fileId", "integer", "会话图片附件的文件ID（推荐，与 imageUrl/imageBase64 三选一）"),
                        prop("imageUrl", "string", "公网图片 URL，必须以 http:// 或 https:// 开头（与 fileId/imageBase64 三选一）"),
                        prop("imageBase64", "string", "图片的 Base64 编码或 data URI（不推荐，仅无 fileId/URL 时使用；兼容参数名 imageData）"),
                        prop("credentialId", "string", "百度OCR凭据ID（可选；只有一个 baidu_ocr 凭据时自动使用）"),
                        propEnum("ocrType", "识别类型，默认 general_basic",
                                List.of("general_basic", "accurate_basic", "idcard", "bankcard", "vat_invoice",
                                        "business_license", "driving_license", "vehicle_license"),
                                "general_basic"),
                        propEnum("side", "证件正反面，默认 front；仅 idcard / driving_license / vehicle_license 使用",
                                List.of("front", "back"), "front"),
                        propEnum("languageType", "文字语种，默认 CHN_ENG；仅 general_basic / accurate_basic 使用",
                                List.of("CHN_ENG", "ENG", "JAP", "KOR", "FRE", "SPA", "POR", "GER", "ITA", "RUS"),
                                "CHN_ENG"),
                        propDefault("detectDirection", "boolean", true,
                                "是否检测图片方向，默认 true；仅 general_basic / accurate_basic / idcard 使用"),
                        propDefault("detectLanguage", "boolean", false,
                                "是否检测文字语种，默认 false；仅 general_basic 使用")
                ),
                List.of()));

        defs.add(new ToolDef(ToolNames.GET_CURRENT_TIME,
                "获取服务器当前的日期和时间，返回 dateTime、date、time、weekday（星期几）、iso8601、timezone、offset、" +
                "epochSeconds、epochMillis 字段。" +
                "当任务涉及「今天/现在/当前日期」、相对日期计算（明天、下周、上个月）、判断是否过期，或需要时间戳时调用，" +
                "不要凭训练数据猜测当前日期。" +
                "可选 timezone 指定时区，不传则使用服务器系统时区。",
                props(
                        prop("timezone", "string", "IANA 时区标识，如 Asia/Shanghai、America/New_York；也支持 UTC、GMT+8 写法（可选，默认服务器时区）")
                ),
                List.of()));

        defs.add(new ToolDef("execute_qlexpress",
                "在安全沙箱中执行 QLExpress 脚本并返回精确的十进制计算结果，专用于金额、税费、利息、折扣、分账等场景。" +
                "凡涉及金额或小数的算术，必须调用本工具，不要心算；最终金额用 round(x, 2) 保留两位小数。" +
                "支持变量赋值、四则运算、比较、三元表达式、if/else、循环和函数定义，例如：round(principal * rate, 2)。" +
                "内置函数：round(value[, scale]) 四舍五入（HALF_UP，scale 默认 2）、sum(a, b, ...) 或 sum(list) 精确求和。" +
                "variables 传入外部变量，数值请用 JSON 数字（不要加引号），所有数字按 BigDecimal 精确计算；" +
                "返回的 result 是精确十进制字符串，后续计算请把它作为 JSON 数字传入 variables。" +
                "安全限制：脚本无法访问任何 Java 类、方法或系统命令；不支持 try/catch/finally/throw；" +
                "脚本最长 4000 字符，执行超时 2 秒。",
                props(
                        prop("script", "string", "QLExpress 脚本（必填，≤4000 字符）"),
                        prop("variables", "object", "脚本变量（可选），值为数字/字符串/布尔/null/数组/对象；数字按 BigDecimal 精确计算")
                ),
                List.of("script")));

        defs.add(new ToolDef("execute_git",
                "在工作区内的 Git 仓库执行安全操作（只读查询、暂存提交、分支切换、clone/fetch/pull/push）。" +
                "所有操作通过 JGit 完成，不执行 shell 命令；工作区即聊天目录（rule.attachmentPath/chat），" +
                "repo 必须是相对该目录的路径，禁止绝对路径和 ..，操作范围仅限聊天工作区内的仓库。" +
                "支持 action：status（工作区状态）、diff（差异）、log（提交历史）、show（单次提交详情）、" +
                "branches（本地与远端分支）、add（暂存）、commit（提交）、checkout（切换/创建分支）、" +
                "init（初始化仓库）、clone（克隆远端）、fetch（拉取远端更新）、pull（仅 fast-forward）、push（推送同名分支）。" +
                "安全限制：不支持 reset --hard、clean、rebase、merge、force push、删除分支/tag 等破坏性操作；" +
                "pull 仅允许 fast-forward，分叉时返回失败；push 永不 force。" +
                "提交前先调用 status/diff 确认变更范围，不要提交无关文件；" +
                "提交作者优先使用 credentialId 凭据中的 authorName/authorEmail，其次仓库 user.name/email，均未配置时使用服务端默认身份。" +
                "远端操作只接受 credentialId（Git 类型凭据，可先用 list_credentials 查询），不接受明文密码。" +
                "diff/show 输出超过上限会截断并返回 truncated=true。",
                props(
                        prop("action", "string", "操作类型（必填）：status|diff|log|show|branches|add|commit|checkout|init|clone|fetch|pull|push"),
                        propDefault("repo", "string", ".", "工作区根目录下的相对仓库路径，默认 .；init/clone 时为创建目标（必填）"),
                        prop("remoteUrl", "string", "clone 必填。远端地址，仅支持 http(s)://、ssh:// 或 git@host:path；禁止 file://（测试开关除外）和 URL 内嵌密码"),
                        prop("credentialId", "string", "Git 类型凭据 ID（可选）：用于 clone/fetch/pull/push 认证，commit 时提供 authorName/authorEmail 作为提交作者；先用 list_credentials 查询"),
                        propDefault("remote", "string", "origin", "远端名称，默认 origin"),
                        prop("branch", "string", "分支名：checkout 目标分支、clone 分支、pull 远端分支、push 分支（默认当前分支）"),
                        propDefault("create", "boolean", false, "checkout 时是否创建并切换到新分支，默认 false"),
                        propArray("paths", "仓库相对路径列表（可选）：add/commit 的路径范围（commit 会先暂存这些路径，再提交整个暂存区；默认全部变更）；diff/log/show 只看这些路径；禁止 .. 和 .git", "string"),
                        prop("message", "string", "commit 必填。提交说明，≤2000 字符"),
                        propDefault("staged", "boolean", false, "diff 时是否对比暂存区（true = 已暂存 diff，false = 工作区未暂存 diff），默认 false"),
                        prop("ref", "string", "show 必填。提交 ID、分支名或 rev 表达式，如 HEAD、main、HEAD~1"),
                        propDefault("maxCount", "integer", 10, "log 返回的提交条数，默认 10，最大 50")
                ),
                List.of("action")));

        defs.add(new ToolDef(ToolNames.PDF_TO_IMAGE,
                "把聊天会话中上传的 PDF 逐页渲染成图片（jpg/png），每页保存为会话图片附件，返回 page 对应的 fileId 与 downloadUrl。" +
                "适用场景：扫描版 PDF 需要识别文字、需要理解版面/图表，或用户明确要求把 PDF 页面导出为图片。" +
                "数字版 PDF 只需读取文字时，优先使用 pdf_read_text（更快、更准确、成本更低）。" +
                "渲染出的页面可直接传给 baidu_ocr（识别文字）或 vision_understand（理解版面/图表），传入对应页面的 fileId 即可，服务端自行读取本地文件。" +
                "单次最多渲染 10 页；pages 支持 1-3,5 写法，不传则从第 1 页开始；dpi 默认 150（72-300）；format 默认 jpg。",
                props(
                        prop("fileId", "integer", "PDF 附件的文件ID（必填，来自用户上传或对话上下文）"),
                        prop("pages", "string", "要渲染的页码，从 1 开始，支持 1-3,5；不传则从第 1 页起，最多 10 页"),
                        propDefault("dpi", "integer", 150, "渲染分辨率，默认 150，范围 72-300；文字密集时可提高到 200"),
                        propEnum("format", "图片格式，默认 jpg（体积小、便于后续 OCR）；需要无损时用 png",
                                List.of(FileTypes.JPG, FileTypes.PNG), FileTypes.JPG)
                ),
                List.of("fileId")));

        defs.add(new ToolDef(ToolNames.PDF_READ_TEXT,
                "提取聊天会话中上传的 PDF 的文字内容，按页返回。适用于数字版（文字可选中）的 PDF。" +
                "如果返回 empty=true，说明是扫描版/图片型 PDF，请改用 pdf_to_image 渲染页面后再调用 baidu_ocr 或 vision_understand。" +
                "单次最多处理 50 页；只需要文字、不需要版面信息时优先用本工具，分页写入或保留表格/图片时改用 pdf_to_image。",
                props(
                        prop("fileId", "integer", "PDF 附件的文件ID（必填）"),
                        prop("pages", "string", "要提取的页码，从 1 开始，支持 1-3,5；不传则全部页面（最多 50 页）"),
                        propDefault("maxChars", "integer", 20000,
                                "返回文字的最大字符数，默认 20000，范围 1000-50000；超出会截断并提示续读页码")
                ),
                List.of("fileId")));

        if (knowledgeEnabled) {
            defs.add(new ToolDef(ToolNames.SEARCH_KNOWLEDGE,
                    "在知识库中搜索相关信息。基于语义相似度从知识库中检索最相关的内容片段。" +
                    "当需要查找业务规则说明、操作手册、FAQ 等已有知识时使用此工具。" +
                    "可指定搜索范围（知识库 ID 列表），不指定则搜索所有知识库。" +
                    "以返回的 matched / threshold 字段为准；matched=false 时必须明确告知用户未找到依据，不得基于推测作答。",
                    props(
                            prop("query", "string", "搜索关键词或问题（必填）"),
                            propArray("knowledgeBaseIds", "知识库 ID 列表（可选，不传则搜索所有知识库）", "integer"),
                            prop("topK", "integer", "返回结果数量，默认 5"),
                            prop("minScore", "number", "可选，放宽/收紧达标线")
                    ),
                    List.of("query")));

            defs.add(new ToolDef(ToolNames.LIST_KNOWLEDGE_BASES,
                    "列出所有可用的知识库，返回知识库 ID、名称、文档数量和分块数量。" +
                    "在使用 search_knowledge 前可先调用此工具了解有哪些知识库可用。",
                    props(),
                    List.of()));
        }

        defs.add(new ToolDef(ToolNames.LIST_SITES,
                "列出当前用户已有的站点，每项返回 siteKey、name、description、accessMode、enabled、" +
                "fileCount、totalSize 与 siteUrl。要改动或确认站点是否存在时用它，不要凭猜测拼 siteKey。",
                props(
                        prop("keyword", "string", "按站点名称模糊筛选（可选）")
                ),
                List.of()));

        defs.add(new ToolDef(ToolNames.CREATE_SITE,
                "创建一个站点（静态网页托管）并初始化其目录，返回 siteKey、访问链接与访问码。" +
                "创建后用 write_site_file 写入页面文件。",
                props(
                        prop("name", "string", "站点名称（必填）"),
                        prop("siteKey", "string", "站点标识，小写字母/数字/连字符，同时用作 URL 与目录名（可选，不填则从名称生成）"),
                        prop("description", "string", "站点用途描述（可选）"),
                        prop("accessMode", "string", "访问模式：PUBLIC 公开（默认）或 ACCESS_CODE 需访问码")
                ),
                List.of("name")));

        defs.add(new ToolDef(ToolNames.WRITE_SITE_FILE,
                "向站点写入静态文件，path 为站点内相对路径（如 index.html、assets/logo.png），已存在则整体覆盖。" +
                "文本类型（encoding 不填或为 text）：html/htm/css/js/mjs/json/txt/xml/svg/md/csv。" +
                "二进制类型（encoding=base64，content 为 base64 编码）：" +
                "图片 ico/png/jpg/jpeg/gif/webp（上限 5MB）、视频 mp4/webm（上限 20MB）、" +
                "音频 mp3/ogg/wav（上限 10MB）、字体 ttf/eot/woff/woff2（上限 5MB）。" +
                "写入图片时可通过 imageOptions 控制输出尺寸与质量（gif/ico 不处理原样存储）。" +
                "站点总大小上限 20MB。站点脚本默认运行在隔离环境中，localStorage/IndexedDB 不可用（需管理员按站点放开）。" +
                "【重要】单个文本文件 content 建议不超过 8000 字符；" +
                "HTML 页面须精简内联样式，将 CSS 与 JS 拆到独立文件（如 assets/style.css、assets/app.js）通过 <link>/<script> 引入；" +
                "图片优先使用 https 外链 URL，不要 base64 内嵌大图。",
                props(
                        prop("siteKey", "string", "站点标识（必填，来自 list_sites 或 create_site）"),
                        prop("path", "string", "站点内相对路径（必填，禁止 .. 与绝对路径）"),
                        prop("content", "string", "文件内容。文本模式为完整内容；二进制模式（encoding=base64）为 base64 编码字符串（必填）"),
                        prop("encoding", "string", "内容编码方式：text（默认，写文本）或 base64（写图片/视频/音频/字体时必填）"),
                        propObject("imageOptions", "图片处理选项（可选，仅对 png/jpg/jpeg/webp 生效，gif/ico 忽略）",
                                props(
                                        prop("maxWidth", "integer", "最大输出宽度 px"),
                                        prop("maxHeight", "integer", "最大输出高度 px"),
                                        propEnum("resizeMode", "缩放模式，默认 fit",
                                                List.of("fit", "cover", "contain"), "fit"),
                                        prop("quality", "integer", "压缩质量 1-100"),
                                        propEnum("outputFormat", "强制输出格式，默认保持原格式",
                                                List.of(FileTypes.JPG, FileTypes.PNG, FileTypes.WEBP), null)
                                ),
                                List.of())
                ),
                List.of("siteKey", "path", "content")));

        defs.add(new ToolDef(ToolNames.READ_SITE_FILE,
                "读取站点内文件原文。修改已有文件前先用它取回内容，避免凭空覆盖。",
                props(
                        prop("siteKey", "string", "站点标识（必填）"),
                        prop("path", "string", "站点内相对路径（必填）"),
                        prop("maxBytes", "integer", "最多返回字符数，默认 61440")
                ),
                List.of("siteKey", "path")));

        defs.add(new ToolDef(ToolNames.LIST_SITE_FILES,
                "列出站点内全部文件，并返回入口页是否存在、文件数与总体积。写完文件后用它自查一次。",
                props(
                        prop("siteKey", "string", "站点标识（必填）")
                ),
                List.of("siteKey")));

        defs.add(new ToolDef(ToolNames.DELETE_SITE_FILE,
                "删除站点内的单个文件。",
                props(
                        prop("siteKey", "string", "站点标识（必填）"),
                        prop("path", "string", "站点内相对路径（必填）")
                ),
                List.of("siteKey", "path")));

        defs.add(new ToolDef(ToolNames.UPDATE_SITE,
                "修改站点的名称、描述、访问模式或启用状态。入口页固定为 index.html，不可改。" +
                "改为 ACCESS_CODE 时自动生成访问码并返回。",
                props(
                        prop("siteKey", "string", "站点标识（必填）"),
                        prop("name", "string", "新的站点名称（可选）"),
                        prop("description", "string", "新的描述（可选）"),
                        prop("accessMode", "string", "PUBLIC 或 ACCESS_CODE（可选）"),
                        prop("enabled", "boolean", "是否启用（可选）")
                ),
                List.of("siteKey")));

        defs.add(new ToolDef(ToolNames.SAVE_SITE_FORM,
                "为站点定义一个数据收集表单，写进站点的 forms.json（新增按 key 覆盖同名定义）。" +
                "访客页面用 fetch(返回的 submitPath, {method:'POST', headers:{'content-type':'text/plain'}, body:JSON.stringify(data)}) 提交；" +
                "只有 fields 里声明过的字段会入库，未声明字段被丢弃，所以字段要一次想全。",
                props(
                        prop("siteKey", "string", "站点标识（必填）"),
                        propObject("form", "表单定义对象（必填）",
                                props(
                                        prop("key", "string", "表单标识，字母数字下划线，同时是提交地址的一段"),
                                        prop("label", "string", "表单名称"),
                                        propObjectArray("fields", "字段定义，未声明的字段不会被接收",
                                                props(
                                                        prop("name", "string", "字段名"),
                                                        prop("label", "string", "字段显示名"),
                                                        propEnum("type", "字段类型，默认 text",
                                                                List.of("text", "textarea", "number", "select",
                                                                        "checkbox", "date", "email"), "text"),
                                                        prop("required", "boolean", "是否必填"),
                                                        prop("maxLength", "integer", "最大长度"),
                                                        prop("pattern", "string", "正则校验，仅 text/textarea/email 生效"),
                                                        propArray("options", "可选项列表，select 必填", "string"),
                                                        prop("min", "number", "数字下限，仅 number 生效"),
                                                        prop("max", "number", "数字上限，仅 number 生效")
                                                ),
                                                List.of("name", "type")),
                                        prop("honeypot", "string", "蜜罐字段名：正常访客不会填，填了直接回成功但不入库"),
                                        prop("maxRows", "integer", "本表单行数上限，缺省取全局配置"),
                                        prop("perIpPerHour", "integer", "单访客每小时上限，缺省取全局配置")
                                ),
                                List.of("key", "fields"))
                ),
                List.of("siteKey", "form")));

        defs.add(new ToolDef("list_site_forms",
                "列出站点已有的收集表单：每个表单的字段定义、已收记录数、最近一条时间，以及库文件当前体积。" +
                "不确定站点里有什么表单或收到多少条时先调它，别凭印象猜 formKey 和字段名。",
                props(
                        prop("siteKey", "string", "站点标识（必填）")
                ),
                List.of("siteKey")));

        defs.add(new ToolDef(ToolNames.REMOVE_SITE_FORM,
                "移除站点的一个表单定义（forms.json 里删掉这一项），此后该表单的提交会被拒绝。" +
                "已采集的记录仍然保留在站点库里，用同一个 key 重新 save_site_form 就又能看到。",
                props(
                        prop("siteKey", "string", "站点标识（必填）"),
                        prop("formKey", "string", "表单标识（必填）")
                ),
                List.of("siteKey", "formKey")));

        defs.add(new ToolDef(ToolNames.QUERY_SITE_RECORDS,
                "按条件读取站点表单采集的记录明细，最新在前，最多 100 条每页。" +
                "filters 每项形如 {field,op,value}，op 取 eq/ne/contains/in/gt/gte/lt/lte；" +
                "field 可以是表单定义里的字段名，也可以是来源列 device/browser/os/referer（站点自带的 IP、UA 采集信息）。" +
                "每条记录带来源列 ip/ua/device/browser/os/referer，可用于溯源与判断是否同一访客。" +
                "只是要个数字或分布时改用 aggregate_site_records，别把记录整页拉回上下文。",
                props(
                        prop("siteKey", "string", "站点标识（必填）"),
                        prop("formKey", "string", "表单标识（必填，来自 list_site_forms）"),
                        siteFilters(),
                        prop("start", "string", "起始时间 yyyy-MM-dd 或 yyyy-MM-dd HH:mm:ss（可选）"),
                        prop("end", "string", "截止时间，同上（可选）"),
                        prop("page", "integer", "页码，从 0 开始，默认 0"),
                        prop("size", "integer", "每页条数，默认 20，最大 100")
                ),
                List.of("siteKey", "formKey")));

        defs.add(new ToolDef(ToolNames.AGGREGATE_SITE_RECORDS,
                "统计站点表单采集的数据，返回 total 与按组排列的 buckets，是对话里回答\"多少人填了/每天多少条/各选项占比\"的首选工具。" +
                "groupBy 取 hour/day/week/month、表单里的字段名，或来源列 device/browser/os/ip（例如\"多少条来自手机\"）；" +
                "metric 取 count/sum/avg/min/max/distinctIp，distinctIp 是按来源地址去重计数；" +
                "sum/avg/min/max 需要 metricField 指向一个 number 类型字段。" +
                "只能按已定义字段或上述来源列分组，没有 SQL 入口。",
                props(
                        prop("siteKey", "string", "站点标识（必填）"),
                        prop("formKey", "string", "表单标识（必填，来自 list_site_forms）"),
                        prop("groupBy", "string", "分组维度，默认 day；可用时间桶、表单字段名或 device/browser/os/ip"),
                        prop("metric", "string", "统计指标，默认 count"),
                        prop("metricField", "string", "sum/avg/min/max 使用的数字字段名"),
                        siteFilters(),
                        prop("start", "string", "起始时间 yyyy-MM-dd（可选）"),
                        prop("end", "string", "截止时间，同上（可选）"),
                        prop("limit", "integer", "最多返回多少个分组，默认 200，最大 1000")
                ),
                List.of("siteKey", "formKey")));

        defs.add(new ToolDef(ToolNames.LIST_DB_CONNECTIONS,
                "列出当前可用的数据库连接：名称、类型、目标库、读/写/DDL 开关与备注。" +
                "调用其他 db 工具前先用它确认 connection 名称，不要猜测。",
                props(),
                List.of()));

        defs.add(new ToolDef(ToolNames.LIST_DB_TABLES,
                "列出数据源中的表与视图及表注释。不确定表名时先调它，再用 describe_db_table 查看字段。",
                props(
                        prop("connection", "string", "数据源名称（必填，来自 list_db_connections）"),
                        prop("keyword", "string", "按表名模糊过滤（可选）"),
                        prop("limit", "integer", "最多返回多少张表，默认按连接配置，最大 200")
                ),
                List.of("connection")));

        defs.add(new ToolDef(ToolNames.DESCRIBE_DB_TABLE,
                "查看表结构：字段类型、长度、可空、默认值、自增、主键、索引、外键与字段注释。" +
                "写 SQL 前先确认字段名，不要凭印象拼列名。",
                props(
                        prop("connection", "string", "数据源名称（必填）"),
                        prop("table", "string", "表名或视图名（必填）")
                ),
                List.of("connection", "table")));

        defs.add(new ToolDef(ToolNames.QUERY_DB,
                "执行单条只读 SQL（SELECT / EXPLAIN SELECT / DESC），返回列名与行数据，结果按行数与字符数自动截断。" +
                "不支持 SHOW / SET / CALL / INTO / 多语句；需要表名或注释时改用 list_db_tables / describe_db_table。",
                props(
                        prop("connection", "string", "数据源名称（必填）"),
                        prop("sql", "string", "单条只读 SQL（必填，不要带末尾分号）"),
                        prop("limit", "integer", "最多返回行数，默认按连接配置"),
                        prop("timeoutSeconds", "integer", "查询超时秒数，默认按连接配置")
                ),
                List.of("connection", "sql")));

        defs.add(new ToolDef(ToolNames.EXECUTE_DB_WRITE,
                "执行单条写语句（INSERT / UPDATE / DELETE / REPLACE），返回影响行数与自增主键。" +
                "UPDATE/DELETE 必须带顶层 WHERE；不支持事务与多语句。执行前需人工审批。",
                props(
                        prop("connection", "string", "数据源名称（必填）"),
                        prop("sql", "string", "单条写语句（必填，不要带末尾分号）")
                ),
                List.of("connection", "sql")));

        defs.add(new ToolDef(ToolNames.EXECUTE_DB_DDL,
                "执行单条表结构变更（CREATE / ALTER / DROP / TRUNCATE / RENAME 作用于 TABLE / VIEW / INDEX）。" +
                "禁止用户、权限、存储过程等对象；无论审批模式如何都必须人工批准。",
                props(
                        prop("connection", "string", "数据源名称（必填）"),
                        prop("sql", "string", "单条结构变更语句（必填）")
                ),
                List.of("connection", "sql")));

        return defs;
    }

    @SafeVarargs
    private static Map<String, Object> props(Map<String, Object>... entries) {
        Map<String, Object> map = new LinkedHashMap<>();
        for (var entry : entries) {
            map.putAll(entry);
        }
        return map;
    }

    private static Map<String, Object> prop(String name, String type, String description) {
        Map<String, Object> propDef = new LinkedHashMap<>();
        propDef.put("type", type);
        propDef.put("description", description);
        return Map.of(name, propDef);
    }

    /**
     * 嵌套对象参数：把子字段结构写进 JSON Schema，避免模型把内部字段平铺到上一层。
     */
    private static Map<String, Object> propObject(String name, String description,
                                                  Map<String, Object> properties, List<String> required) {
        return Map.of(name, objectSchema(description, properties, required));
    }

    /**
     * 对象数组参数：元素结构写进 items，避免模型把元素字段平铺或把整项包成字符串。
     */
    private static Map<String, Object> propObjectArray(String name, String description,
                                                       Map<String, Object> itemProperties,
                                                       List<String> itemRequired) {
        return arrayProp(name, description, objectSchema(null, itemProperties, itemRequired));
    }

    /**
     * 基础类型数组参数；不给 items 时模型容易塞进对象或字符串化 JSON。
     */
    private static Map<String, Object> propArray(String name, String description, String itemType) {
        Map<String, Object> item = new LinkedHashMap<>();
        item.put("type", itemType);
        if ("array".equals(itemType)) {
            // 元素本身是数组（如表格行），内层元素类型不约束
            item.put("items", new LinkedHashMap<>());
        }
        return arrayProp(name, description, item);
    }

    /**
     * 键值都是字符串的自由字典，如 HTTP 请求头。
     */
    private static Map<String, Object> propStringMap(String name, String description) {
        Map<String, Object> value = new LinkedHashMap<>();
        value.put("type", "string");
        Map<String, Object> propDef = new LinkedHashMap<>();
        propDef.put("type", "object");
        propDef.put("description", description);
        propDef.put("additionalProperties", value);
        return Map.of(name, propDef);
    }

    private static Map<String, Object> arrayProp(String name, String description, Map<String, Object> items) {
        Map<String, Object> propDef = new LinkedHashMap<>();
        propDef.put("type", "array");
        propDef.put("description", description);
        propDef.put("items", items);
        return Map.of(name, propDef);
    }

    private static Map<String, Object> objectSchema(String description, Map<String, Object> properties,
                                                    List<String> required) {
        Map<String, Object> schema = new LinkedHashMap<>();
        schema.put("type", "object");
        if (description != null) {
            schema.put("description", description);
        }
        if (properties != null && !properties.isEmpty()) {
            schema.put("properties", properties);
        }
        if (required != null && !required.isEmpty()) {
            schema.put("required", required);
        }
        return schema;
    }

    /**
     * 站点记录的过滤条件数组，query_site_records 与 aggregate_site_records 共用。
     */
    private static Map<String, Object> siteFilters() {
        return propObjectArray("filters", "过滤条件数组（可选），多个条件按且组合",
                props(
                        prop("field", "string", "表单字段名，或来源列 device/browser/os/ip/ua/referer"),
                        propEnum("op", "比较方式，默认 eq",
                                List.of("eq", "ne", "contains", "in", "gt", "gte", "lt", "lte"), "eq"),
                        prop("value", "string", "单个比较值，op=in 时不用它"),
                        propArray("values", "多值比较列表，op=in 时使用", "string")
                ),
                List.of("field", "op"));
    }

    private static Map<String, Object> propEnum(String name, String description, List<String> values, String defaultValue) {
        Map<String, Object> propDef = new LinkedHashMap<>();
        propDef.put("type", "string");
        propDef.put("description", description);
        propDef.put("enum", values);
        if (defaultValue != null) {
            propDef.put("default", defaultValue);
        }
        return Map.of(name, propDef);
    }

    private static Map<String, Object> propDefault(String name, String type, Object defaultValue, String description) {
        Map<String, Object> propDef = new LinkedHashMap<>();
        propDef.put("type", type);
        propDef.put("description", description);
        propDef.put("default", defaultValue);
        return Map.of(name, propDef);
    }
}
