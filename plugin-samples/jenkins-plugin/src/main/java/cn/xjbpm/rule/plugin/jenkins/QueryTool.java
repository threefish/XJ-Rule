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

package cn.xjbpm.rule.plugin.jenkins;

import cn.xjbpm.rule.plugin.api.PluginTool;

import javax.net.ssl.HostnameVerifier;
import javax.net.ssl.HttpsURLConnection;
import javax.net.ssl.SSLContext;
import javax.net.ssl.TrustManager;
import javax.net.ssl.X509TrustManager;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.io.Reader;
import java.net.HttpURLConnection;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.security.SecureRandom;
import java.security.cert.X509Certificate;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Comparator;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * Jenkins 只读查询（支持多实例）。
 * <p>
 * 控制台日志不直接塞进工具结果：拉取尾部并写入临时文件，返回 logId，
 * LLM 再用 log_search / log_page 分段读取。仅依赖 JDK，所有辅助类都嵌套在这里。
 */
public class QueryTool implements PluginTool {

    private static final String USER_AGENT = "XJ-Rule-JenkinsPlugin/1.0";
    private static final int MAX_JSON_CHARS = 2 * 1024 * 1024;
    private static final int MAX_LOG_TAIL_BYTES = 4 * 1024 * 1024;
    private static final int MAX_LOG_READ_BYTES = 32 * 1024 * 1024;
    private static final int PREVIEW_CHAR_BUDGET = 12000;
    private static final int PAGE_CHAR_BUDGET = 16000;
    private static final int SEARCH_CHAR_BUDGET = 16000;
    private static final int MAX_INSTANCES = 10;
    private static final int MAX_DYNAMIC_CHOICES = 200;
    private static final int MAX_DYNAMIC_PARAMETERS = 5;
    private static final long PROBE_OFFSET = 1024L * 1024 * 1024;

    private static final String JOB_LIST_TREE = "name,fullName,displayName,url,color,buildable,inQueue,_class,lastBuild[number]";
    private static final String JOB_DETAIL_TREE = "name,fullName,displayName,description,url,color,buildable,inQueue,_class,"
            + "healthReport[description,iconUrl,score],lastBuild[number,result,building,timestamp,duration,url],"
            + "lastSuccessfulBuild[number],lastFailedBuild[number],"
            + "property[parameterDefinitions[name,_class,type,description,defaultParameterValue[value],choices]]";
    private static final String BUILD_LIST_TREE = "number,result,building,timestamp,duration,displayName,url,description";
    private static final String BUILD_DETAIL_TREE = "number,result,building,timestamp,duration,displayName,fullDisplayName,"
            + "url,description,builtOn,"
            + "actions[causes[shortDescription,userId,userName],parameters[name,value]],"
            + "changeSet[items[commitId,msg,author[fullName]]]";
    private static final String QUEUE_ITEM_TREE = "id,why,cancelled,blocked,stuck,buildableStartMilliseconds,"
            + "executable[number,url],task[name,url]";
    private static final String QUEUE_LIST_TREE = "items[id,task[name,url],inQueueSince,why,blocked,stuck,cancelled]";
    private static final String COMPUTER_TREE = "computer[displayName,description,offline,offlineCauseReason,"
            + "numExecutors,busyExecutors,assignedLabels[name]]";

    private static final Pattern INSTANCE_NAME = Pattern.compile("^[A-Za-z0-9_-]{1,32}$");
    private static final Pattern LOG_ID = Pattern.compile("^[0-9a-f]{32}$");
    private static final Pattern QUEUE_ID = Pattern.compile("^\\d{1,19}$");
    private static final Pattern HTML_TITLE = Pattern.compile("(?is)<title[^>]*>(.*?)</title>");
    private static final Pattern HTML_OPTION = Pattern.compile(
            "(?is)<option\\b[^>]*\\bvalue\\s*=\\s*(?:\"([^\"]*)\"|'([^']*)')[^>]*>");
    private static final Pattern CONTROL = Pattern.compile("[\\x00-\\x1F\\x7F]");

    private static final char[] HEX = "0123456789ABCDEF".toCharArray();

    private static final SSLContext TRUST_ALL = trustAllContext();
    private static final HostnameVerifier TRUST_ALL_HOSTS = (host, session) -> true;

    private Map<String, Instance> instances = new LinkedHashMap<>();
    private String defaultInstance;
    private boolean insecureSkipTlsVerify;
    private int requestTimeoutSeconds = 10;
    private int inlineLogLines = 80;
    private int fetchLogLines = 3000;
    private int maxBuilds = 20;
    private String configError;
    private LogStore logStore = new LogStore(null);

    @Override
    public void configure(Map<String, Object> config) {
        Map<String, Object> values = config == null ? Map.of() : config;
        this.defaultInstance = text(values.get("defaultInstance"));
        this.insecureSkipTlsVerify = booleanValue(values.get("insecureSkipTlsVerify"), false);
        this.requestTimeoutSeconds = clamp(intValue(values.get("requestTimeoutSeconds"), 10), 3, 20);
        this.inlineLogLines = clamp(intValue(values.get("inlineLogLines"), 80), 10, 500);
        this.fetchLogLines = clamp(intValue(values.get("fetchLogLines"), 3000), 100, 50000);
        this.maxBuilds = clamp(intValue(values.get("maxBuilds"), 20), 1, 100);
        this.logStore = new LogStore(text(values.get("logStoreDir")));
        try {
            this.instances = parseInstances(values.get("instances"));
            this.configError = null;
        } catch (RuntimeException e) {
            this.instances = new LinkedHashMap<>();
            this.configError = e.getMessage();
        }
    }

    @Override
    public Object execute(Map<String, Object> args) throws Exception {
        Map<String, Object> values = args == null ? Map.of() : args;
        String action = lower(text(values.get("action")));
        if (action == null) {
            throw new IllegalArgumentException("缺少 action，可选：jobs/job_detail/builds/build_detail/console/"
                    + "log_search/log_page/queue/nodes/test_report");
        }
        if ("log_page".equals(action)) {
            return logPage(values);
        }
        if ("log_search".equals(action)) {
            return logSearch(values);
        }
        if (configError != null) {
            throw new IllegalStateException(configError);
        }
        Instance instance = requireInstance(values);
        Deadline deadline = new Deadline(20);
        Http http = new Http(instance);
        return switch (action) {
            case "jobs" -> jobs(http, instance, values, deadline);
            case "job_detail" -> jobDetail(http, instance, values, deadline);
            case "builds" -> builds(http, instance, values, deadline);
            case "build_detail" -> buildDetail(http, instance, values, deadline);
            case "console" -> console(http, instance, values, deadline);
            case "queue" -> queue(http, instance, values, deadline);
            case "nodes" -> nodes(http, instance, values, deadline);
            case "test_report" -> testReport(http, instance, values, deadline);
            default -> throw new IllegalArgumentException("不支持的 action：" + action
                    + "，可选：jobs/job_detail/builds/build_detail/console/log_search/log_page/queue/nodes/test_report");
        };
    }

    // ---------------------------------------------------------------- actions

    private Object jobs(Http http, Instance instance, Map<String, Object> args, Deadline deadline) {
        String folder = text(args.get("folder"));
        String view = text(args.get("view"));
        if (folder != null && view != null) {
            throw new IllegalArgumentException("folder 与 view 只能选一个");
        }
        int limit = clamp(intValue(args.get("limit"), 20), 1, 100);
        String keyword = lower(text(args.get("keyword")));
        String path;
        String scope;
        if (view != null) {
            if (view.contains("/")) {
                throw new IllegalArgumentException("view 名称不能包含 /");
            }
            path = "/view/" + encodeSegment(view, "view") + "/api/json?tree=jobs[" + JOB_LIST_TREE + "]{0,200}";
            scope = "view:" + view;
        } else if (folder != null) {
            path = jobPath(folder) + "/api/json?tree=jobs[" + JOB_LIST_TREE + "]{0,200}";
            scope = "folder:" + folder;
        } else {
            path = "/api/json?tree=jobs[" + JOB_LIST_TREE + "]{0,200}";
            scope = "root";
        }
        Map<String, Object> root = json(http.get(path, deadline), "读取 Job 列表");
        List<Map<String, Object>> items = new ArrayList<>();
        int matched = 0;
        for (Object raw : asList(root.get("jobs"))) {
            Map<String, Object> job = asMap(raw);
            String name = text(job.get("name"));
            String fullName = text(job.get("fullName"));
            if (name == null && fullName == null) {
                continue;
            }
            if (keyword != null) {
                String haystack = ((name == null ? "" : name) + " " + (fullName == null ? "" : fullName))
                        .toLowerCase(Locale.ROOT);
                if (!haystack.contains(keyword)) {
                    continue;
                }
            }
            matched++;
            if (items.size() >= limit) {
                continue;
            }
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("name", name);
            item.put("fullName", fullName == null ? name : fullName);
            item.put("type", jobType(text(job.get("_class"))));
            put(item, "displayName", text(job.get("displayName")));
            put(item, "color", text(job.get("color")));
            item.put("buildable", booleanValue(job.get("buildable"), false));
            item.put("inQueue", booleanValue(job.get("inQueue"), false));
            Map<String, Object> lastBuild = asMap(job.get("lastBuild"));
            put(item, "lastBuildNumber", lastBuild.get("number"));
            items.add(item);
        }
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("instance", instance.name);
        result.put("scope", scope);
        result.put("matched", matched);
        result.put("returned", items.size());
        result.put("jobs", items);
        if (matched > items.size()) {
            result.put("note", "已按 limit 截断；可用 folder 展开子目录或加 keyword 缩小范围");
        }
        return result;
    }

