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

package cn.xjbpm.rule.constant;

/**
 * 工具名常量。
 * <p>
 * 工具名同时出现在定义（{@code RuleFlowToolDefinitions}）、分发（{@code McpServerConfig}）、
 * 鉴权与子智能体种子中，拼写不一致会导致工具静默不可用。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
public final class ToolNames {

    public static final String SEARCH_KNOWLEDGE = "search_knowledge";
    public static final String LIST_KNOWLEDGE_BASES = "list_knowledge_bases";

    public static final String READ_UPLOADED_FILE = "read_uploaded_file";
    public static final String LIST_UPLOADED_FILES = "list_uploaded_files";
    public static final String PDF_READ_TEXT = "pdf_read_text";
    public static final String PDF_TO_IMAGE = "pdf_to_image";
    public static final String FETCH_URL = "fetch_url";
    public static final String READ_CACHED_PAGE = "read_cached_page";
    public static final String WRITE_FILE = "write_file";
    public static final String DOWNLOAD_FILE = "download_file";
    public static final String VISION_UNDERSTAND = "vision_understand";
    public static final String BAIDU_OCR = "baidu_ocr";
    public static final String GET_CURRENT_TIME = "get_current_time";
    public static final String SEND_MESSAGE = "send_message";

    public static final String LIST_RULEFLOWS = "list_ruleflows";
    public static final String GET_RULEFLOW_DEFINITION = "get_ruleflow_definition";
    public static final String VALIDATE_RULEFLOW_JSON = "validate_ruleflow_json";
    public static final String EXECUTE_RULEFLOW = "execute_ruleflow";
    public static final String RETRY_RULEFLOW = "retry_ruleflow";
    public static final String QUERY_RULEFLOW_RESULT = "query_ruleflow_result";
    public static final String DEPLOY_RULEFLOW = "deploy_ruleflow";
    public static final String DISABLE_RULEFLOW = "disable_ruleflow";

    public static final String LIST_DB_CONNECTIONS = "list_db_connections";
    public static final String LIST_DB_TABLES = "list_db_tables";
    public static final String DESCRIBE_DB_TABLE = "describe_db_table";
    public static final String QUERY_DB = "query_db";
    public static final String EXECUTE_DB_DDL = "execute_db_ddl";
    public static final String EXECUTE_DB_WRITE = "execute_db_write";

    public static final String LIST_SITES = "list_sites";
    public static final String CREATE_SITE = "create_site";
    public static final String UPDATE_SITE = "update_site";
    public static final String READ_SITE_FILE = "read_site_file";
    public static final String WRITE_SITE_FILE = "write_site_file";
    public static final String DELETE_SITE_FILE = "delete_site_file";
    public static final String LIST_SITE_FILES = "list_site_files";
    public static final String QUERY_SITE_RECORDS = "query_site_records";
    public static final String AGGREGATE_SITE_RECORDS = "aggregate_site_records";
    public static final String SAVE_SITE_FORM = "save_site_form";
    public static final String REMOVE_SITE_FORM = "remove_site_form";

    public static final String QUERY_EXECUTE_LOGS = "query_execute_logs";
    public static final String GET_EXECUTE_LOG_DETAIL = "get_execute_log_detail";

    public static final String LIST_MESSAGE_CHANNELS = "list_message_channels";

    public static final String WAIT_FOR = "wait_for";
    public static final String REPEAT_TOOL = "repeat_tool";
    public static final String PLAN_EXIT = "plan_exit";

    private ToolNames() {
    }
}
