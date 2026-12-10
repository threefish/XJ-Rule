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

package cn.xjbpm.rule.engine.runtime.behavior;

import cn.hutool.core.collection.CollUtil;
import cn.xjbpm.rule.engine.aviator.AviatorContext;
import cn.xjbpm.rule.engine.aviator.AviatorExecutor;
import cn.xjbpm.rule.engine.definition.model.nodes.MavenNode;
import cn.xjbpm.rule.engine.runtime.behavior.model.FileModel;
import cn.xjbpm.rule.engine.runtime.model.FlowContext;
import lombok.extern.slf4j.Slf4j;
import org.apache.maven.shared.invoker.*;

import java.io.File;
import java.io.FileOutputStream;
import java.io.PrintStream;
import java.util.*;

/**
 * Maven节点行为处理器，使用Maven Invoker实现Maven构建
 *
 * @author 黄川 huchuc@vip.qq.com
 */
@Slf4j
public class MavenNodeBehavior implements NodeBehavior {

    /**
     * Windows上的Maven可执行文件名
     */
    private static final String MVN_CMD_WINDOWS = "mvn.cmd";

    /**
     * Linux/Mac上的Maven可执行文件名
     */
    private static final String MVN_CMD_UNIX = "mvn";

    private final MavenNode node;

    public MavenNodeBehavior(MavenNode node) {
        this.node = node;
    }

    @Override
    public void execution(FlowContext context) throws Exception {
        MavenExecutionContext execContext = resolveExpressions(context);

        log.info("执行Maven节点: {}", node.getName());

        this.executeOperation(context, execContext);

        if (context.isDebugModel()) {
            context.addTraceLog(node.getId(), "Maven操作完成: {}", execContext.goals);
        }
    }

    /**
     * 解析表达式
     */
    private MavenExecutionContext resolveExpressions(FlowContext context) {
        Map<String, Object> variable = context.getVariable();
        return MavenExecutionContext.builder()
                .baseDirectory(evaluateString(node.getBaseDirectory(), variable))
                .goals(evaluateList(node.getGoals(), variable))
                .profiles(evaluateList(node.getProfiles(), variable))
                .otherProperties(evaluateMap(node.getOtherProperties(), variable))
                .skipTests(node.getSkipTests())
                .offline(node.getOffline())
                .debug(node.getDebug())
                .localRepositoryPath(evaluateString(node.getLocalRepositoryPath(), variable))
                .mavenHome(evaluateString(node.getMavenHome(), variable))
                .pomFile(evaluateString(node.getPomFile(), variable))
                .outputFile(evaluateString(node.getOutputFile(), variable))
                .threads(node.getThreads())
                .alsoMake(node.getAlsoMake())
                .projects(evaluateList(node.getProjects(), variable))
                .mavenOpts(evaluateString(node.getMavenOpts(), variable))
                .build();
    }