    private Object jobDetail(Http http, Instance instance, Map<String, Object> args, Deadline deadline) {
        String job = requireJob(args);
        String jobPath = jobPath(job);
        Map<String, Object> root = json(http.get(jobPath + "/api/json?tree=" + JOB_DETAIL_TREE, deadline),
                "读取 Job 详情");
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("instance", instance.name);
        result.put("job", textOr(root.get("fullName"), job));
        put(result, "name", text(root.get("name")));
        put(result, "displayName", text(root.get("displayName")));
        put(result, "description", text(root.get("description")));
        result.put("type", jobType(text(root.get("_class"))));
        result.put("buildable", booleanValue(root.get("buildable"), false));
        result.put("inQueue", booleanValue(root.get("inQueue"), false));
        put(result, "color", text(root.get("color")));
        put(result, "lastBuild", buildSummary(asMap(root.get("lastBuild"))));

        List<Map<String, Object>> health = new ArrayList<>();
        for (Object raw : asList(root.get("healthReport"))) {
            Map<String, Object> report = asMap(raw);
            Map<String, Object> item = new LinkedHashMap<>();
            put(item, "description", text(report.get("description")));
            put(item, "score", report.get("score"));
            health.add(item);
        }
        result.put("health", health);

        List<Map<String, Object>> parameters = new ArrayList<>();
        int dynamicFetched = 0;
        boolean dynamicFailed = false;
        for (Object rawProperty : asList(root.get("property"))) {
            Map<String, Object> property = asMap(rawProperty);
            for (Object rawDefinition : asList(property.get("parameterDefinitions"))) {
                Map<String, Object> definition = asMap(rawDefinition);
                String name = text(definition.get("name"));
                if (name == null) {
                    continue;
                }
                Map<String, Object> parameter = new LinkedHashMap<>();
                parameter.put("name", name);
                parameter.put("type", parameterType(definition));
                put(parameter, "description", text(definition.get("description")));
                put(parameter, "defaultValue", defaultValue(definition));
                String dynamicClass = dynamicValueClass(definition);
                if (dynamicClass != null) {
                    parameter.put("dynamic", true);
                    put(parameter, "gitKind", gitParameterKind(text(definition.get("type"))));
                    if (dynamicFetched < MAX_DYNAMIC_PARAMETERS) {
                        dynamicFetched++;
                        DynamicChoices dynamic = dynamicChoices(http, jobPath, dynamicClass, name, deadline);
                        if (!dynamic.values.isEmpty()) {
                            parameter.put("choices", dynamic.values);
                        }
                        if (dynamic.total > dynamic.values.size()) {
                            parameter.put("choicesTotal", dynamic.total);
                            parameter.put("choicesTruncated", true);
                        }
                        if (dynamic.error != null) {
                            parameter.put("choicesError", dynamic.error);
                            dynamicFailed = true;
                        }
                    } else {
                        parameter.put("choicesError", "Git 参数超过 " + MAX_DYNAMIC_PARAMETERS
                                + " 个，本次未拉取该参数的候选值；可直接传入分支/标签名触发");
                        dynamicFailed = true;
                    }
                } else {
                    List<String> choices = choices(definition);
                    if (!choices.isEmpty()) {
                        parameter.put("choices", choices);
                    }
                }
                parameter.put("sensitive", isSensitiveType(definition));
                parameters.add(parameter);
            }
        }
        result.put("parameters", parameters);
        if (parameters.isEmpty()) {
            result.put("note", "该 Job 没有构建参数，可直接触发");
        } else if (dynamicFailed) {
            result.put("note", "部分 Git Parameter 的分支/标签列表拉取失败，已回退为默认值；见对应参数的 choicesError");
        }
        return result;
    }

    private Object builds(Http http, Instance instance, Map<String, Object> args, Deadline deadline) {
        String job = requireJob(args);
        int limit = clamp(intValue(args.get("limit"), maxBuilds), 1, 100);
        String path = jobPath(job) + "/api/json?tree=builds[" + BUILD_LIST_TREE + "]{0," + limit + "}";
        Map<String, Object> root = json(http.get(path, deadline), "读取构建列表");
        List<Map<String, Object>> items = new ArrayList<>();
        for (Object raw : asList(root.get("builds"))) {
            Map<String, Object> item = buildSummary(asMap(raw));
            if (item != null) {
                items.add(item);
            }
        }
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("instance", instance.name);
        result.put("job", job);
        result.put("returned", items.size());
        result.put("builds", items);
        return result;
    }

    private Object buildDetail(Http http, Instance instance, Map<String, Object> args, Deadline deadline) {
        String job = requireJob(args);
        Integer requested = optionalInt(args.get("buildNumber"), 1, Integer.MAX_VALUE);
        String buildRef = requested == null ? "lastBuild" : String.valueOf(requested);
        Map<String, Object> root = json(http.get(jobPath(job) + "/" + buildRef + "/api/json?tree=" + BUILD_DETAIL_TREE,
                deadline), "读取构建详情");

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("instance", instance.name);
        result.put("job", job);
        int number = intValue(root.get("number"), requested == null ? 0 : requested);
        result.put("number", number);
        put(result, "result", text(root.get("result")));
        result.put("building", booleanValue(root.get("building"), false));
        put(result, "timestamp", root.get("timestamp"));
        put(result, "durationMillis", root.get("duration"));
        put(result, "displayName", text(root.get("displayName")));
        put(result, "url", text(root.get("url")));
        put(result, "builtOn", text(root.get("builtOn")));
        put(result, "description", text(root.get("description")));

        List<Map<String, Object>> causes = new ArrayList<>();
        List<Map<String, Object>> parametersUsed = new ArrayList<>();
        for (Object rawAction : asList(root.get("actions"))) {
            Map<String, Object> action = asMap(rawAction);
            for (Object rawCause : asList(action.get("causes"))) {
                Map<String, Object> cause = asMap(rawCause);
                if (cause.isEmpty()) {
                    continue;
                }
                Map<String, Object> item = new LinkedHashMap<>();
                put(item, "shortDescription", text(cause.get("shortDescription")));
                put(item, "userName", text(cause.get("userName")));
                put(item, "userId", text(cause.get("userId")));
                causes.add(item);
            }
            for (Object rawParameter : asList(action.get("parameters"))) {
                Map<String, Object> parameter = asMap(rawParameter);
                String name = text(parameter.get("name"));
                if (name == null) {
                    continue;
                }
                Map<String, Object> item = new LinkedHashMap<>();
                item.put("name", name);
                put(item, "value", parameter.get("value"));
                parametersUsed.add(item);
            }
        }
        result.put("causes", causes);
        result.put("parametersUsed", parametersUsed);

        Map<String, Object> changeSet = asMap(root.get("changeSet"));
        List<Map<String, Object>> changes = new ArrayList<>();
        for (Object rawItem : asList(changeSet.get("items"))) {
            if (changes.size() >= 20) {
                break;
            }
            Map<String, Object> item = asMap(rawItem);
            Map<String, Object> change = new LinkedHashMap<>();
            put(change, "commitId", truncate(text(item.get("commitId")), 40));
            put(change, "message", truncateLine(text(item.get("msg")), 200));
            put(change, "author", text(asMap(item.get("author")).get("fullName")));
            changes.add(change);
        }
        result.put("changeSet", changes);

        if (booleanValue(args.get("includeStages"), true) && number > 0) {
            attachStages(result, http, job, number, deadline);
        }
        return result;
    }

    private void attachStages(Map<String, Object> result, Http http, String job, int number, Deadline deadline) {
        HttpResponse response = http.get(jobPath(job) + "/" + number + "/wfapi/describe", deadline);
        if (response.status == 404) {
            result.put("stagesAvailable", false);
            result.put("stagesNote", "该构建没有 Pipeline 阶段信息（非 Pipeline Job 或 workflow-api 未启用）");
            return;
        }
        if (response.status < 200 || response.status >= 300) {
            result.put("stagesAvailable", false);
            result.put("stagesNote", "wfapi 不可用（HTTP " + response.status + "）");
            return;
        }
        try {
            Map<String, Object> root = asMap(Json.parse(response.body));
            List<Map<String, Object>> stages = new ArrayList<>();
            for (Object raw : asList(root.get("stages"))) {
                if (stages.size() >= 30) {
                    break;
                }
                Map<String, Object> stage = asMap(raw);
                Map<String, Object> item = new LinkedHashMap<>();
                put(item, "name", text(stage.get("name")));
                put(item, "status", text(stage.get("status")));
                put(item, "durationMillis", stage.get("durationMillis"));
                Map<String, Object> error = asMap(stage.get("error"));
                put(item, "error", truncateLine(text(error.get("message")), 200));
                stages.add(item);
            }
            result.put("stagesAvailable", true);
            result.put("stages", stages);
        } catch (RuntimeException e) {
            result.put("stagesAvailable", false);
            result.put("stagesNote", "阶段信息解析失败：" + e.getMessage());
        }
    }

