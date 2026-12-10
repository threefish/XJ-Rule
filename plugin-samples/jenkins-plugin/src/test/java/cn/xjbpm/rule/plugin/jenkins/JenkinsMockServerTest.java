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
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 无真实 Jenkins 的端到端自测：两个 HttpServer 模拟双实例，
 * 覆盖认证、CSRF、文件夹路径、触发、日志、错误映射与 Token 隔离。
 */
public final class JenkinsMockServerTest {

    private static final String BIG_LOG = buildBigLog();
    private static final int BIG_LOG_BYTES = BIG_LOG.getBytes(StandardCharsets.UTF_8).length;

    private static int passed;
    private static int failed;

    public static void main(String[] args) throws Exception {
        MockJenkins alpha = new MockJenkins("tok-alpha", "alpha");
        MockJenkins beta = new MockJenkins("tok-beta", "beta");
        alpha.start();
        beta.start();
        Path logDir = Files.createTempDirectory("jenkins-mock-logs");
        try {
            run(alpha, beta, logDir);
        } finally {
            alpha.stop();
            beta.stop();
        }
        System.out.println();
        System.out.println("通过 " + passed + " 项，失败 " + failed + " 项");
        if (failed > 0) {
            System.exit(1);
        }
    }

    private static void run(MockJenkins alpha, MockJenkins beta, Path logDir) throws Exception {
        List<Map<String, Object>> instances = new ArrayList<>();
        instances.add(instance("alpha", alpha.baseUrl(), "alpha", "tok-alpha", true));
        instances.add(instance("beta", beta.baseUrl(), "beta", "tok-beta", true));
        instances.add(instance("locked", alpha.baseUrl(), "alpha", "tok-alpha", false));
        instances.add(instance("broken", beta.baseUrl() + "/broken", "broken", "tok-broken", true));
        instances.add(instance("notoken", alpha.baseUrl(), "alpha", "", true));

        Map<String, Object> config = new LinkedHashMap<>();
        config.put("instances", instances);
        config.put("insecureSkipTlsVerify", false);
        config.put("requestTimeoutSeconds", 10);
        config.put("inlineLogLines", 60);
        config.put("fetchLogLines", 3000);
        config.put("logStoreDir", logDir.toString());
        config.put("maxBuilds", 20);

        QueryTool query = new QueryTool();
        query.configure(config);
        TriggerTool trigger = new TriggerTool();
        trigger.configure(config);

        // ------------------------------------------------ 实例选择与认证

        Map<String, Object> jobsAlpha = call(query, Map.of("action", "jobs", "instance", "alpha"));
        assertEq(2, jobsAlpha.get("returned"), "jobs 返回条数");
        assertContains(String.valueOf(jobsAlpha.get("jobs")), "type=folder", "folder 类型识别");
        Map<String, Object> firstJob = map(list(jobsAlpha.get("jobs")).get(0));
        assertEq("job", firstJob.get("type"), "FreeStyleProject 识别为 job");
        assertTrue(alpha.authorizations.contains(basic("alpha", "tok-alpha")), "alpha 使用 Basic 认证");
        assertFalse(alpha.authorizations.contains(basic("beta", "tok-beta")), "alpha 不发送 beta Token");

        Map<String, Object> jobsBeta = call(query, Map.of("action", "jobs", "instance", "beta"));
        assertEq(1, jobsBeta.get("returned"), "beta jobs 条数");
        assertTrue(beta.authorizations.contains(basic("beta", "tok-beta")), "beta 使用自己的 Token");
        assertFalse(beta.authorizations.contains(basic("alpha", "tok-alpha")), "beta 不发送 alpha Token");

        Map<String, Object> jobsFiltered = call(query,
                Map.of("action", "jobs", "instance", "alpha", "keyword", "sim"));
        assertEq(1, jobsFiltered.get("returned"), "jobs keyword 过滤");

        Map<String, Object> folderJobs = call(query,
                Map.of("action", "jobs", "instance", "alpha", "folder", "team"));
        assertEq(1, folderJobs.get("returned"), "folder 展开子 Job");
        assertContains(String.valueOf(folderJobs.get("jobs")), "team/backend", "folder 子 Job 的 fullName");

        Map<String, Object> viewJobs = call(query,
                Map.of("action", "jobs", "instance", "alpha", "view", "All"));
        assertEq(2, viewJobs.get("returned"), "view 返回 Job");

        expectError("多实例未指定 instance", () -> query.execute(Map.of("action", "jobs")),
                "存在多个 Jenkins 实例");
        expectError("未知实例", () -> query.execute(Map.of("action", "jobs", "instance", "nope")),
                "未知实例");
        expectError("缺少 job", () -> query.execute(Map.of("action", "job_detail", "instance", "alpha")),
                "缺少 job");

        // ------------------------------------------------ Job / 构建

        Map<String, Object> detail = call(query,
                Map.of("action", "job_detail", "instance", "alpha", "job", "team/backend/app"));
        assertEq("team/backend/app", detail.get("job"), "job_detail fullName");
        Map<String, Object> simpleDetail = call(query,
                Map.of("action", "job_detail", "instance", "alpha", "job", "simple"));
        assertEq(1, list(simpleDetail.get("health")).size(), "healthReport 条数");
        assertEq(5, intOf(map(simpleDetail.get("lastBuild")).get("number")), "job_detail lastBuild");
        List<Object> parameters = list(detail.get("parameters"));
        assertEq(4, parameters.size(), "参数定义条数");
        Map<String, Object> env = map(parameters.get(0));
        assertEq("dev", env.get("defaultValue"), "choice 默认值");
        assertEq(List.of("dev", "prod"), env.get("choices"), "choice 选项");
        assertEq(true, map(parameters.get(3)).get("sensitive"), "password 参数标记为 sensitive");

        Map<String, Object> gitDetail = call(query,
                Map.of("action", "job_detail", "instance", "alpha", "job", "git-param"));
        Map<String, Object> gitParameter = map(list(gitDetail.get("parameters")).get(0));
        assertEq("origin/main", gitParameter.get("defaultValue"), "Git 参数默认值");
        assertEq(true, gitParameter.get("dynamic"), "Git 参数标记 dynamic");
        assertEq("branch", gitParameter.get("gitKind"), "Git 参数类型 branch");
        assertEq(List.of("origin/main", "origin/dev", "feature/login"), gitParameter.get("choices"),
                "Git 参数动态分支列表");
        assertFalse(gitParameter.containsKey("choicesError"), "Git 分支列表拉取无错误");

        Map<String, Object> gitListDetail = call(query,
                Map.of("action", "job_detail", "instance", "alpha", "job", "git-list"));
        Map<String, Object> tagParameter = map(list(gitListDetail.get("parameters")).get(0));
        assertEq("tag", tagParameter.get("gitKind"), "ListGitBranches 参数类型 tag");
        assertEq(List.of("v1.0.0", "v1.1.0"), tagParameter.get("choices"), "HTML option 回退解析");

        Map<String, Object> gitBrokenDetail = call(query,
                Map.of("action", "job_detail", "instance", "alpha", "job", "git-broken"));
        Map<String, Object> brokenParameter = map(list(gitBrokenDetail.get("parameters")).get(0));
        assertEq("origin/main", brokenParameter.get("defaultValue"), "动态取值失败仍返回默认值");
        String choicesError = String.valueOf(brokenParameter.get("choicesError"));
        assertContains(choicesError, "HTTP 500", "动态取值失败降级");
        assertContains(choicesError, "***", "动态取值错误脱敏");
        assertFalse(choicesError.contains("tok-alpha"), "动态取值错误不含明文 Token");
        assertContains(String.valueOf(gitBrokenDetail.get("note")), "choicesError", "降级提示指向 choicesError");

        Map<String, Object> builds = call(query,
                Map.of("action", "builds", "instance", "alpha", "job", "simple", "limit", 5));
        assertEq(2, list(builds.get("builds")).size(), " builds 列表条数");

        Map<String, Object> buildDetail = call(query,
                Map.of("action", "build_detail", "instance", "alpha", "job", "simple", "buildNumber", 5));
        assertEq(5, buildDetail.get("number"), "build_detail 构建号");
        assertEq("FAILURE", buildDetail.get("result"), "build_detail 结果");
        assertEq(1, list(buildDetail.get("causes")).size(), "build_detail 触发人");
        assertEq(1, list(buildDetail.get("changeSet")).size(), "build_detail 变更集");
        assertEq(true, buildDetail.get("stagesAvailable"), "wfapi 可用");
        assertEq(2, list(buildDetail.get("stages")).size(), "Pipeline 阶段数");

        Map<String, Object> buildDetailDefault = call(query,
                Map.of("action", "build_detail", "instance", "alpha", "job", "simple"));
        assertEq(5, buildDetailDefault.get("number"), "build_detail 默认 lastBuild");

        // ------------------------------------------------ 控制台日志

        Map<String, Object> console = call(query,
                Map.of("action", "console", "instance", "alpha", "job", "simple", "buildNumber", 5));
        String logId = String.valueOf(console.get("logId"));
        assertTrue(logId.matches("[0-9a-f]{32}"), "console 返回 logId");
        assertEq((long) BIG_LOG_BYTES, ((Number) console.get("totalBytes")).longValue(), "console 总量探测");
        assertEq(true, console.get("headTruncated"), "console 头部截断");
        assertEq(3000, console.get("totalLines"), "console 保留 fetchLogLines 行");
        assertEq(true, console.get("eof"), "console 已结束");
        assertEq(false, console.get("partial"), "console 非 partial");
        assertTrue(intOf(console.get("errors")) >= 1, "console 统计 ERROR 行");
        assertContains(String.valueOf(console.get("preview")), "BUILD FAILED with ERROR", "console 尾部预览");
        assertTrue(intOf(console.get("nextOffset")) == BIG_LOG_BYTES, "console nextOffset 指向末尾");

        Map<String, Object> page = call(query,
                Map.of("action", "log_page", "logId", logId, "startLine", 2990, "lineCount", 20));
        assertEq(3000, page.get("totalLines"), "log_page 总行数");
        assertEq(11, page.get("lineCount"), "log_page 末页行数");
        assertEq(true, page.get("eof"), "log_page 到达末尾");

        Map<String, Object> search = call(query,
                Map.of("action", "log_search", "logId", logId, "keyword", "needle-marker", "contextLines", 1));
        assertTrue(intOf(search.get("totalMatches")) >= 1, "log_search 命中");
        List<Object> matches = list(search.get("matches"));
        assertTrue(!matches.isEmpty(), "log_search 返回上下文");
        assertTrue(list(map(matches.get(0)).get("context")).size() >= 2, "log_search contextLines");

        expectError("log_page 越界", () -> query.execute(
                Map.of("action", "log_page", "logId", logId, "startLine", 99999)), "超过日志总行数");

        Map<String, Object> offsetConsole = call(query,
                Map.of("action", "console", "instance", "alpha", "job", "simple", "buildNumber", 5,
                        "startOffset", 1000));
        assertEq(1000, intOf(offsetConsole.get("startOffset")), "console 指定 startOffset");
        assertEq(true, offsetConsole.get("headTruncated"), "console 指定 offset 时标记截断");
        assertEq(true, offsetConsole.get("eof"), "console 指定 offset 读完");

        Map<String, Object> runningConsole = call(query,
                Map.of("action", "console", "instance", "alpha", "job", "running", "buildNumber", 7));
        assertEq(true, runningConsole.get("partial"), "进行中构建 partial");
        assertEq(false, runningConsole.get("eof"), "进行中构建 eof=false");

        // ------------------------------------------------ 队列 / 节点 / 测试报告

        Map<String, Object> queueItem = call(query,
                Map.of("action", "queue", "instance", "alpha", "queueId", "12"));
        assertEq("STARTED", queueItem.get("state"), "队列项状态");
        assertEq(42L, queueItem.get("buildNumber"), "队列项构建号");

        Map<String, Object> queueByJob = call(query,
                Map.of("action", "queue", "instance", "alpha", "job", "simple"));
        assertEq(1, queueByJob.get("matched"), "按 Job 匹配队列项");

        Map<String, Object> nodes = call(query, Map.of("action", "nodes", "instance", "alpha"));
        assertEq(2, nodes.get("totalNodes"), "节点总数");
        assertEq(1, nodes.get("offlineNodes"), "离线节点数");
        assertEq(3, nodes.get("totalExecutors"), "执行器总数");
        assertEq(1, nodes.get("busyExecutors"), "忙碌执行器数");

        Map<String, Object> report = call(query,
                Map.of("action", "test_report", "instance", "alpha", "job", "simple"));
        assertEq(true, report.get("testReportAvailable"), "测试报告可用");
        assertEq(10, report.get("totalCount"), "测试总数");
        assertEq(2, report.get("failCount"), "失败数");
        assertEq(1, report.get("skipCount"), "跳过数");
        List<Object> failures = list(report.get("failures"));
        assertEq(1, failures.size(), "失败用例条数");
        assertContains(String.valueOf(map(failures.get(0)).get("errorDetails")), "boom", "失败用例 errorDetails");

        Map<String, Object> noReport = call(query,
                Map.of("action", "test_report", "instance", "alpha", "job", "noreport"));
        assertEq(false, noReport.get("testReportAvailable"), "无测试报告降级");

        // ------------------------------------------------ 错误映射

        expectError("302 跳登录页", () -> query.execute(Map.of("action", "jobs", "instance", "broken")),
                "重定向到登录页");
        expectError("401", () -> query.execute(
                Map.of("action", "job_detail", "instance", "broken", "job", "unauthorized")), "401", "API Token");
        expectError("403", () -> query.execute(
                Map.of("action", "job_detail", "instance", "broken", "job", "forbidden")), "403");
        expectError("404", () -> query.execute(
                Map.of("action", "job_detail", "instance", "broken", "job", "missing")), "404");
        expectError("HTML 错误页", () -> query.execute(
                Map.of("action", "job_detail", "instance", "broken", "job", "html")),
                "HTML 页面", "Sign in [Jenkins]");
        expectError("Token 脱敏", () -> query.execute(
                Map.of("action", "job_detail", "instance", "broken", "job", "bad")),
                "***", "400");
        assertTrue(!lastMessage.contains("tok-broken"), "错误信息不含明文 Token");
        expectError(".. 路径拒绝", () -> query.execute(
                Map.of("action", "job_detail", "instance", "alpha", "job", "a/../b")), "不合法");
        expectError("绝对路径拒绝", () -> query.execute(
                Map.of("action", "job_detail", "instance", "alpha", "job", "/simple")), "不要以 / 开头");
        expectError("完整 URL 拒绝", () -> query.execute(
                Map.of("action", "job_detail", "instance", "alpha", "job", "https://jenkins/job/simple")),
                "不要传完整 URL");

        QueryTool misconfigured = new QueryTool();
        misconfigured.configure(Map.of("instances",
                List.of(instance("x", "not-a-url", "user", "tok-x", false))));
        expectError("实例地址错误", () -> misconfigured.execute(
                Map.of("action", "jobs", "instance", "x")), "实例 x", "地址必须是 http(s)");

        expectError("实例缺 Token", () -> query.execute(
                Map.of("action", "jobs", "instance", "notoken")), "未配置 API Token", "API Token 列");

        // ------------------------------------------------ 触发门禁

        int alphaRequests = alpha.requests.get();
        expectError("allowTrigger=false 零请求", () -> trigger.execute(
                Map.of("instance", "locked", "job", "simple", "confirm", true)), "已关闭构建触发");
        assertEq(alphaRequests, alpha.requests.get(), "allowTrigger=false 不发请求");

        alphaRequests = alpha.requests.get();
        expectError("缺少 confirm", () -> trigger.execute(
                Map.of("instance", "alpha", "job", "simple")), "confirm=true");
        assertEq(alphaRequests, alpha.requests.get(), "缺少 confirm 不发请求");

        expectError("参数密码类拒绝", () -> trigger.execute(Map.of(
                "instance", "alpha", "job", "team/backend/app", "confirm", true,
                "parameters", List.of(Map.of("name", "secret", "value", "p@ss")))), "不得经对话传递");
        expectError("未知参数", () -> trigger.execute(Map.of(
                "instance", "alpha", "job", "team/backend/app", "confirm", true,
                "parameters", List.of(Map.of("name", "nope", "value", "x")))), "未定义参数");
        expectError("choice 越界", () -> trigger.execute(Map.of(
                "instance", "alpha", "job", "team/backend/app", "confirm", true,
                "parameters", List.of(Map.of("name", "env", "value", "staging")))), "不在可选列表");
        expectError("布尔非法", () -> trigger.execute(Map.of(
                "instance", "alpha", "job", "team/backend/app", "confirm", true,
                "parameters", List.of(Map.of("name", "debug", "value", "yes")))), "true");
        expectError("无参 Job 传参数", () -> trigger.execute(Map.of(
                "instance", "alpha", "job", "simple", "confirm", true,
                "parameters", List.of(Map.of("name", "env", "value", "dev")))), "没有构建参数");
        expectError("inQueue 拒绝", () -> trigger.execute(Map.of(
                "instance", "alpha", "job", "inqueue", "confirm", true)), "已在构建队列中");
        expectError("文件夹不可构建", () -> trigger.execute(Map.of(
                "instance", "alpha", "job", "folder", "confirm", true)), "不可构建");

        // ------------------------------------------------ 触发成功路径

        Map<String, Object> simpleTrigger = call(trigger,
                Map.of("instance", "alpha", "job", "simple", "confirm", true));
        assertEq(true, simpleTrigger.get("success"), "无参触发成功");
        assertEq("12", simpleTrigger.get("queueId"), "无参触发 queueId");
        assertEq("build", simpleTrigger.get("buildMode"), "无参触发使用 /build");
        PostRecord simplePost = alpha.lastPost("/job/simple/build");
        assertTrue(simplePost != null, "无参触发 POST 路径");
        assertContains(String.valueOf(simplePost.headers.get("Cookie")), "JSESSIONID=session-", "触发回放 cookie");
        assertTrue(simplePost.headers.get("Jenkins-Crumb") != null, "触发回放 crumb");

        Map<String, Object> paramTrigger = call(trigger, Map.of(
                "instance", "alpha", "job", "team/backend/app", "confirm", true,
                "parameters", List.of(
                        Map.of("name", "env", "value", "prod"),
                        Map.of("name", "debug", "value", "TRUE"))));
        assertEq(true, paramTrigger.get("success"), "参数化触发成功");
        assertEq("14", paramTrigger.get("queueId"), "参数化触发 queueId");
        assertEq("buildWithParameters", paramTrigger.get("buildMode"), "参数化触发路径");
        assertEq(List.of("secret"), paramTrigger.get("omittedSensitiveParameters"), "密码参数被省略");
        PostRecord paramPost = alpha.lastPost("/job/team/job/backend/job/app/buildWithParameters");
        assertTrue(paramPost != null, "参数化触发 POST 路径");
        assertEq("env=prod&debug=true&note=hello", paramPost.body, "参数表单（布尔归一 + 默认值补齐）");

        Map<String, Object> gitTriggerDefault = call(trigger,
                Map.of("instance", "alpha", "job", "git-param", "confirm", true));
        assertEq(true, gitTriggerDefault.get("success"), "Git 参数默认值触发成功");
        assertEq("BRANCH=origin%2Fmain", alpha.lastPost("/job/git-param/buildWithParameters").body,
                "Git 参数默认值补齐");

        Map<String, Object> gitTrigger = call(trigger, Map.of(
                "instance", "alpha", "job", "git-param", "confirm", true,
                "parameters", List.of(Map.of("name", "BRANCH", "value", "feature/login"))));
        assertEq(true, gitTrigger.get("success"), "Git 参数指定分支触发成功");
        assertEq("BRANCH=feature%2Flogin", alpha.lastPost("/job/git-param/buildWithParameters").body,
                "Git 分支写入表单");
        assertEq(List.of("BRANCH"), gitTrigger.get("unvalidatedParameters"), "Git 参数标记为 unvalidated");

        Map<String, Object> gitEmptyTrigger = call(trigger,
                Map.of("instance", "alpha", "job", "git-empty", "confirm", true));
        assertEq(true, gitEmptyTrigger.get("success"), "Git 参数空默认值触发成功");
        assertEq("", alpha.lastPost("/job/git-empty/buildWithParameters").body,
                "空默认值不覆盖 Jenkins 端默认");
        assertEq(List.of("BRANCH"), gitEmptyTrigger.get("omittedNoDefaultParameters"), "空默认值参数被省略");

        Map<String, Object> betaTrigger = call(trigger,
                Map.of("instance", "beta", "job", "beta-job", "confirm", true));
        assertEq(true, betaTrigger.get("success"), "beta 触发成功");
        assertEq("21", betaTrigger.get("queueId"), "beta 触发 queueId");
        assertEq(basic("beta", "tok-beta"), beta.lastPost("/job/beta-job/build").headers.get("Authorization"),
                "beta 触发使用 beta Token");
        assertFalse(beta.authorizations.contains(basic("alpha", "tok-alpha")), "beta 实例从未收到 alpha Token");

        Map<String, Object> retryTrigger = call(trigger,
                Map.of("instance", "alpha", "job", "retry", "confirm", true));
        assertEq(true, retryTrigger.get("success"), "crumb 失效后重试成功");
        assertEq(2, alpha.postCount("/job/retry/build"), "crumb 失效重试一次");
        List<PostRecord> retryPosts = alpha.postsFor("/job/retry/build");
        assertTrue(retryPosts.get(1).headers.get("Jenkins-Crumb").startsWith("crumb-"), "重试使用新 crumb");

        HttpURLConnection raw = (HttpURLConnection) URI.create(alpha.baseUrl() + "/job/raw/build")
                .toURL().openConnection();
        raw.setRequestMethod("POST");
        raw.setInstanceFollowRedirects(false);
        raw.setRequestProperty("Authorization", basic("alpha", "tok-alpha"));
        raw.setDoOutput(true);
        raw.getOutputStream().close();
        int rawStatus = raw.getResponseCode();
        String rawBody = new String(raw.getErrorStream().readAllBytes(), StandardCharsets.UTF_8);
        raw.disconnect();
        assertEq(403, rawStatus, "无 crumb 的 POST 被拒绝");
        assertContains(rawBody, "crumb", "无 crumb 的 POST 响应");
    }