    /**
     * 执行Maven操作
     */
    private Map<String, Object> executeOperation(FlowContext context, MavenExecutionContext ctx) {
        Map<String, Object> result = new HashMap<>();
        result.put("goals", ctx.goals);
        PrintStream printStream = null;
        FileOutputStream fileOutputStream = null;
        try {
            InvocationRequest request = buildInvocationRequest(ctx);
            Invoker invoker = new DefaultInvoker();

            if (ctx.mavenHome != null) {
                invoker.setMavenHome(new File(ctx.mavenHome));
                log.debug("Maven Home: {}", ctx.mavenHome);
            } else {
                // 如果没有配置mavenHome，尝试从系统PATH查找Maven可执行文件
                String systemMvn = findSystemMavenExecutable();
                if (systemMvn != null) {
                    invoker.setMavenExecutable(new File(systemMvn));
                    log.debug("从系统PATH找到Maven可执行文件: {}", systemMvn);
                }
            }
            if (ctx.localRepositoryPath != null) {
                invoker.setLocalRepositoryDirectory(new File(ctx.localRepositoryPath));
                log.debug("本地仓库路径: {}", ctx.localRepositoryPath);
            }
            if (ctx.outputFile != null) {
                fileOutputStream = new FileOutputStream(ctx.outputFile);
                printStream = new PrintStream(fileOutputStream);
                invoker.setOutputHandler(new PrintStreamHandler(printStream, true));
                log.debug("输出文件: {}", ctx.outputFile);
            }

            log.debug("执行Maven命令: goals={}, profiles={}, baseDir={}", ctx.goals, ctx.profiles, ctx.baseDirectory);

            InvocationResult invocationResult = invoker.execute(request);

            int exitCode = invocationResult.getExitCode();
            boolean success = exitCode == 0;
            result.put("exitCode", exitCode);
            result.put("success", success);

            String errorMsg = null;
            if (invocationResult.getExecutionException() != null) {
                errorMsg = invocationResult.getExecutionException().getMessage();
                result.put("errorMessage", errorMsg);
                log.error("Maven执行异常: {}", errorMsg, invocationResult.getExecutionException());
            } else if (exitCode != 0) {
                // 即使没有抛出异常，但执行失败（exitCode != 0）也应该抛出异常
                // 尝试从输出文件中获取错误信息
                StringBuilder errorBuilder = new StringBuilder();
                errorBuilder.append(String.format("Maven执行失败，退出码: %d", exitCode));
                if (ctx.outputFile != null) {
                    try {
                        File outputFile = new File(ctx.outputFile);
                        if (outputFile.exists() && outputFile.length() > 0) {
                            String errorOutput = readMavenErrorOutput(outputFile);
                            if (errorOutput != null && !errorOutput.isEmpty()) {
                                // 检查输出文件内容是否已经包含有效的错误信息
                                boolean hasValidError = errorOutput.contains("ERROR") ||
                                                        errorOutput.contains("BUILD FAILURE") ||
                                                        errorOutput.contains("Exception");
                                if (hasValidError) {
                                    errorBuilder.append("\n").append(errorOutput);
                                }
                            }
                        }
                    } catch (Exception e) {
                        log.warn("读取Maven输出文件失败: {}", e.getMessage());
                    }
                }
                errorMsg = errorBuilder.toString();
                result.put("errorMessage", errorMsg);
                log.error(errorMsg);
            }

            if (ctx.outputFile != null) {
                result.put("outputFile", FileModel.of(new File(ctx.outputFile)));
            }

            // 如果执行失败，抛出异常以终止节点 - 不要在这里抛异常，避免重复记录日志
            if (!success) {
                // 异常已经在上面记录过了，这里只抛异常
                throw new RuntimeException(result.get("errorMessage") != null ?
                                           (String)result.get("errorMessage") : "Maven执行失败");
            }

        } catch (RuntimeException re) {
            // 如果是我们自己抛出的异常，直接重新抛出，不重复记录日志
            throw re;
        } catch (Exception e) {
            log.error("Maven节点操作失败: {}", e.getMessage(), e);
            result.put("success", false);
            result.put("errorMessage", e.getMessage());
            throw new RuntimeException("Maven节点执行失败: " + e.getMessage(), e);
        } finally {
            context.setNodeOutput(node.getId(), result);
            // 关闭输出流资源
            if (printStream != null) {
                try {
                    printStream.close();
                } catch (Exception e) {
                    log.warn("关闭输出流失败: {}", e.getMessage());
                }
            }
            if (fileOutputStream != null) {
                try {
                    fileOutputStream.close();
                } catch (Exception e) {
                    log.warn("关闭文件输出流失败: {}", e.getMessage());
                }
            }
        }
        return result;
    }

    /**
     * 构建调用请求
     */
    private InvocationRequest buildInvocationRequest(MavenExecutionContext ctx) {
        if (ctx.baseDirectory == null || ctx.baseDirectory.trim().isEmpty()) {
            throw new RuntimeException("Maven执行基础目录不能为空");
        }
        if (ctx.goals == null || ctx.goals.isEmpty()) {
            throw new RuntimeException("Maven执行目标(goals)不能为空");
        }

        InvocationRequest request = new DefaultInvocationRequest();
        request.setBaseDirectory(new File(ctx.baseDirectory));
        request.setGoals(ctx.goals);
        if (ctx.profiles != null && !ctx.profiles.isEmpty()) {
            request.setProfiles(ctx.profiles);
            log.debug("使用Maven profiles: {}", ctx.profiles);
        }
        if (Boolean.TRUE.equals(ctx.skipTests)) {
            String existingOpts = ctx.mavenOpts != null ? ctx.mavenOpts : "";
            request.setMavenOpts(existingOpts + " -DskipTests=true");
            log.debug("跳过测试模式: true");
        } else if (ctx.mavenOpts != null) {
            request.setMavenOpts(ctx.mavenOpts);
            log.debug("Maven参数: {}", ctx.mavenOpts);
        }
        if (ctx.otherProperties != null && CollUtil.isNotEmpty(ctx.otherProperties)) {
            Properties properties = new Properties();
            properties.putAll(ctx.otherProperties);
            request.setProperties(properties);
            log.debug("其他属性: {}", ctx.otherProperties);
        }
        if (ctx.offline != null) {
            request.setOffline(ctx.offline);
            log.debug("离线模式: {}", ctx.offline);
        }
        if (ctx.debug != null) {
            request.setDebug(ctx.debug);
            log.debug("调试模式: {}", ctx.debug);
        }
        if (ctx.pomFile != null) {
            request.setPomFile(new File(ctx.pomFile));
            log.debug("POM文件: {}", ctx.pomFile);
        }
        if (ctx.threads != null) {
            request.setThreads(String.valueOf(ctx.threads));
            log.debug("线程数: {}", ctx.threads);
        }
        if (ctx.alsoMake != null) {
            request.setAlsoMake(ctx.alsoMake);
            log.debug("Also Make: {}", ctx.alsoMake);
        }
        if (ctx.projects != null && !ctx.projects.isEmpty()) {
            request.setProjects(ctx.projects);
            log.debug("指定项目: {}", ctx.projects);
        }

        return request;
    }