    private Object console(Http http, Instance instance, Map<String, Object> args, Deadline deadline) {
        String job = requireJob(args);
        Integer requested = optionalInt(args.get("buildNumber"), 1, Integer.MAX_VALUE);
        String buildRef = requested == null ? "lastBuild" : String.valueOf(requested);
        Map<String, Object> build = json(http.get(jobPath(job) + "/" + buildRef + "/api/json?tree=number,building,result",
                deadline), "读取构建信息");
        int number = intValue(build.get("number"), requested == null ? 0 : requested);
        if (number <= 0) {
            throw new IllegalStateException("无法确定构建号：该 Job 可能还没有任何构建");
        }
        boolean building = booleanValue(build.get("building"), false);
        String buildResult = text(build.get("result"));
        String base = jobPath(job) + "/" + number;

        Long requestedOffset = optionalLong(args.get("startOffset"), 0, PROBE_OFFSET);
        long start = 0;
        boolean headTruncated = false;
        boolean probeFallback = false;
        if (requestedOffset != null) {
            start = requestedOffset;
            headTruncated = start > 0;
        } else {
            HttpResponse probe = http.probe(base + "/logText/progressiveText?start=" + PROBE_OFFSET, deadline);
            if (probe.status == 404) {
                throw new ApiException(404, "构建 #" + number + " 不存在，或当前用户没有读取权限");
            }
            check(probe, "读取控制台日志");
            Long totalBytes = probe.xTextSize;
            if (totalBytes != null && totalBytes > 0) {
                start = Math.max(0, totalBytes - MAX_LOG_TAIL_BYTES);
                headTruncated = start > 0;
            } else {
                probeFallback = true;
            }
        }

        LogChunk chunk = http.getLog(base + "/logText/progressiveText?start=" + start,
                MAX_LOG_READ_BYTES, MAX_LOG_TAIL_BYTES, deadline);
        if (chunk.status == 404) {
            throw new ApiException(404, "构建 #" + number + " 的控制台日志不存在（构建可能尚未开始输出）");
        }
        check(chunk, "读取控制台日志");

        String logText = chunk.text;
        if (start > 0) {
            int firstBreak = logText.indexOf('\n');
            if (firstBreak >= 0) {
                logText = logText.substring(firstBreak + 1);
            }
        }
        List<String> lines = splitLines(logText);
        int readLines = lines.size();
        if (lines.size() > fetchLogLines) {
            lines = new ArrayList<>(lines.subList(lines.size() - fetchLogLines, lines.size()));
        }
        int errors = 0;
        int warns = 0;
        for (String line : lines) {
            String lowerLine = line.toLowerCase(Locale.ROOT);
            if (lowerLine.contains("error") || lowerLine.contains("exception")
                    || lowerLine.contains("failed") || lowerLine.contains("fatal")) {
                errors++;
            }
            if (lowerLine.contains("warn")) {
                warns++;
            }
        }

        long endOffset = start + chunk.bytesRead;
        boolean moreData = Boolean.TRUE.equals(chunk.moreData);
        Map<String, Object> extra = new LinkedHashMap<>();
        extra.put("startOffset", start);
        extra.put("endOffset", endOffset);
        put(extra, "totalBytes", chunk.xTextSize);
        extra.put("building", building);
        put(extra, "buildResult", buildResult);
        extra.put("headTruncated", headTruncated);
        extra.put("truncated", chunk.truncated);
        extra.put("moreData", moreData);
        LogStore.Written written;
        try {
            written = logStore.write(instance.name, job, number, lines, extra);
        } catch (IOException e) {
            throw new IllegalStateException("日志落盘失败：" + e.getMessage() + "。请检查 logStoreDir 配置与目录权限");
        }

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("instance", instance.name);
        result.put("job", job);
        result.put("buildNumber", number);
        put(result, "buildResult", buildResult);
        result.put("building", building);
        result.put("logId", written.logId);
        result.put("totalLines", written.totalLines);
        result.put("readLines", readLines);
        result.put("bytes", written.bytes);
        result.put("startOffset", start);
        result.put("endOffset", endOffset);
        put(result, "totalBytes", chunk.xTextSize);
        result.put("headTruncated", headTruncated);
        result.put("lineLimitApplied", readLines > lines.size());
        result.put("truncated", chunk.truncated);
        result.put("partial", chunk.truncated || moreData);
        result.put("eof", !building && !moreData);
        result.put("nextOffset", endOffset);
        result.put("errors", errors);
        result.put("warns", warns);
        result.put("preview", preview(lines));
        if (probeFallback) {
            result.put("tailFromStartFallback", true);
        }
        result.put("hint", "这里只有日志尾部摘要。用 action=log_search 检索关键字，或 action=log_page 翻页；"
                + "未检索不要声称看过完整日志。");
        return result;
    }

    private Object logPage(Map<String, Object> args) {
        String logId = requireLogId(args);
        int startLine = clamp(intValue(args.get("startLine"), 1), 1, Integer.MAX_VALUE);
        int lineCount = clamp(intValue(args.get("lineCount"), 200), 1, 1000);
        List<String> lines = logStore.readLines(logId);
        int total = lines.size();
        if (total == 0) {
            Map<String, Object> empty = new LinkedHashMap<>();
            empty.put("logId", logId);
            empty.put("totalLines", 0);
            empty.put("lines", List.of());
            empty.put("eof", true);
            return empty;
        }
        if (startLine > total) {
            throw new IllegalArgumentException("startLine=" + startLine + " 超过日志总行数 " + total);
        }
        int from = startLine - 1;
        int to = Math.min(total, from + lineCount);
        List<String> page = new ArrayList<>();
        int chars = 0;
        int end = from;
        for (int index = from; index < to; index++) {
            String line = lines.get(index);
            if (!page.isEmpty() && chars + line.length() + 1 > PAGE_CHAR_BUDGET) {
                break;
            }
            page.add(line);
            chars += line.length() + 1;
            end = index + 1;
        }
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("logId", logId);
        result.put("totalLines", total);
        result.put("startLine", startLine);
        result.put("endLine", end);
        result.put("lineCount", page.size());
        result.put("nextStartLine", end < total ? end + 1 : null);
        result.put("eof", end >= total);
        result.put("lines", page);
        return result;
    }

    private Object logSearch(Map<String, Object> args) {
        String logId = requireLogId(args);
        String keyword = text(args.get("keyword"));
        if (keyword == null) {
            throw new IllegalArgumentException("log_search 需要 keyword");
        }
        int contextLines = clamp(intValue(args.get("contextLines"), 2), 0, 5);
        int maxMatches = clamp(intValue(args.get("maxMatches"), 20), 1, 100);
        List<String> lines = logStore.readLines(logId);
        String needle = keyword.toLowerCase(Locale.ROOT);
        List<Map<String, Object>> matches = new ArrayList<>();
        int totalMatches = 0;
        int budget = 0;
        for (int index = 0; index < lines.size(); index++) {
            String line = lines.get(index);
            if (!line.toLowerCase(Locale.ROOT).contains(needle)) {
                continue;
            }
            totalMatches++;
            if (matches.size() >= maxMatches || budget >= SEARCH_CHAR_BUDGET) {
                continue;
            }
            Map<String, Object> match = new LinkedHashMap<>();
            match.put("line", index + 1);
            match.put("text", truncateLine(line, 500));
            List<Map<String, Object>> context = new ArrayList<>();
            int before = Math.max(0, index - contextLines);
            int after = Math.min(lines.size() - 1, index + contextLines);
            for (int cursor = before; cursor <= after; cursor++) {
                Map<String, Object> item = new LinkedHashMap<>();
                item.put("line", cursor + 1);
                item.put("text", truncateLine(lines.get(cursor), 500));
                context.add(item);
                budget += lines.get(cursor).length() + 16;
            }
            match.put("context", context);
            matches.add(match);
        }
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("logId", logId);
        result.put("keyword", keyword);
        result.put("totalLines", lines.size());
        result.put("totalMatches", totalMatches);
        result.put("returned", matches.size());
        result.put("truncated", totalMatches > matches.size());
        result.put("matches", matches);
        return result;
    }

    private Object queue(Http http, Instance instance, Map<String, Object> args, Deadline deadline) {
        String queueId = text(args.get("queueId"));
        if (queueId != null) {
            if (!QUEUE_ID.matcher(queueId).matches()) {
                throw new IllegalArgumentException("queueId 应为数字");
            }
            HttpResponse response = http.get("/queue/item/" + queueId + "/api/json?tree=" + QUEUE_ITEM_TREE, deadline);
            if (response.status == 404) {
                throw new ApiException(404, "队列项 #" + queueId + " 已不存在（可能已分配构建、完成或取消）");
            }
            Map<String, Object> root = json(response, "读取队列项");
            Map<String, Object> task = asMap(root.get("task"));
            Map<String, Object> executable = asMap(root.get("executable"));
            Map<String, Object> result = new LinkedHashMap<>();
            result.put("instance", instance.name);
            result.put("queueId", queueId);
            result.put("state", queueState(root, executable));
            put(result, "why", text(root.get("why")));
            put(result, "blocked", root.get("blocked"));
            put(result, "stuck", root.get("stuck"));
            put(result, "cancelled", root.get("cancelled"));
            put(result, "jobName", text(task.get("name")));
            put(result, "buildNumber", executable.get("number"));
            put(result, "buildUrl", text(executable.get("url")));
            if (executable.get("number") == null && !booleanValue(root.get("cancelled"), false)) {
                result.put("hint", "构建尚未开始；稍后再次查询 queueId，进入构建后返回 buildNumber");
            }
            return result;
        }

        String job = requireJob(args);
        Map<String, Object> root = json(http.get("/queue/api/json?tree=" + QUEUE_LIST_TREE, deadline),
                "读取构建队列");
        String expected = jobPath(job);
        String lastName = job.contains("/") ? job.substring(job.lastIndexOf('/') + 1) : job;
        List<Map<String, Object>> items = new ArrayList<>();
        for (Object raw : asList(root.get("items"))) {
            Map<String, Object> item = asMap(raw);
            Map<String, Object> task = asMap(item.get("task"));
            String taskUrl = text(task.get("url"));
            String taskName = text(task.get("name"));
            boolean match = (taskUrl != null && taskUrl.contains(expected))
                    || (taskName != null && taskName.equals(lastName));
            if (!match) {
                continue;
            }
            Map<String, Object> entry = new LinkedHashMap<>();
            put(entry, "queueId", item.get("id"));
            put(entry, "jobName", taskName);
            entry.put("state", queueState(item, Map.of()));
            put(entry, "why", text(item.get("why")));
            put(entry, "inQueueSince", item.get("inQueueSince"));
            items.add(entry);
        }
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("instance", instance.name);
        result.put("job", job);
        result.put("matched", items.size());
        result.put("items", items);
        if (items.isEmpty()) {
            result.put("hint", "该 Job 当前没有排队项");
        }
        return result;
    }