    private static String lastMessage = "";

    // ---------------------------------------------------------------- assertions

    private interface CheckedAction {
        Object run() throws Exception;
    }

    private static Map<String, Object> instance(String name, String url, String username, String token,
                                                boolean allowTrigger) {
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("_id", "id-" + name);
        row.put("name", name);
        row.put("username", username);
        row.put("url", url);
        row.put("token", token);
        row.put("allowTrigger", allowTrigger);
        return row;
    }

    private static void expectError(String name, CheckedAction action, String... fragments) {
        try {
            action.run();
            fail(name + "：预期失败但成功");
        } catch (Exception e) {
            String message = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
            lastMessage = message;
            for (String fragment : fragments) {
                if (!message.contains(fragment)) {
                    fail(name + "：错误信息缺少「" + fragment + "」-> " + message);
                    return;
                }
            }
            ok(name + " -> " + message);
        }
    }

    private static Map<String, Object> call(PluginTool tool, Map<String, Object> args) throws Exception {
        return map(tool.execute(args));
    }

    private static void ok(String name) {
        passed++;
        System.out.println("ok   " + name);
    }

    private static void fail(String name) {
        failed++;
        System.out.println("FAIL " + name);
    }

    private static void assertTrue(boolean condition, String name) {
        if (condition) {
            ok(name);
        } else {
            fail(name);
        }
    }