    private String evaluateString(String expression, Map<String, Object> variable) {
        if (expression == null) {
            return null;
        }
        return AviatorExecutor.evaluateString(AviatorContext.create(expression, variable));
    }

    @SuppressWarnings("unchecked")
    private List<String> evaluateList(List<String> expressions, Map<String, Object> variable) {
        if (expressions == null) {
            return null;
        }
        List<String> result = new ArrayList<>();
        for (String expr : expressions) {
            Object value = AviatorExecutor.evaluateString(AviatorContext.create(expr, variable));
            if (value instanceof List) {
                result.addAll((List<String>) value);
            } else if (value != null) {
                result.add(String.valueOf(value));
            }
        }
        return result;
    }

    @SuppressWarnings("unchecked")
    private Map<String, String> evaluateMap(Map<String, String> expressions, Map<String, Object> variable) {
        if (expressions == null) {
            return null;
        }
        Map<String, String> result = new HashMap<>();
        for (Map.Entry<String, String> entry : expressions.entrySet()) {
            Object value = AviatorExecutor.evaluateString(AviatorContext.create(entry.getValue(), variable));
            if (value instanceof Map) {
                result.putAll((Map<String, String>) value);
            } else if (value != null) {
                result.put(entry.getKey(), String.valueOf(value));
            }
        }
        return result;
    }

    /**
     * 从系统PATH中查找Maven可执行文件
     *
     * @return 找到的Maven可执行文件路径，如果未找到返回null
     */
    private String findSystemMavenExecutable() {
        String mvnCmd = isWindows() ? MVN_CMD_WINDOWS : MVN_CMD_UNIX;
        String pathEnv = System.getenv("PATH");
        if (pathEnv == null) {
            log.warn("未找到PATH环境变量");
            return null;
        }
        String[] pathDirs = pathEnv.split(File.pathSeparator);
        for (String dir : pathDirs) {
            File mvnFile = new File(dir, mvnCmd);
            if (mvnFile.exists() && mvnFile.canExecute()) {
                log.debug("在PATH中找到Maven可执行文件: {}", mvnFile.getAbsolutePath());
                return mvnFile.getAbsolutePath();
            }
        }
        log.warn("未在PATH中找到Maven可执行文件: {}", mvnCmd);
        return null;
    }

    /**
     * 判断当前是否是Windows系统
     *
     * @return 如果是Windows系统返回true，否则返回false
     */
    private boolean isWindows() {
        String osName = System.getProperty("os.name");
        return osName != null && osName.toLowerCase().contains("windows");
    }

    /**
     * 从Maven输出文件中读取错误信息
     *
     * @param outputFile Maven输出文件
     * @return 提取的错误信息
     */
    private String readMavenErrorOutput(File outputFile) {
        try {
            List<String> lines = new ArrayList<>();
            try (java.io.BufferedReader reader = new java.io.BufferedReader(
                    new java.io.FileReader(outputFile))) {
                String line;
                boolean inErrorSection = false;
                int errorLineCount = 0;
                final int MAX_ERROR_LINES = 200; // 最多提取200行错误信息

                while ((line = reader.readLine()) != null) {
                    // 检测错误标记
                    if (line.contains("ERROR") ||
                        line.contains("BUILD FAILURE") ||
                        line.contains("[ERROR]") ||
                        line.contains("Exception in thread")) {
                        inErrorSection = true;
                        errorLineCount = 0;
                    }

                    if (inErrorSection) {
                        lines.add(line);
                        errorLineCount++;

                        // 如果没有连续的错误信息，停止提取
                        if (errorLineCount > MAX_ERROR_LINES ||
                            (!line.contains("ERROR") && !line.contains("Exception") &&
                             !line.contains("[") && !line.trim().isEmpty())) {
                            break;
                        }
                    }
                }
            }

            // 如果没有找到明确的错误标记，尝试提取最后几行
            if (lines.isEmpty()) {
                List<String> allLines = java.nio.file.Files.readAllLines(outputFile.toPath(), java.nio.charset.StandardCharsets.UTF_8);
                int startLine = Math.max(0, allLines.size() - 50); // 提取最后50行
                for (int i = startLine; i < allLines.size(); i++) {
                    lines.add(allLines.get(i));
                }
            }

            return String.join(System.lineSeparator(), lines);
        } catch (Exception e) {
            log.warn("读取Maven输出文件失败: {}", e.getMessage());
            return null;
        }
    }

    @lombok.Builder
    @lombok.Data
    private static class MavenExecutionContext {
        private String baseDirectory;
        private List<String> goals;
        private List<String> profiles;
        private Map<String, String> otherProperties;
        private Boolean skipTests;
        private Boolean offline;
        private Boolean debug;
        private String localRepositoryPath;
        private String mavenHome;
        private String pomFile;
        private String outputFile;
        private Integer threads;
        private Boolean alsoMake;
        private List<String> projects;
        private String mavenOpts;
    }
}