    private Object nodes(Http http, Instance instance, Map<String, Object> args, Deadline deadline) {
        int limit = clamp(intValue(args.get("limit"), 50), 1, 100);
        Map<String, Object> root = json(http.get("/computer/api/json?tree=" + COMPUTER_TREE, deadline),
                "读取节点列表");
        List<Map<String, Object>> items = new ArrayList<>();
        int offline = 0;
        int totalExecutors = 0;
        int busyExecutors = 0;
        int matched = 0;
        for (Object raw : asList(root.get("computer"))) {
            Map<String, Object> computer = asMap(raw);
            matched++;
            boolean isOffline = booleanValue(computer.get("offline"), false);
            int executors = intValue(computer.get("numExecutors"), 0);
            int busy = intValue(computer.get("busyExecutors"), 0);
            if (isOffline) {
                offline++;
            }
            totalExecutors += executors;
            busyExecutors += busy;
            if (items.size() >= limit) {
                continue;
            }
            Map<String, Object> item = new LinkedHashMap<>();
            put(item, "displayName", text(computer.get("displayName")));
            put(item, "description", text(computer.get("description")));
            item.put("offline", isOffline);
            put(item, "offlineCauseReason", text(computer.get("offlineCauseReason")));
            item.put("numExecutors", executors);
            item.put("busyExecutors", busy);
            List<String> labels = new ArrayList<>();
            for (Object rawLabel : asList(computer.get("assignedLabels"))) {
                String label = text(asMap(rawLabel).get("name"));
                if (label != null) {
                    labels.add(label);
                }
            }
            item.put("labels", labels);
            items.add(item);
        }
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("instance", instance.name);
        result.put("totalNodes", matched);
        result.put("offlineNodes", offline);
        result.put("totalExecutors", totalExecutors);
        result.put("busyExecutors", busyExecutors);
        result.put("returned", items.size());
        result.put("nodes", items);
        return result;
    }

    private Object testReport(Http http, Instance instance, Map<String, Object> args, Deadline deadline) {
        String job = requireJob(args);
        Integer requested = optionalInt(args.get("buildNumber"), 1, Integer.MAX_VALUE);
        String buildRef = requested == null ? "lastBuild" : String.valueOf(requested);
        int maxFailures = clamp(intValue(args.get("maxFailures"), 20), 1, 50);
        String path = jobPath(job) + "/" + buildRef + "/testReport/api/json?tree="
                + "suites[name,duration,failCount,skipCount,totalCount,"
                + "cases[name,className,duration,status,errorDetails]]";
        HttpResponse response = http.get(path, deadline);
        if (response.status == 404) {
            Map<String, Object> result = new LinkedHashMap<>();
            result.put("instance", instance.name);
            result.put("job", job);
            result.put("testReportAvailable", false);
            result.put("message", "该构建没有测试报告（未发布 JUnit 结果，或构建/报告不存在）");
            return result;
        }
        Map<String, Object> root = json(response, "读取测试报告");

        int total = 0;
        int failed = 0;
        int skipped = 0;
        int duration = 0;
        List<Map<String, Object>> suites = new ArrayList<>();
        List<Map<String, Object>> failures = new ArrayList<>();
        for (Object rawSuite : asList(root.get("suites"))) {
            Map<String, Object> suite = asMap(rawSuite);
            int suiteTotal = intValue(suite.get("totalCount"), 0);
            int suiteFailed = intValue(suite.get("failCount"), 0);
            int suiteSkipped = intValue(suite.get("skipCount"), 0);
            total += suiteTotal;
            failed += suiteFailed;
            skipped += suiteSkipped;
            duration += intValue(suite.get("duration"), 0);
            if (suites.size() < 20) {
                Map<String, Object> item = new LinkedHashMap<>();
                put(item, "name", text(suite.get("name")));
                item.put("totalCount", suiteTotal);
                item.put("failCount", suiteFailed);
                item.put("skipCount", suiteSkipped);
                suites.add(item);
            }
            for (Object rawCase : asList(suite.get("cases"))) {
                Map<String, Object> testCase = asMap(rawCase);
                String status = text(testCase.get("status"));
                if (status == null || !(status.equalsIgnoreCase("FAILED") || status.equalsIgnoreCase("REGRESSION"))) {
                    continue;
                }
                if (failures.size() >= maxFailures) {
                    continue;
                }
                Map<String, Object> item = new LinkedHashMap<>();
                put(item, "className", text(testCase.get("className")));
                put(item, "name", text(testCase.get("name")));
                put(item, "durationMillis", testCase.get("duration"));
                put(item, "status", status);
                put(item, "errorDetails", truncate(redact(text(testCase.get("errorDetails"))), 2000));
                failures.add(item);
            }
        }
        int rootTotal = intValue(root.get("totalCount"), 0);
        int rootFailed = intValue(root.get("failCount"), 0);
        int rootSkipped = intValue(root.get("skipCount"), 0);
        if (rootTotal > 0 || rootFailed > 0) {
            total = rootTotal;
            failed = rootFailed;
            skipped = rootSkipped;
        }
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("instance", instance.name);
        result.put("job", job);
        result.put("testReportAvailable", true);
        result.put("totalCount", total);
        result.put("failCount", failed);
        result.put("skipCount", skipped);
        result.put("durationMillis", duration);
        result.put("returnedFailures", failures.size());
        result.put("truncated", failed > failures.size());
        result.put("suites", suites);
        result.put("failures", failures);
        return result;
    }

    // ---------------------------------------------------------------- instance config

    private Instance requireInstance(Map<String, Object> args) {
        String requested = text(args.get("instance"));
        Instance instance;
        if (requested != null) {
            instance = instances.get(requested);
            if (instance == null) {
                throw new IllegalArgumentException("未知实例：" + requested + "。可用实例：" + names());
            }
        } else if (defaultInstance != null) {
            instance = instances.get(defaultInstance);
            if (instance == null) {
                throw new IllegalArgumentException("defaultInstance 配置为 " + defaultInstance
                        + "，但实例列表中没有它。可用实例：" + names());
            }
        } else if (instances.size() == 1) {
            instance = instances.values().iterator().next();
        } else if (instances.isEmpty()) {
            throw new IllegalStateException(configError != null ? configError : "未配置 Jenkins 实例");
        } else {
            throw new IllegalArgumentException("存在多个 Jenkins 实例，请用 instance 指定：" + names());
        }
        if (instance.token == null) {
            throw new IllegalStateException("实例 " + instance.name + " 未配置 API Token：请在插件管理 > 配置 > 实例表格的 "
                    + "API Token 列补上");
        }
        return instance;
    }

    private String names() {
        return instances.isEmpty() ? "（无）" : String.join("、", instances.keySet());
    }

    private static Map<String, Instance> parseInstances(Object raw) {
        if (!(raw instanceof List<?> rows) || rows.isEmpty()) {
            throw new IllegalArgumentException("未配置 Jenkins 实例：请在插件管理 > 配置 > 实例表格中至少添加一个实例");
        }
        Map<String, Instance> result = new LinkedHashMap<>();
        int index = 0;
        for (Object element : rows) {
            index++;
            if (!(element instanceof Map<?, ?> row)) {
                throw new IllegalArgumentException("实例配置第 " + index + " 行格式错误");
            }
            String name = text(row.get("name"));
            if (name == null) {
                throw new IllegalArgumentException("实例配置第 " + index + " 行：名称不能为空");
            }
            if (!INSTANCE_NAME.matcher(name).matches()) {
                throw new IllegalArgumentException("实例 " + name + "：名称只能用字母、数字、下划线、短横线（1-32 位）");
            }
            if (result.containsKey(name)) {
                throw new IllegalArgumentException("实例 " + name + " 重复");
            }
            String baseUrl = normalizeBaseUrl(text(row.get("url")), name);
            String username = text(row.get("username"));
            if (username == null) {
                throw new IllegalArgumentException("实例 " + name + "：用户名不能为空");
            }
            if (username.contains(":")) {
                throw new IllegalArgumentException("实例 " + name + "：用户名不能包含冒号");
            }
            String token = text(row.get("token"));
            boolean allowTrigger = booleanValue(row.get("allowTrigger"), false);
            result.put(name, new Instance(name, baseUrl, username, token, allowTrigger));
            if (result.size() > MAX_INSTANCES) {
                throw new IllegalArgumentException("实例数量超过上限 " + MAX_INSTANCES + " 个");
            }
        }
        return result;
    }

    private static String normalizeBaseUrl(String raw, String instanceName) {
        String prefix = "实例 " + instanceName + "：";
        String value = raw == null ? "" : raw.trim();
        if (value.isEmpty()) {
            throw new IllegalArgumentException(prefix + "地址不能为空");
        }
        int jobIndex = value.indexOf("/job/");
        int viewIndex = value.indexOf("/view/");
        int cut = -1;
        if (jobIndex >= 0) {
            cut = jobIndex;
        }
        if (viewIndex >= 0 && (cut < 0 || viewIndex < cut)) {
            cut = viewIndex;
        }
        if (cut >= 0) {
            value = value.substring(0, cut);
        }
        while (value.endsWith("/")) {
            value = value.substring(0, value.length() - 1);
        }
        URI uri;
        try {
            uri = URI.create(value);
        } catch (RuntimeException e) {
            throw new IllegalArgumentException(prefix + "地址不是合法 URL");
        }
        String scheme = uri.getScheme();
        if (scheme == null || uri.getHost() == null
                || !(scheme.equalsIgnoreCase("http") || scheme.equalsIgnoreCase("https"))) {
            throw new IllegalArgumentException(prefix + "地址必须是 http(s)，例如 https://jenkins.example.com");
        }
        if (uri.getUserInfo() != null) {
            throw new IllegalArgumentException(prefix + "地址不要包含用户名密码");
        }
        if (uri.getQuery() != null || uri.getFragment() != null) {
            throw new IllegalArgumentException(prefix + "地址不要包含 ? 或 #");
        }
        String path = uri.getRawPath() == null ? "" : uri.getRawPath();
        if (path.contains("..")) {
            throw new IllegalArgumentException(prefix + "地址路径不能包含 ..");
        }
        return scheme.toLowerCase(Locale.ROOT) + "://" + uri.getRawAuthority() + path;
    }

    // ---------------------------------------------------------------- paths