    private static void assertFalse(boolean condition, String name) {
        assertTrue(!condition, name);
    }

    private static void assertEq(Object expected, Object actual, String name) {
        if (expected == null ? actual == null : expected.equals(actual)) {
            ok(name);
        } else {
            fail(name + "：期望 " + expected + "，实际 " + actual);
        }
    }

    private static void assertContains(String text, String fragment, String name) {
        if (text != null && text.contains(fragment)) {
            ok(name);
        } else {
            fail(name + "：「" + truncate(text) + "」不含「" + fragment + "」");
        }
    }

    private static String truncate(String value) {
        if (value == null) {
            return "null";
        }
        return value.length() <= 300 ? value : value.substring(0, 300) + "…";
    }

    private static int intOf(Object value) {
        return value instanceof Number number ? number.intValue() : 0;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> map(Object value) {
        return value instanceof Map<?, ?> map ? (Map<String, Object>) map : Map.of();
    }

    @SuppressWarnings("unchecked")
    private static List<Object> list(Object value) {
        return value instanceof List<?> list ? (List<Object>) value : List.of();
    }

    private static String basic(String user, String token) {
        return "Basic " + Base64.getEncoder()
                .encodeToString((user + ":" + token).getBytes(StandardCharsets.UTF_8));
    }

    private static String buildBigLog() {
        StringBuilder builder = new StringBuilder(9_000_000);
        String padding = "012345678901234567890123456789012345678901234567890123456789";
        for (int index = 1; index <= 120000; index++) {
            builder.append("line-").append(String.format("%05d", index)).append(' ').append(padding);
            if (index % 1000 == 0) {
                builder.append(" NEEDLE-MARKER");
            }
            builder.append('\n');
        }
        builder.append("BUILD FAILED with ERROR: exit code 1\n");
        return builder.toString();
    }

    // ---------------------------------------------------------------- mock server

    private record PostRecord(String path, Map<String, String> headers, String body) {
    }

    private static final class MockJenkins {

        private final String token;
        private final boolean beta;
        private final AtomicInteger requests = new AtomicInteger();
        private final List<String> authorizations = Collections.synchronizedList(new ArrayList<>());
        private final List<PostRecord> posts = Collections.synchronizedList(new ArrayList<>());
        private final Map<String, Integer> postAttempts = new HashMap<>();

        private HttpServer server;
        private int crumbSeq;
        private String lastCrumb;

        private MockJenkins(String token, String name) {
            this.token = token;
            this.beta = "beta".equals(name);
        }

        private void start() throws IOException {
            server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.createContext("/", this::handle);
            server.start();
        }

        private void stop() {
            server.stop(0);
        }

        private String baseUrl() {
            return "http://127.0.0.1:" + server.getAddress().getPort();
        }

        private List<PostRecord> postsFor(String path) {
            List<PostRecord> result = new ArrayList<>();
            synchronized (posts) {
                for (PostRecord record : posts) {
                    if (record.path.equals(path)) {
                        result.add(record);
                    }
                }
            }
            return result;
        }

        private PostRecord lastPost(String path) {
            List<PostRecord> records = postsFor(path);
            return records.isEmpty() ? null : records.get(records.size() - 1);
        }

        private int postCount(String path) {
            return postsFor(path).size();
        }

        private void handle(HttpExchange exchange) throws IOException {
            requests.incrementAndGet();
            String path = exchange.getRequestURI().getPath();
            String method = exchange.getRequestMethod();
            String auth = exchange.getRequestHeaders().getFirst("Authorization");
            if (auth != null) {
                authorizations.add(auth);
            }
            try {
                if (path.startsWith("/broken")) {
                    broken(exchange, path);
                    return;
                }
                if (path.equals("/crumbIssuer/api/json")) {
                    issueCrumb(exchange);
                    return;
                }
                if ("POST".equals(method)) {
                    build(exchange, path);
                    return;
                }
                switch (path) {
                    case "/api/json" -> respond(exchange, 200, "application/json", beta ? BETA_JOBS : JOBS, null);
                    case "/view/All/api/json" -> respond(exchange, 200, "application/json", JOBS, null);
                    case "/job/team/api/json" -> respond(exchange, 200, "application/json", TEAM_JOBS, null);
                    case "/job/simple/api/json" -> respond(exchange, 200, "application/json", SIMPLE_JOB, null);
                    case "/job/running/api/json" -> respond(exchange, 200, "application/json", RUNNING_JOB, null);
                    case "/job/inqueue/api/json" -> respond(exchange, 200, "application/json", INQUEUE_JOB, null);
                    case "/job/folder/api/json" -> respond(exchange, 200, "application/json", FOLDER_JOB, null);
                    case "/job/retry/api/json" -> respond(exchange, 200, "application/json", RETRY_JOB, null);
                    case "/job/beta-job/api/json" -> respond(exchange, 200, "application/json",
                            beta ? BETA_JOB : "{}", null);
                    case "/job/team/job/backend/job/app/api/json" ->
                            respond(exchange, 200, "application/json", PARAM_JOB, null);
                    case "/job/git-param/api/json" ->
                            respond(exchange, 200, "application/json", GIT_PARAM_JOB, null);
                    case "/job/git-param/descriptorByName/net.uaznia.lukanus.hudson.plugins.gitparameter.GitParameterDefinition/fillValueItems" ->
                            fillValueItems(exchange, "BRANCH", 200, "application/json", GIT_BRANCH_VALUES);
                    case "/job/git-list/api/json" ->
                            respond(exchange, 200, "application/json", GIT_LIST_JOB, null);
                    case "/job/git-list/descriptorByName/com.syhuang.hudson.plugins.listgitbranchesparameter.ListGitBranchesParameterDefinition/fillValueItems" ->
                            fillValueItems(exchange, "TAG", 200, "text/html; charset=utf-8", GIT_TAG_HTML);
                    case "/job/git-broken/api/json" ->
                            respond(exchange, 200, "application/json", GIT_BROKEN_JOB, null);
                    case "/job/git-broken/descriptorByName/net.uaznia.lukanus.hudson.plugins.gitparameter.GitParameterDefinition/fillValueItems" ->
                            fillValueItems(exchange, "BRANCH", 500, "text/plain",
                                    "git ls-remote failed for " + token);
                    case "/job/git-empty/api/json" ->
                            respond(exchange, 200, "application/json", GIT_EMPTY_JOB, null);
                    case "/job/simple/5/api/json", "/job/simple/lastBuild/api/json" ->
                            respond(exchange, 200, "application/json", BUILD_FIVE, null);
                    case "/job/running/7/api/json" ->
                            respond(exchange, 200, "application/json", BUILD_RUNNING, null);
                    case "/job/simple/5/wfapi/describe" ->
                            respond(exchange, 200, "application/json", STAGES, null);
                    case "/job/simple/lastBuild/testReport/api/json" ->
                            respond(exchange, 200, "application/json", TEST_REPORT, null);
                    case "/job/simple/5/logText/progressiveText" ->
                            log(exchange, BIG_LOG_BYTES, false, "text/html");
                    case "/job/running/7/logText/progressiveText" ->
                            log(exchange, RUNNING_LOG.getBytes(StandardCharsets.UTF_8).length, true, "text/html");
                    case "/queue/item/12/api/json" ->
                            respond(exchange, 200, "application/json", QUEUE_ITEM, null);
                    case "/queue/api/json" ->
                            respond(exchange, 200, "application/json", QUEUE_LIST, null);
                    case "/computer/api/json" ->
                            respond(exchange, 200, "application/json", COMPUTERS, null);
                    default -> respond(exchange, 404, "text/plain", "not found: " + path, null);
                }
            } catch (RuntimeException e) {
                respond(exchange, 500, "text/plain", "mock error: " + e.getMessage(), null);
            }
        }

        private void issueCrumb(HttpExchange exchange) throws IOException {
            String value = "crumb-" + (++crumbSeq);
            lastCrumb = value;
            exchange.getResponseHeaders().add("Set-Cookie",
                    "JSESSIONID=session-" + value + "; Path=/; HttpOnly");
            respond(exchange, 200, "application/json",
                    "{\"crumb\":\"" + value + "\",\"crumbRequestField\":\"Jenkins-Crumb\"}", null);
        }

        private void build(HttpExchange exchange, String path) throws IOException {
            String body = readBody(exchange.getRequestBody());
            Map<String, String> headers = new LinkedHashMap<>();
            headers.put("Authorization", exchange.getRequestHeaders().getFirst("Authorization"));
            headers.put("Jenkins-Crumb", exchange.getRequestHeaders().getFirst("Jenkins-Crumb"));
            headers.put("Cookie", exchange.getRequestHeaders().getFirst("Cookie"));
            int attempt = postAttempts.merge(path, 1, Integer::sum);
            posts.add(new PostRecord(path, headers, body));

            String crumb = headers.get("Jenkins-Crumb");
            String cookie = headers.get("Cookie");
            boolean valid = crumb != null && crumb.equals(lastCrumb)
                    && cookie != null && cookie.contains("JSESSIONID=session-" + crumb);
            if (!valid) {
                respond(exchange, 403, "text/plain", "No valid crumb was included in the request", null);
                return;
            }
            if (path.equals("/job/retry/build") && attempt == 1) {
                respond(exchange, 403, "text/plain", "No valid crumb was included in the request", null);
                return;
            }
            String item = switch (path) {
                case "/job/simple/build" -> "12";
                case "/job/team/job/backend/job/app/buildWithParameters" -> "14";
                case "/job/retry/build" -> "16";
                case "/job/beta-job/build" -> "21";
                default -> "99";
            };
            String location = "http://127.0.0.1:" + exchange.getLocalAddress().getPort()
                    + "/queue/item/" + item + "/";
            respond(exchange, 201, null, "", Map.of("Location", location));
        }

        private void fillValueItems(HttpExchange exchange, String expectedParam, int status, String contentType,
                                    String body) throws IOException {
            if (!expectedParam.equals(queryParam(exchange, "param"))) {
                respond(exchange, 400, "text/plain", "missing or wrong param", null);
                return;
            }
            respond(exchange, status, contentType, body, null);
        }

        private void log(HttpExchange exchange, int totalBytes, boolean moreData, String contentType)
                throws IOException {
            String rawStart = queryParam(exchange, "start");
            long start = rawStart == null ? 0 : Long.parseLong(rawStart);
            Map<String, String> headers = new LinkedHashMap<>();
            headers.put("X-Text-Size", String.valueOf(totalBytes));
            headers.put("X-More-Data", String.valueOf(moreData));
            byte[] content = totalBytes == BIG_LOG_BYTES
                    ? BIG_LOG.getBytes(StandardCharsets.UTF_8)
                    : RUNNING_LOG.getBytes(StandardCharsets.UTF_8);
            if (start >= content.length) {
                respond(exchange, 200, contentType, "", headers);
                return;
            }
            String slice = new String(Arrays.copyOfRange(content, (int) start, content.length),
                    StandardCharsets.UTF_8);
            respond(exchange, 200, contentType, slice, headers);
        }

        private void broken(HttpExchange exchange, String path) throws IOException {
            switch (path) {
                case "/broken/api/json" -> respond(exchange, 302, null, "",
                        Map.of("Location", "/login?from=%2Fbroken"));
                case "/broken/job/unauthorized/api/json" ->
                        respond(exchange, 401, "text/plain", "Unauthorized", null);
                case "/broken/job/forbidden/api/json" ->
                        respond(exchange, 403, "application/json", "{\"message\":\"forbidden\"}", null);
                case "/broken/job/missing/api/json" ->
                        respond(exchange, 404, "text/plain", "no such job", null);
                case "/broken/job/bad/api/json" ->
                        respond(exchange, 400, "application/json",
                                "{\"message\":\"bad credential " + token + " rejected\"}", null);
                case "/broken/job/html/api/json" ->
                        respond(exchange, 200, "text/html; charset=utf-8",
                                "<html><head><title>Sign in [Jenkins]</title></head>"
                                        + "<body><h1>Please sign in</h1></body></html>", null);
                default -> respond(exchange, 404, "text/plain", "not found: " + path, null);
            }
        }
    }

    private static String queryParam(HttpExchange exchange, String name) {
        String raw = exchange.getRequestURI().getRawQuery();
        if (raw == null) {
            return null;
        }
        for (String part : raw.split("&")) {
            int separator = part.indexOf('=');
            String key = separator < 0 ? part : part.substring(0, separator);
            if (key.equals(name)) {
                return URLDecoder.decode(separator < 0 ? "" : part.substring(separator + 1),
                        StandardCharsets.UTF_8);
            }
        }
        return null;
    }

    private static String readBody(InputStream input) throws IOException {
        return new String(input.readAllBytes(), StandardCharsets.UTF_8);
    }

    private static void respond(HttpExchange exchange, int status, String contentType, String body,
                                Map<String, String> headers) throws IOException {
        if (contentType != null) {
            exchange.getResponseHeaders().set("Content-Type", contentType);
        }
        if (headers != null) {
            headers.forEach((key, value) -> exchange.getResponseHeaders().add(key, value));
        }
        byte[] bytes = body == null ? new byte[0] : body.getBytes(StandardCharsets.UTF_8);
        if (bytes.length == 0) {
            exchange.sendResponseHeaders(status, -1);
        } else {
            exchange.sendResponseHeaders(status, bytes.length);
            try (OutputStream output = exchange.getResponseBody()) {
                output.write(bytes);
            }
        }
        exchange.close();
    }

    // ---------------------------------------------------------------- fixtures

    private static final String JOBS = """
            {"jobs":[
              {"name":"simple","fullName":"simple","displayName":"simple","color":"blue",
               "buildable":true,"inQueue":false,"_class":"hudson.model.FreeStyleProject","lastBuild":{"number":5}},
              {"name":"team","fullName":"team","displayName":"team","color":"blue",
               "buildable":false,"inQueue":false,"_class":"com.cloudbees.hudson.plugins.folder.Folder"}
            ]}""";

    private static final String BETA_JOBS = """
            {"jobs":[
              {"name":"beta-job","fullName":"beta-job","displayName":"beta-job","color":"blue",
               "buildable":true,"inQueue":false,"_class":"hudson.model.FreeStyleProject"}
            ]}""";

    private static final String TEAM_JOBS = """
            {"jobs":[
              {"name":"backend","fullName":"team/backend","displayName":"backend",
               "buildable":false,"inQueue":false,"_class":"com.cloudbees.hudson.plugins.folder.Folder"}
            ]}""";

    private static final String SIMPLE_JOB = """
            {"name":"simple","fullName":"simple","displayName":"simple","description":"demo",
             "color":"blue","buildable":true,"inQueue":false,"_class":"hudson.model.FreeStyleProject",
             "healthReport":[{"description":"Build stability: 5 of 5 builds failed.","score":0}],
             "lastBuild":{"number":5,"result":"FAILURE","building":false,"timestamp":1700000000000,
                          "duration":1200,"url":"http://jenkins/job/simple/5/"},
             "property":[],
             "builds":[
               {"number":5,"result":"FAILURE","building":false,"timestamp":1700000000000,
                "duration":1200,"displayName":"#5","description":"failed run"},
               {"number":4,"result":"SUCCESS","building":false,"timestamp":1699990000000,
                "duration":900,"displayName":"#4"}
             ]}""";

    private static final String RUNNING_JOB = """
            {"name":"running","fullName":"running","buildable":true,"inQueue":false,
             "_class":"hudson.model.FreeStyleProject","property":[]}""";

    private static final String INQUEUE_JOB = """
            {"name":"inqueue","fullName":"inqueue","buildable":true,"inQueue":true,
             "_class":"hudson.model.FreeStyleProject","property":[]}""";

    private static final String FOLDER_JOB = """
            {"name":"folder","fullName":"folder","buildable":false,"inQueue":false,
             "_class":"com.cloudbees.hudson.plugins.folder.Folder","property":[]}""";

    private static final String RETRY_JOB = """
            {"name":"retry","fullName":"retry","buildable":true,"inQueue":false,
             "_class":"hudson.model.FreeStyleProject","property":[]}""";

    private static final String BETA_JOB = """
            {"name":"beta-job","fullName":"beta-job","buildable":true,"inQueue":false,
             "_class":"hudson.model.FreeStyleProject","property":[]}""";

    private static final String PARAM_JOB = """
            {"name":"app","fullName":"team/backend/app","displayName":"app",
             "buildable":true,"inQueue":false,"_class":"hudson.model.FreeStyleProject",
             "property":[{"parameterDefinitions":[
               {"name":"env","_class":"hudson.model.ChoiceParameterDefinition",
                "type":"ChoiceParameterDefinition","choices":["dev","prod"],
                "defaultParameterValue":{"value":"dev"}},
               {"name":"debug","_class":"hudson.model.BooleanParameterDefinition",
                "type":"BooleanParameterDefinition","defaultParameterValue":{"value":false}},
               {"name":"note","_class":"hudson.model.StringParameterDefinition",
                "type":"StringParameterDefinition","defaultParameterValue":{"value":"hello"}},
               {"name":"secret","_class":"hudson.model.PasswordParameterDefinition",
                "type":"PasswordParameterDefinition"}
             ]}]}""";

    private static final String GIT_PARAM_JOB = """
            {"name":"git-param","fullName":"git-param","displayName":"git-param",
             "buildable":true,"inQueue":false,"_class":"hudson.model.FreeStyleProject",
             "property":[{"parameterDefinitions":[
               {"name":"BRANCH","_class":"net.uaznia.lukanus.hudson.plugins.gitparameter.GitParameterDefinition",
                "type":"PT_BRANCH","description":"选择构建分支",
                "defaultParameterValue":{"value":"origin/main"}}
             ]}]}""";

    private static final String GIT_BRANCH_VALUES = """
            {"values":[
              {"name":"origin/main","value":"origin/main"},
              {"name":"origin/dev","value":"origin/dev"},
              {"name":"feature/login","value":"feature/login"}
            ],"errors":[]}""";

    private static final String GIT_LIST_JOB = """
            {"name":"git-list","fullName":"git-list","buildable":true,"inQueue":false,
             "_class":"hudson.model.FreeStyleProject",
             "property":[{"parameterDefinitions":[
               {"name":"TAG","_class":"com.syhuang.hudson.plugins.listgitbranchesparameter.ListGitBranchesParameterDefinition",
                "type":"PT_TAG","defaultParameterValue":{"value":"v1.0.0"}}
             ]}]}""";

    private static final String GIT_TAG_HTML = """
            <select name="value">
              <option value="v1.0.0">v1.0.0</option>
              <option value="v1.1.0">v1.1.0</option>
            </select>""";

    private static final String GIT_BROKEN_JOB = """
            {"name":"git-broken","fullName":"git-broken","buildable":true,"inQueue":false,
             "_class":"hudson.model.FreeStyleProject",
             "property":[{"parameterDefinitions":[
               {"name":"BRANCH","_class":"net.uaznia.lukanus.hudson.plugins.gitparameter.GitParameterDefinition",
                "type":"PT_BRANCH","defaultParameterValue":{"value":"origin/main"}}
             ]}]}""";

    private static final String GIT_EMPTY_JOB = """
            {"name":"git-empty","fullName":"git-empty","buildable":true,"inQueue":false,
             "_class":"hudson.model.FreeStyleProject",
             "property":[{"parameterDefinitions":[
               {"name":"BRANCH","_class":"net.uaznia.lukanus.hudson.plugins.gitparameter.GitParameterDefinition",
                "type":"PT_BRANCH","defaultParameterValue":{"value":""}}
             ]}]}""";

    private static final String BUILD_FIVE = """
            {"number":5,"result":"FAILURE","building":false,"timestamp":1700000000000,"duration":1200,
             "displayName":"#5","url":"http://jenkins/job/simple/5/","builtOn":"built-in",
             "actions":[
               {"causes":[{"shortDescription":"Started by user admin","userId":"admin","userName":"Admin"}]},
               {"parameters":[{"name":"env","value":"dev"}]}
             ],
             "changeSet":{"items":[{"commitId":"abc123","msg":"fix build","author":{"fullName":"Dev One"}}]}}""";

    private static final String BUILD_RUNNING = """
            {"number":7,"result":null,"building":true,"timestamp":1700001000000,"duration":0,
             "actions":[],"changeSet":{"items":[]}}""";

    private static final String STAGES = """
            {"stages":[
              {"name":"Build","status":"SUCCESS","durationMillis":1200},
              {"name":"Test","status":"FAILURE","durationMillis":800,"error":{"message":"tests failed"}}
            ]}""";

    private static final String TEST_REPORT = """
            {"totalCount":10,"failCount":2,"skipCount":1,
             "suites":[{"name":"suite","duration":1234,"failCount":2,"skipCount":1,"totalCount":10,
               "cases":[
                 {"name":"works","className":"A","duration":10,"status":"PASSED"},
                 {"name":"fails","className":"A","duration":20,"status":"FAILED",
                  "errorDetails":"boom: assertion failed"}
               ]}]}""";

    private static final String QUEUE_ITEM = """
            {"id":12,"why":null,"blocked":false,"stuck":false,"cancelled":false,
             "task":{"name":"simple","url":"http://jenkins/job/simple/"},
             "executable":{"number":42,"url":"http://jenkins/job/simple/42/"}}""";

    private static final String QUEUE_LIST = """
            {"items":[
              {"id":12,"task":{"name":"simple","url":"http://jenkins/job/simple/"},
               "inQueueSince":1700000000000,"blocked":false,"stuck":false,"cancelled":false},
              {"id":13,"task":{"name":"other","url":"http://jenkins/job/other/"},
               "inQueueSince":1700000000000,"blocked":false,"stuck":false,"cancelled":false}
            ]}""";

    private static final String COMPUTERS = """
            {"computer":[
              {"displayName":"built-in","offline":false,"numExecutors":2,"busyExecutors":1,
               "assignedLabels":[{"name":"master"}]},
              {"displayName":"agent-1","offline":true,"offlineCauseReason":"offline",
               "numExecutors":1,"busyExecutors":0,"assignedLabels":[{"name":"linux"}]}
            ]}""";

    private static final String RUNNING_LOG = "Started by user admin\n[Pipeline] stage\nCompiling...\n";
}