    private static String jobPath(String fullName) {
        String value = fullName == null ? "" : fullName.trim();
        if (value.isEmpty()) {
            throw new IllegalArgumentException("缺少 job（fullName，如 team/backend/app）");
        }
        String lowered = value.toLowerCase(Locale.ROOT);
        if (lowered.contains("://") || lowered.startsWith("http:") || lowered.startsWith("https:")) {
            throw new IllegalArgumentException("job 请传 fullName（如 team/backend/app），不要传完整 URL");
        }
        if (value.startsWith("/") || value.endsWith("/") || value.contains("//")) {
            throw new IllegalArgumentException("job 格式不正确：不要以 / 开头或结尾，也不要包含 //");
        }
        if (value.length() > 800) {
            throw new IllegalArgumentException("job 名称过长");
        }
        String[] segments = value.split("/", -1);
        if (segments.length > 8) {
            throw new IllegalArgumentException("job 层级过深（最多 8 层）");
        }
        StringBuilder builder = new StringBuilder();
        for (String segment : segments) {
            builder.append("/job/").append(encodeSegment(segment, "job"));
        }
        return builder.toString();
    }

    private static String encodeSegment(String raw, String label) {
        String value = raw == null ? "" : raw.trim();
        if (value.isEmpty() || value.equals(".") || value.equals("..")) {
            throw new IllegalArgumentException(label + " 名称不合法：" + raw);
        }
        if (value.length() > 200) {
            throw new IllegalArgumentException(label + " 名称过长：" + truncate(raw, 40));
        }
        if (CONTROL.matcher(value).find() || value.indexOf('\\') >= 0 || value.indexOf('?') >= 0
                || value.indexOf('#') >= 0 || value.indexOf('%') >= 0 || value.indexOf('|') >= 0) {
            throw new IllegalArgumentException(label + " 名称包含非法字符：" + truncate(raw, 60));
        }
        StringBuilder builder = new StringBuilder();
        for (byte rawByte : value.getBytes(StandardCharsets.UTF_8)) {
            int current = rawByte & 0xff;
            if ((current >= 'a' && current <= 'z') || (current >= 'A' && current <= 'Z')
                    || (current >= '0' && current <= '9') || current == '-' || current == '_'
                    || current == '.' || current == '~') {
                builder.append((char) current);
            } else {
                builder.append('%').append(HEX[current >> 4]).append(HEX[current & 0x0f]);
            }
        }
        return builder.toString();
    }

    private static String requireJob(Map<String, Object> args) {
        String job = text(args.get("job"));
        if (job == null) {
            throw new IllegalArgumentException("缺少 job（fullName，如 team/backend/app）");
        }
        return job;
    }

    private static String requireLogId(Map<String, Object> args) {
        String logId = text(args.get("logId"));
        if (logId == null || !LOG_ID.matcher(logId).matches()) {
            throw new IllegalArgumentException("logId 不合法；请先执行 action=console 获取 logId");
        }
        return logId;
    }

    private static String jobType(String className) {
        String value = className == null ? "" : className.toLowerCase(Locale.ROOT);
        if (value.contains("multibranch") || value.contains("organizationfolder")) {
            return "multibranch";
        }
        if (value.contains("folder")) {
            return "folder";
        }
        return "job";
    }

    private static String queueState(Map<String, Object> item, Map<String, Object> executable) {
        if (booleanValue(item.get("cancelled"), false)) {
            return "CANCELLED";
        }
        if (executable.get("number") != null) {
            return "STARTED";
        }
        if (booleanValue(item.get("blocked"), false) || booleanValue(item.get("stuck"), false)) {
            return "BLOCKED";
        }
        return "WAITING";
    }

    private static Map<String, Object> buildSummary(Map<String, Object> build) {
        if (build == null || build.isEmpty() || build.get("number") == null) {
            return null;
        }
        Map<String, Object> item = new LinkedHashMap<>();
        put(item, "number", build.get("number"));
        put(item, "result", text(build.get("result")));
        item.put("building", booleanValue(build.get("building"), false));
        put(item, "timestamp", build.get("timestamp"));
        put(item, "durationMillis", build.get("duration"));
        put(item, "displayName", text(build.get("displayName")));
        put(item, "url", text(build.get("url")));
        return item;
    }

    // ---------------------------------------------------------------- parameters

    private static String parameterType(Map<String, Object> definition) {
        String raw = text(definition.get("_class"));
        if (raw == null) {
            raw = text(definition.get("type"));
        }
        if (raw == null) {
            return "unknown";
        }
        int dot = raw.lastIndexOf('.');
        return dot >= 0 ? raw.substring(dot + 1) : raw;
    }

    private static boolean isSensitiveType(Map<String, Object> definition) {
        String haystack = (parameterType(definition) + " " + Objects.toString(definition.get("_class"), "")
                + " " + Objects.toString(definition.get("type"), "")).toLowerCase(Locale.ROOT);
        return haystack.contains("passwordparameter") || haystack.contains("fileparameter")
                || haystack.contains("credentials") || haystack.contains("runparameter")
                || haystack.contains("patchparameter");
    }

    private static List<String> choices(Map<String, Object> definition) {
        List<String> result = new ArrayList<>();
        for (Object raw : asList(definition.get("choices"))) {
            String value = raw == null ? null : String.valueOf(raw);
            if (value != null && !value.isEmpty() && result.size() < 100) {
                result.add(value);
            }
        }
        return result;
    }

    private static String defaultValue(Map<String, Object> definition) {
        Map<String, Object> defaultValue = asMap(definition.get("defaultParameterValue"));
        Object value = defaultValue.get("value");
        return value == null ? null : String.valueOf(value);
    }

    /**
     * Git Parameter 插件（含 List Git Branches）的分支/标签候选值不在参数定义里，
     * 必须通过 Job 级 descriptorByName 的 fillValueItems 动态获取。
     */
    private static String dynamicValueClass(Map<String, Object> definition) {
        String className = text(definition.get("_class"));
        if (className == null) {
            return null;
        }
        String lower = className.toLowerCase(Locale.ROOT);
        return lower.contains("gitparameter") || lower.contains("listgitbranches") ? className : null;
    }

    private static String gitParameterKind(String raw) {
        String type = raw == null ? "" : raw.toUpperCase(Locale.ROOT);
        return switch (type) {
            case "PT_BRANCH" -> "branch";
            case "PT_TAG" -> "tag";
            case "PT_BRANCH_TAG" -> "branchOrTag";
            case "PT_REVISION" -> "revision";
            case "PT_PULL_REQUEST" -> "pullRequest";
            default -> null;
        };
    }

    private DynamicChoices dynamicChoices(Http http, String jobPath, String className, String parameterName,
                                          Deadline deadline) {
        String path = jobPath + "/descriptorByName/" + encodeSegment(className, "参数类名")
                + "/fillValueItems?param=" + encodeSegment(parameterName, "参数名");
        HttpResponse response;
        try {
            response = http.get(path, deadline);
        } catch (RuntimeException e) {
            return DynamicChoices.failed(truncateLine(redact(messageOf(e)), 300));
        }
        if (response.status < 200 || response.status >= 300) {
            String detail;
            if (response.status == 404) {
                detail = "Jenkins 未提供该参数类的动态取值接口（Git Parameter 插件可能未安装或版本过旧）";
            } else if (isRedirect(response.status)) {
                detail = "接口返回重定向，可能是登录状态或反向代理问题";
            } else {
                detail = truncateLine(apiMessage(response), 240);
            }
            return DynamicChoices.failed("HTTP " + response.status + "：" + detail);
        }
        List<String> values;
        List<String> errors;
        try {
            if (isHtml(response.contentType, response.body)) {
                values = htmlOptionValues(response.body);
                errors = values.isEmpty()
                        ? List.of("Jenkins 返回了 HTML 页面"
                        + (htmlTitle(response.body).isEmpty() ? "" : "（" + htmlTitle(response.body) + "）")
                        + "，未解析到分支/标签值")
                        : List.of();
            } else {
                Map<String, Object> root = asMap(Json.parse(response.body));
                values = optionValues(root.get("values"));
                errors = errorMessages(root.get("errors"));
            }
        } catch (RuntimeException e) {
            return DynamicChoices.failed(truncateLine(redact("响应无法解析：" + messageOf(e)), 300));
        }
        List<String> unique = new ArrayList<>(new LinkedHashSet<>(values));
        int total = unique.size();
        if (total > MAX_DYNAMIC_CHOICES) {
            unique = new ArrayList<>(unique.subList(0, MAX_DYNAMIC_CHOICES));
        }
        String error = null;
        if (!errors.isEmpty()) {
            error = truncateLine(redact(String.join("；", errors)), 300);
        } else if (total == 0) {
            error = "Jenkins 未返回任何分支/标签值；请确认 Job 的 SCM 凭据可访问仓库，且参数名称正确";
        }
        return new DynamicChoices(unique, total, error);
    }

    private static List<String> optionValues(Object rawValues) {
        List<String> result = new ArrayList<>();
        for (Object raw : asList(rawValues)) {
            String value;
            if (raw instanceof Map<?, ?> map) {
                value = text(map.get("value"));
                if (value == null) {
                    value = text(map.get("name"));
                }
            } else {
                value = text(raw);
            }
            if (value != null) {
                result.add(value);
            }
        }
        return result;
    }

    private static List<String> errorMessages(Object rawErrors) {
        List<String> result = new ArrayList<>();
        for (Object raw : asList(rawErrors)) {
            String value = text(raw);
            if (value != null) {
                result.add(value.replaceAll("(?i)<br\\s*/?>", " "));
            }
        }
        return result;
    }

    private static List<String> htmlOptionValues(String body) {
        List<String> result = new ArrayList<>();
        if (body == null) {
            return result;
        }
        Matcher matcher = HTML_OPTION.matcher(body);
        while (matcher.find() && result.size() < 10000) {
            String value = htmlUnescape(firstNonNull(matcher.group(1), matcher.group(2))).trim();
            if (!value.isEmpty()) {
                result.add(value);
            }
        }
        return result;
    }

    private static String htmlUnescape(String value) {
        if (value == null) {
            return "";
        }
        return value.replace("&quot;", "\"").replace("&#39;", "'").replace("&#x27;", "'")
                .replace("&lt;", "<").replace("&gt;", ">").replace("&amp;", "&");
    }

    private static String messageOf(Throwable error) {
        String message = error.getMessage();
        return message == null || message.isBlank() ? error.getClass().getSimpleName() : message;
    }

    // ---------------------------------------------------------------- http

    private final class Http {

        private final Instance instance;

        private Http(Instance instance) {
            this.instance = instance;
        }

        private HttpResponse get(String pathAndQuery, Deadline deadline) {
            return send("GET", pathAndQuery, null, null, MAX_JSON_CHARS, deadline);
        }

        private HttpResponse probe(String pathAndQuery, Deadline deadline) {
            return send("GET", pathAndQuery, null, null, 8192, deadline);
        }

        private HttpResponse send(String method, String pathAndQuery, String body, String contentType,
                                  int maxChars, Deadline deadline) {
            HttpURLConnection connection = null;
            try {
                URI uri = buildUri(instance.baseUrl, pathAndQuery);
                connection = (HttpURLConnection) uri.toURL().openConnection();
                if (connection instanceof HttpsURLConnection https && insecureSkipTlsVerify && TRUST_ALL != null) {
                    https.setSSLSocketFactory(TRUST_ALL.getSocketFactory());
                    https.setHostnameVerifier(TRUST_ALL_HOSTS);
                }
                int timeoutSeconds = Math.max(1, Math.min(requestTimeoutSeconds, deadline.remainingSeconds()));
                connection.setRequestMethod(method);
                connection.setInstanceFollowRedirects(false);
                connection.setConnectTimeout(timeoutSeconds * 1000);
                connection.setReadTimeout(timeoutSeconds * 1000);
                connection.setRequestProperty("Authorization", instance.authorization());
                connection.setRequestProperty("Accept", "application/json");
                connection.setRequestProperty("Accept-Encoding", "identity");
                connection.setRequestProperty("User-Agent", USER_AGENT);
                if (contentType != null) {
                    connection.setRequestProperty("Content-Type", contentType);
                }
                if (body != null) {
                    byte[] payload = body.getBytes(StandardCharsets.UTF_8);
                    connection.setDoOutput(true);
                    connection.setFixedLengthStreamingMode(payload.length);
                    try (OutputStream output = connection.getOutputStream()) {
                        output.write(payload);
                    }
                }
                int status = connection.getResponseCode();
                InputStream stream = status >= 400 ? connection.getErrorStream() : connection.getInputStream();
                StringBuilder text = new StringBuilder();
                boolean truncated = false;
                if (stream != null) {
                    try (InputStream input = stream; Reader reader = new InputStreamReader(input, StandardCharsets.UTF_8)) {
                        char[] buffer = new char[8192];
                        int total = 0;
                        int read;
                        while ((read = reader.read(buffer)) > 0) {
                            if (total + read > maxChars) {
                                text.append(buffer, 0, Math.max(0, maxChars - total));
                                truncated = true;
                                break;
                            }
                            text.append(buffer, 0, read);
                            total += read;
                        }
                    }
                }
                return new HttpResponse(status, text.toString(), connection.getContentType(),
                        connection.getHeaderField("Location"), connection.getHeaderField("X-Error"),
                        parseLong(connection.getHeaderField("X-Text-Size")),
                        parseBoolean(connection.getHeaderField("X-More-Data")), truncated);
            } catch (IOException e) {
                throw new ApiException(0, "连接 Jenkins 实例 " + instance.name + " 失败：" + safeMessage(e));
            } finally {
                if (connection != null) {
                    connection.disconnect();
                }
            }
        }

        private LogChunk getLog(String pathAndQuery, long maxBytes, long keepBytes, Deadline deadline) {
            HttpURLConnection connection = null;
            try {
                URI uri = buildUri(instance.baseUrl, pathAndQuery);
                connection = (HttpURLConnection) uri.toURL().openConnection();
                if (connection instanceof HttpsURLConnection https && insecureSkipTlsVerify && TRUST_ALL != null) {
                    https.setSSLSocketFactory(TRUST_ALL.getSocketFactory());
                    https.setHostnameVerifier(TRUST_ALL_HOSTS);
                }
                int timeoutSeconds = Math.max(1, Math.min(requestTimeoutSeconds, deadline.remainingSeconds()));
                connection.setRequestMethod("GET");
                connection.setInstanceFollowRedirects(false);
                connection.setConnectTimeout(timeoutSeconds * 1000);
                connection.setReadTimeout(timeoutSeconds * 1000);
                connection.setRequestProperty("Authorization", instance.authorization());
                connection.setRequestProperty("Accept", "text/plain");
                connection.setRequestProperty("Accept-Encoding", "identity");
                connection.setRequestProperty("User-Agent", USER_AGENT);
                int status = connection.getResponseCode();
                InputStream stream = status >= 400 ? connection.getErrorStream() : connection.getInputStream();
                ByteArrayOutputStream tail = new ByteArrayOutputStream();
                long readTotal = 0;
                boolean truncated = false;
                if (stream != null) {
                    try (InputStream input = stream) {
                        byte[] buffer = new byte[16384];
                        int read;
                        while ((read = input.read(buffer)) > 0) {
                            int allowed = (int) Math.min(read, maxBytes - readTotal);
                            if (allowed <= 0) {
                                truncated = true;
                                break;
                            }
                            tail.write(buffer, 0, allowed);
                            readTotal += allowed;
                            if (tail.size() > keepBytes) {
                                byte[] all = tail.toByteArray();
                                tail.reset();
                                tail.write(all, all.length - (int) keepBytes, (int) keepBytes);
                            }
                            if (readTotal >= maxBytes) {
                                truncated = true;
                                break;
                            }
                        }
                    }
                }
                String text = new String(tail.toByteArray(), StandardCharsets.UTF_8);
                return new LogChunk(status, text, connection.getContentType(),
                        connection.getHeaderField("Location"), connection.getHeaderField("X-Error"),
                        parseLong(connection.getHeaderField("X-Text-Size")),
                        parseBoolean(connection.getHeaderField("X-More-Data")), readTotal, truncated);
            } catch (IOException e) {
                throw new ApiException(0, "读取构建日志失败（实例 " + instance.name + "）：" + safeMessage(e));
            } finally {
                if (connection != null) {
                    connection.disconnect();
                }
            }
        }

        private String safeMessage(Exception e) {
            String message = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
            return redact(message).replace('\n', ' ').replace('\r', ' ');
        }
    }

    // ---------------------------------------------------------------- errors

    private void check(HttpResponse response, String what) {
        check(response.status, response.body, response.contentType, response.location, response.xError, what);
    }

    private void check(LogChunk chunk, String what) {
        check(chunk.status, chunk.text, chunk.contentType, chunk.location, chunk.xError, what);
    }

    private void check(int status, String body, String contentType, String location, String xError, String what) {
        if (status >= 200 && status < 300) {
            return;
        }
        HttpResponse response = new HttpResponse(status, body, contentType, location, xError, null, null, false);
        if (isRedirect(status)) {
            String target = location == null ? "" : location;
            if (target.toLowerCase(Locale.ROOT).contains("/login")
                    || target.toLowerCase(Locale.ROOT).contains("/securityrealm")) {
                throw new ApiException(status, "认证失败：Jenkins 将请求重定向到登录页。请检查用户名/API Token，"
                        + "或反向代理是否要求额外登录（" + what + "）");
            }
            throw new ApiException(status, "Jenkins 返回重定向（HTTP " + status + "）"
                    + (target.isEmpty() ? "" : "到 " + truncateLine(redact(target), 200))
                    + "，插件拒绝跟随。请检查实例地址是否包含正确的 context path");
        }
        String detail = apiMessage(response);
        switch (status) {
            case 400 -> throw new ApiException(400, "Jenkins 拒绝了请求（400）：" + detail);
            case 401 -> throw new ApiException(401, "认证失败（401）：用户名或 API Token 错误/已过期。"
                    + "注意 Token 必须是在 Jenkins 用户设置里生成的 API Token，不是登录密码");
            case 403 -> throw new ApiException(403, "无权限（403）：" + what
                    + "。当前用户可能缺少 Overall/Read 或 Job/Read 权限；文件夹需要逐级授权");
            case 404 -> throw new ApiException(404, "未找到（404）：" + what
                    + "。Jenkins 对无读权限的资源也返回 404，请确认名称/构建号正确且有读权限");
            case 429 -> throw new ApiException(429, "Jenkins 限流（429），请稍后重试");
            default -> {
                if (status >= 500) {
                    throw new ApiException(status, "Jenkins 服务端错误（HTTP " + status + "）：" + detail
                            + "。可稍后重试或检查 Jenkins 实例状态");
                }
                throw new ApiException(status, "Jenkins 请求失败（HTTP " + status + "）：" + detail);
            }
        }
    }

    private Map<String, Object> json(HttpResponse response, String what) {
        check(response, what);
        String body = response.body;
        if (body == null || body.isBlank()) {
            throw new ApiException(response.status, what + "：Jenkins 返回了空响应");
        }
        if (isHtml(response.contentType, body)) {
            throw new ApiException(0, what + "：Jenkins 返回了 HTML 页面"
                    + (htmlTitle(body).isEmpty() ? "" : "（" + htmlTitle(body) + "）")
                    + "，可能是登录页、反向代理错误或权限被重定向。请检查实例地址与登录状态");
        }
        try {
            return asMap(Json.parse(body));
        } catch (RuntimeException e) {
            throw new ApiException(0, what + "：响应不是合法 JSON（"
                    + truncateLine(redact(body), 200) + "）");
        }
    }

    private String apiMessage(HttpResponse response) {
        String body = response.body == null ? "" : response.body;
        if (body.isBlank()) {
            return response.xError == null ? "无响应内容" : truncateLine(redact(response.xError), 300);
        }
        if (isHtml(response.contentType, body)) {
            String title = htmlTitle(body);
            return "HTML 页面" + (title.isEmpty() ? "" : "（" + title + "）") + "，可能是登录页或反向代理错误页";
        }
        try {
            Map<String, Object> root = asMap(Json.parse(body));
            String message = firstNonNull(text(root.get("message")), text(root.get("error")),
                    text(root.get("detail")));
            if (message != null) {
                return truncateLine(redact(message), 300);
            }
        } catch (RuntimeException ignored) {
            // 非 JSON 错误体按原文返回
        }
        String fallback = response.xError != null ? response.xError : body;
        return truncateLine(redact(fallback.strip()), 300);
    }

    private String redact(String message) {
        if (message == null || message.isEmpty()) {
            return "";
        }
        String result = message;
        for (Instance instance : instances.values()) {
            if (instance.token != null && instance.token.length() >= 4) {
                result = result.replace(instance.token, "***");
                result = result.replace(instance.authorization(), "Basic ***");
            }
        }
        return result;
    }

    // ---------------------------------------------------------------- log store

    private static final class LogStore {

        static final long TTL_MILLIS = 12L * 60 * 60 * 1000;
        static final long MAX_BYTES = 200L * 1024 * 1024;

        private final Path dir;
        private final boolean available;
        private final String unavailableReason;

        private LogStore(String configured) {
            Path path;
            boolean ok = false;
            String reason = null;
            Path fallback = Path.of(System.getProperty("java.io.tmpdir"), "xj-jenkins-logs")
                    .toAbsolutePath().normalize();
            try {
                path = configured == null || configured.isBlank()
                        ? fallback
                        : Path.of(configured.trim()).toAbsolutePath().normalize();
                Files.createDirectories(path);
                ok = Files.isDirectory(path) && Files.isWritable(path);
                if (!ok) {
                    reason = "目录不可写";
                }
            } catch (IOException | RuntimeException e) {
                path = fallback;
                reason = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
            }
            this.dir = path;
            this.available = ok;
            this.unavailableReason = reason;
        }

        private Path resolve(String fileName) {
            Path resolved = dir.resolve(fileName).normalize();
            if (!resolved.startsWith(dir)) {
                throw new IllegalArgumentException("非法的日志文件名");
            }
            return resolved;
        }

        private void requireAvailable() {
            if (!available) {
                throw new IllegalStateException("日志目录不可用：" + unavailableReason
                        + "。请检查 logStoreDir 配置与目录权限");
            }
        }

        private Written write(String instance, String job, int buildNumber, List<String> lines,
                              Map<String, Object> extra) throws IOException {
            requireAvailable();
            String logId = newLogId();
            StringBuilder content = new StringBuilder();
            for (String line : lines) {
                content.append(line).append('\n');
            }
            byte[] bytes = content.toString().getBytes(StandardCharsets.UTF_8);
            Path logPath = resolve(logId + ".log");
            Path manifestPath = resolve(logId + ".json");
            try {
                Files.write(logPath, bytes, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE);
                Map<String, Object> manifest = new LinkedHashMap<>();
                manifest.put("logId", logId);
                manifest.put("createdAt", Instant.now().toString());
                manifest.put("kind", "console");
                manifest.put("instance", instance);
                manifest.put("job", job);
                manifest.put("buildNumber", buildNumber);
                manifest.putAll(extra);
                manifest.put("totalLines", lines.size());
                manifest.put("bytes", bytes.length);
                Files.writeString(manifestPath, Json.stringify(manifest), StandardCharsets.UTF_8,
                        StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE);
            } catch (IOException | RuntimeException e) {
                deletePair(logPath);
                throw e;
            }
            cleanup();
            return new Written(logId, lines.size(), bytes.length);
        }

        private List<String> readLines(String logId) {
            Path path = resolve(logId + ".log");
            if (!Files.isRegularFile(path)) {
                throw new IllegalArgumentException("日志不存在或已过期（12 小时自动清理），请重新执行 action=console");
            }
            try {
                return Files.readAllLines(path, StandardCharsets.UTF_8);
            } catch (IOException e) {
                throw new IllegalStateException("读取日志文件失败：" + e.getMessage());
            }
        }

        private void deletePair(Path logPath) {
            try {
                Files.deleteIfExists(logPath);
            } catch (IOException ignored) {
                // 清理失败不影响主流程
            }
            try {
                Files.deleteIfExists(manifestSibling(logPath));
            } catch (IOException ignored) {
                // 清理失败不影响主流程
            }
        }

        private static Path manifestSibling(Path logPath) {
            String name = logPath.getFileName().toString();
            String base = name.endsWith(".log") ? name.substring(0, name.length() - 4) : name;
            return logPath.resolveSibling(base + ".json");
        }

        private void cleanup() {
            if (!available) {
                return;
            }
            List<Path> logs = new ArrayList<>();
            try (Stream<Path> stream = Files.list(dir)) {
                stream.filter(Files::isRegularFile)
                        .filter(path -> path.getFileName().toString().endsWith(".log"))
                        .forEach(logs::add);
            } catch (IOException e) {
                return;
            }
            logs.sort(Comparator.comparingLong(LogStore::modified));
            long now = System.currentTimeMillis();
            List<Path> alive = new ArrayList<>();
            for (Path log : logs) {
                if (now - modified(log) > TTL_MILLIS) {
                    deletePair(log);
                } else {
                    alive.add(log);
                }
            }
            long total = 0;
            for (Path log : alive) {
                total += size(log) + size(manifestSibling(log));
            }
            Iterator<Path> iterator = alive.iterator();
            while (iterator.hasNext() && total > MAX_BYTES) {
                Path log = iterator.next();
                total -= size(log) + size(manifestSibling(log));
                deletePair(log);
            }
        }

        private static long modified(Path path) {
            try {
                return Files.getLastModifiedTime(path).toMillis();
            } catch (IOException e) {
                return 0L;
            }
        }

        private static long size(Path path) {
            try {
                return Files.size(path);
            } catch (IOException e) {
                return 0L;
            }
        }

        private static String newLogId() {
            byte[] bytes = new byte[16];
            new SecureRandom().nextBytes(bytes);
            StringBuilder id = new StringBuilder(32);
            for (byte value : bytes) {
                int unsigned = value & 0xff;
                id.append(HEX[unsigned >> 4]).append(HEX[unsigned & 0x0f]);
            }
            return id.toString().toLowerCase(Locale.ROOT);
        }

        private record Written(String logId, int totalLines, int bytes) {
        }
    }

    // ---------------------------------------------------------------- helpers

    private static URI buildUri(String base, String pathAndQuery) {
        String path = pathAndQuery;
        String query = null;
        int index = pathAndQuery.indexOf('?');
        if (index >= 0) {
            path = pathAndQuery.substring(0, index);
            query = pathAndQuery.substring(index + 1);
        }
        String full = base + path;
        if (query != null) {
            full = full + "?" + encodeQuery(query);
        }
        return URI.create(full);
    }

    private static String encodeQuery(String query) {
        StringBuilder builder = new StringBuilder(query.length() + 16);
        for (int index = 0; index < query.length(); index++) {
            char current = query.charAt(index);
            if (current == '[' || current == ']' || current == '{' || current == '}' || current == ' '
                    || current == '"' || current == '<' || current == '>' || current == '|'
                    || current == '\\' || current == '^' || current == '`' || current == '#') {
                for (byte raw : String.valueOf(current).getBytes(StandardCharsets.UTF_8)) {
                    int value = raw & 0xff;
                    builder.append('%').append(HEX[value >> 4]).append(HEX[value & 0x0f]);
                }
            } else {
                builder.append(current);
            }
        }
        return builder.toString();
    }

    private static boolean isRedirect(int status) {
        return status == 301 || status == 302 || status == 303 || status == 307 || status == 308;
    }

    private static boolean isHtml(String contentType, String body) {
        if (contentType != null && contentType.toLowerCase(Locale.ROOT).contains("text/html")) {
            return true;
        }
        String trimmed = body == null ? "" : body.stripLeading();
        return trimmed.startsWith("<");
    }

    private static String htmlTitle(String body) {
        if (body == null) {
            return "";
        }
        Matcher matcher = HTML_TITLE.matcher(body);
        if (!matcher.find()) {
            return "";
        }
        String title = matcher.group(1).replaceAll("(?s)<[^>]*>", " ").replace("&nbsp;", " ");
        return truncateLine(title.replaceAll("\\s+", " ").strip(), 200);
    }

    private static List<String> splitLines(String text) {
        List<String> lines = new ArrayList<>();
        int start = 0;
        for (int index = 0; index < text.length(); index++) {
            if (text.charAt(index) == '\n') {
                String line = text.substring(start, index);
                if (line.endsWith("\r")) {
                    line = line.substring(0, line.length() - 1);
                }
                lines.add(line);
                start = index + 1;
            }
        }
        if (start < text.length()) {
            String line = text.substring(start);
            if (line.endsWith("\r")) {
                line = line.substring(0, line.length() - 1);
            }
            lines.add(line);
        }
        return lines;
    }

    private String preview(List<String> lines) {
        if (lines.isEmpty()) {
            return "";
        }
        int from = Math.max(0, lines.size() - inlineLogLines);
        String joined = String.join("\n", lines.subList(from, lines.size()));
        if (joined.length() > PREVIEW_CHAR_BUDGET) {
            joined = joined.substring(joined.length() - PREVIEW_CHAR_BUDGET);
        }
        return joined;
    }

    private static String text(Object value) {
        if (value == null) {
            return null;
        }
        String text = String.valueOf(value).trim();
        return text.isEmpty() ? null : text;
    }

    private static String textOr(Object value, String fallback) {
        String text = text(value);
        return text == null ? fallback : text;
    }

    private static String lower(String value) {
        return value == null ? null : value.toLowerCase(Locale.ROOT);
    }

    private static String firstNonNull(String... values) {
        for (String value : values) {
            if (value != null) {
                return value;
            }
        }
        return null;
    }

    private static int intValue(Object value, int fallback) {
        if (value instanceof Number number) {
            return number.intValue();
        }
        try {
            return value == null ? fallback : (int) Double.parseDouble(String.valueOf(value));
        } catch (NumberFormatException e) {
            return fallback;
        }
    }

    private static Integer optionalInt(Object value, int min, int max) {
        if (value == null) {
            return null;
        }
        try {
            int parsed = (int) Double.parseDouble(String.valueOf(value));
            return clamp(parsed, min, max);
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("数值参数不合法：" + value);
        }
    }

    private static Long optionalLong(Object value, long min, long max) {
        if (value == null) {
            return null;
        }
        try {
            long parsed = (long) Double.parseDouble(String.valueOf(value));
            return Math.max(min, Math.min(max, parsed));
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("数值参数不合法：" + value);
        }
    }

    private static boolean booleanValue(Object value, boolean fallback) {
        if (value instanceof Boolean bool) {
            return bool;
        }
        if (value == null) {
            return fallback;
        }
        String text = String.valueOf(value).trim();
        if (text.isEmpty()) {
            return fallback;
        }
        return Boolean.parseBoolean(text);
    }

    private static int clamp(int value, int min, int max) {
        return Math.max(min, Math.min(max, value));
    }

    private static String truncate(String value, int max) {
        if (value == null) {
            return "";
        }
        return value.length() <= max ? value : value.substring(0, max) + "…";
    }

    private static String truncateLine(String value, int max) {
        if (value == null) {
            return "";
        }
        String single = value.replace('\n', ' ').replace('\r', ' ').replaceAll("\\s+", " ").strip();
        return single.length() <= max ? single : single.substring(0, max) + "…";
    }

    private static Long parseLong(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        try {
            return Long.parseLong(value.trim());
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static Boolean parseBoolean(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        return Boolean.parseBoolean(value.trim());
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> asMap(Object value) {
        return value instanceof Map<?, ?> map ? (Map<String, Object>) map : Map.of();
    }

    @SuppressWarnings("unchecked")
    private static List<Object> asList(Object value) {
        return value instanceof List<?> list ? (List<Object>) list : List.of();
    }

    private static void put(Map<String, Object> target, String key, Object value) {
        if (value != null) {
            target.put(key, value);
        }
    }

    private static SSLContext trustAllContext() {
        try {
            TrustManager[] trustManagers = {new X509TrustManager() {
                @Override
                public void checkClientTrusted(X509Certificate[] chain, String authType) {
                }

                @Override
                public void checkServerTrusted(X509Certificate[] chain, String authType) {
                }

                @Override
                public X509Certificate[] getAcceptedIssuers() {
                    return new X509Certificate[0];
                }
            }};
            SSLContext context = SSLContext.getInstance("TLS");
            context.init(null, trustManagers, new SecureRandom());
            return context;
        } catch (Exception e) {
            return null;
        }
    }

    private static final class Instance {
        final String name;
        final String baseUrl;
        final String username;
        final String token;
        final boolean allowTrigger;

        private Instance(String name, String baseUrl, String username, String token, boolean allowTrigger) {
            this.name = name;
            this.baseUrl = baseUrl;
            this.username = username;
            this.token = token;
            this.allowTrigger = allowTrigger;
        }

        private String authorization() {
            String raw = username + ":" + (token == null ? "" : token);
            return "Basic " + Base64.getEncoder().encodeToString(raw.getBytes(StandardCharsets.UTF_8));
        }
    }

    private static final class Deadline {
        private final long endNanos;

        private Deadline(int seconds) {
            this.endNanos = System.nanoTime() + seconds * 1_000_000_000L;
        }

        private int remainingSeconds() {
            long remainingMillis = (endNanos - System.nanoTime()) / 1_000_000L;
            return (int) Math.max(1L, remainingMillis / 1000L);
        }
    }

    private record HttpResponse(int status, String body, String contentType, String location,
                                String xError, Long xTextSize, Boolean moreData, boolean truncated) {
    }

    private record DynamicChoices(List<String> values, int total, String error) {
        private static DynamicChoices failed(String error) {
            return new DynamicChoices(List.of(), 0, error);
        }
    }

    private record LogChunk(int status, String text, String contentType, String location, String xError,
                            Long xTextSize, Boolean moreData, long bytesRead, boolean truncated) {
    }

    private static final class ApiException extends RuntimeException {
        private static final long serialVersionUID = 1L;
        final int status;

        private ApiException(int status, String message) {
            super(message);
            this.status = status;
        }
    }

    // ---------------------------------------------------------------- json

    private static final class Json {

        private final String source;
        private int index;

        private Json(String source) {
            this.source = source;
        }

        private static Object parse(String text) {
            Json parser = new Json(text);
            parser.skipWhitespace();
            Object value = parser.readValue();
            parser.skipWhitespace();
            if (parser.index < parser.source.length()) {
                throw parser.error("存在多余内容");
            }
            return value;
        }

        private static String stringify(Object value) {
            StringBuilder builder = new StringBuilder();
            writeValue(value, builder);
            return builder.toString();
        }

        private static void writeValue(Object value, StringBuilder builder) {
            if (value == null) {
                builder.append("null");
            } else if (value instanceof String text) {
                writeString(text, builder);
            } else if (value instanceof Number || value instanceof Boolean) {
                builder.append(value);
            } else if (value instanceof Map<?, ?> map) {
                builder.append('{');
                boolean first = true;
                for (Map.Entry<?, ?> entry : map.entrySet()) {
                    if (!first) {
                        builder.append(',');
                    }
                    first = false;
                    writeString(String.valueOf(entry.getKey()), builder);
                    builder.append(':');
                    writeValue(entry.getValue(), builder);
                }
                builder.append('}');
            } else if (value instanceof Iterable<?> iterable) {
                builder.append('[');
                boolean first = true;
                for (Object item : iterable) {
                    if (!first) {
                        builder.append(',');
                    }
                    first = false;
                    writeValue(item, builder);
                }
                builder.append(']');
            } else {
                writeString(String.valueOf(value), builder);
            }
        }

        private static void writeString(String text, StringBuilder builder) {
            builder.append('"');
            for (int i = 0; i < text.length(); i++) {
                char current = text.charAt(i);
                switch (current) {
                    case '"' -> builder.append("\\\"");
                    case '\\' -> builder.append("\\\\");
                    case '\n' -> builder.append("\\n");
                    case '\r' -> builder.append("\\r");
                    case '\t' -> builder.append("\\t");
                    default -> {
                        if (current < 0x20) {
                            builder.append(String.format("\\u%04x", (int) current));
                        } else {
                            builder.append(current);
                        }
                    }
                }
            }
            builder.append('"');
        }

        private Object readValue() {
            if (index >= source.length()) {
                throw error("意外结束");
            }
            return switch (source.charAt(index)) {
                case '{' -> readObject();
                case '[' -> readArray();
                case '"' -> readString();
                case 't' -> readLiteral("true", Boolean.TRUE);
                case 'f' -> readLiteral("false", Boolean.FALSE);
                case 'n' -> readLiteral("null", null);
                default -> readNumber();
            };
        }

        private Map<String, Object> readObject() {
            Map<String, Object> result = new LinkedHashMap<>();
            index++;
            skipWhitespace();
            if (peek() == '}') {
                index++;
                return result;
            }
            while (true) {
                skipWhitespace();
                String key = readString();
                skipWhitespace();
                if (peek() != ':') {
                    throw error("缺少 ':'");
                }
                index++;
                skipWhitespace();
                result.put(key, readValue());
                skipWhitespace();
                char next = next();
                if (next == '}') {
                    return result;
                }
                if (next != ',') {
                    throw error("缺少 ',' 或 '}'");
                }
            }
        }

        private List<Object> readArray() {
            List<Object> result = new ArrayList<>();
            index++;
            skipWhitespace();
            if (peek() == ']') {
                index++;
                return result;
            }
            while (true) {
                skipWhitespace();
                result.add(readValue());
                skipWhitespace();
                char next = next();
                if (next == ']') {
                    return result;
                }
                if (next != ',') {
                    throw error("缺少 ',' 或 ']'");
                }
            }
        }

        private String readString() {
            if (peek() != '"') {
                throw error("期望字符串");
            }
            index++;
            StringBuilder result = new StringBuilder();
            while (index < source.length()) {
                char current = source.charAt(index++);
                if (current == '"') {
                    return result.toString();
                }
                if (current != '\\') {
                    result.append(current);
                    continue;
                }
                if (index >= source.length()) {
                    throw error("转义不完整");
                }
                char escaped = source.charAt(index++);
                switch (escaped) {
                    case '"' -> result.append('"');
                    case '\\' -> result.append('\\');
                    case '/' -> result.append('/');
                    case 'b' -> result.append('\b');
                    case 'f' -> result.append('\f');
                    case 'n' -> result.append('\n');
                    case 'r' -> result.append('\r');
                    case 't' -> result.append('\t');
                    case 'u' -> {
                        if (index + 4 > source.length()) {
                            throw error("Unicode 转义不完整");
                        }
                        result.append((char) Integer.parseInt(source.substring(index, index + 4), 16));
                        index += 4;
                    }
                    default -> throw error("非法转义 \\" + escaped);
                }
            }
            throw error("字符串未闭合");
        }

        private Number readNumber() {
            int start = index;
            while (index < source.length()) {
                char current = source.charAt(index);
                if (current == '-' || current == '+' || current == '.' || current == 'e' || current == 'E'
                        || (current >= '0' && current <= '9')) {
                    index++;
                } else {
                    break;
                }
            }
            if (start == index) {
                throw error("非法值");
            }
            String raw = source.substring(start, index);
            if (raw.contains(".") || raw.contains("e") || raw.contains("E")) {
                return Double.parseDouble(raw);
            }
            try {
                return Long.parseLong(raw);
            } catch (NumberFormatException e) {
                return new java.math.BigInteger(raw);
            }
        }

        private Object readLiteral(String literal, Object value) {
            if (!source.startsWith(literal, index)) {
                throw error("非法值");
            }
            index += literal.length();
            return value;
        }

        private void skipWhitespace() {
            while (index < source.length() && Character.isWhitespace(source.charAt(index))) {
                index++;
            }
        }

        private char peek() {
            if (index >= source.length()) {
                throw error("意外结束");
            }
            return source.charAt(index);
        }

        private char next() {
            char value = peek();
            index++;
            return value;
        }

        private IllegalArgumentException error(String message) {
            return new IllegalArgumentException("JSON 解析失败（位置 " + index + "）：" + message);
        }
    }
}
