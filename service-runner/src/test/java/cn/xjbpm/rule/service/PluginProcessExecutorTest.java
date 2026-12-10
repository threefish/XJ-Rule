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

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.tools.JavaCompiler;
import javax.tools.ToolProvider;
import java.io.IOException;
import java.lang.reflect.Field;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * worker 进程执行：正常调用、死循环强杀、System.exit 隔离、输出上限、classpath 缺失 fail-closed
 */
class PluginProcessExecutorTest {

    private static final String SECRET = "ak-worker-secret-123456";

    private static final String ECHO_SOURCE = """
            package demo;

            import cn.xjbpm.rule.plugin.api.PluginTool;
            import java.util.LinkedHashMap;
            import java.util.Map;

            public class EchoTool implements PluginTool {

                private String apiKey;

                @Override
                public void configure(Map<String, Object> config) {
                    this.apiKey = (String) config.get("apiKey");
                }

                @Override
                public Object execute(Map<String, Object> args) {
                    Map<String, Object> result = new LinkedHashMap<>();
                    result.put("key", apiKey);
                    result.put("echo", args.get("echo"));
                    return result;
                }
            }
            """;

    private static final String LOOP_SOURCE = """
            package demo;

            import cn.xjbpm.rule.plugin.api.PluginTool;
            import java.util.Map;

            public class LoopTool implements PluginTool {

                @Override
                public Object execute(Map<String, Object> args) {
                    while (true) {
                        Thread.onSpinWait();
                    }
                }
            }
            """;

    private static final String EXIT_SOURCE = """
            package demo;

            import cn.xjbpm.rule.plugin.api.PluginTool;
            import java.util.Map;

            public class ExitTool implements PluginTool {

                @Override
                public Object execute(Map<String, Object> args) {
                    System.exit(1);
                    return null;
                }
            }
            """;

    private static final String HUGE_SOURCE = """
            package demo;

            import cn.xjbpm.rule.plugin.api.PluginTool;
            import java.util.Map;

            public class HugeTool implements PluginTool {

                @Override
                public Object execute(Map<String, Object> args) {
                    return Map.of("blob", "x".repeat(2 * 1024 * 1024));
                }
            }
            """;

    private static final String UNICODE_SOURCE = """
            package demo;

            import cn.xjbpm.rule.plugin.api.PluginTool;
            import java.util.LinkedHashMap;
            import java.util.Map;

            public class UnicodeTool implements PluginTool {

                @Override
                public Object execute(Map<String, Object> args) {
                    Map<String, Object> result = new LinkedHashMap<>();
                    result.put("weather", "小雨");
                    result.put("wind", "北风");
                    result.put("unit", "°C");
                    return result;
                }
            }
            """;

    @TempDir
    static Path tempDir;

    private static Path classesDir;
    private PluginProcessExecutor executor;

    @BeforeAll
    static void compilePlugins() throws IOException {
        classesDir = compileAll();
    }

    @BeforeEach
    void setUp() throws Exception {
        executor = new PluginProcessExecutor(new ObjectMapper());
        setField("workerClasspath", System.getProperty("java.class.path"));
        setField("probeOnStartup", false);
        setField("startGraceSeconds", 0L);
        setField("maxOutputKb", 64L);
        setField("maxHeapMb", 128);
        // 每个用例自己起 worker，测试里不预热门槛
        setField("poolSize", 2);
        setField("poolMinIdle", 0);
        setField("workerIdleSeconds", 600L);
        setField("workerMaxRequests", 500);
    }

    @AfterEach
    void tearDown() {
        executor.shutdown();
    }

    @Test
    void echoPluginRunsInWorkerAndReceivesConfigFromStdin() {
        PluginProcessExecutor.Result result = executor.run(
                classesDir, "demo.EchoTool", Map.of("apiKey", SECRET), Map.of("echo", "hello"), 20);

        assertTrue(result.ok(), result.error());
        assertNotNull(result.result());
        Map<?, ?> map = (Map<?, ?>) result.result();
        assertEquals(SECRET, map.get("key"));
        assertEquals("hello", map.get("echo"));

        String command = String.join(" ", executor.buildCommand(tempDir.resolve("worker.args")));
        assertFalse(command.contains(SECRET), "配置密钥不能出现在进程命令行: " + command);
        assertFalse(command.contains("classesDir"), "classesDir 也走 stdin，不该出现在命令行: " + command);
    }

    @Test
    void workerIsReusedAndReconfiguredPerCall() {
        PluginProcessExecutor.Result first = executor.run(
                classesDir, "demo.EchoTool", Map.of("apiKey", "key-1"), Map.of("echo", "first"), 20);
        assertTrue(first.ok(), first.error());
        assertEquals("key-1", ((Map<?, ?>) first.result()).get("key"));
        assertEquals(1, executor.liveWorkerCount(), "第一次调用后应留一个常驻 worker");

        Set<Long> pids = executor.liveWorkerPids();
        PluginProcessExecutor.Result second = executor.run(
                classesDir, "demo.EchoTool", Map.of("apiKey", "key-2"), Map.of("echo", "second"), 20);
        assertTrue(second.ok(), second.error());
        assertEquals("key-2", ((Map<?, ?>) second.result()).get("key"), "复用 worker 也要按请求重新 configure");
        assertEquals("second", ((Map<?, ?>) second.result()).get("echo"));
        assertEquals(pids, executor.liveWorkerPids(), "第二次调用应复用同一个 worker 进程");
    }

    @Test
    void timeoutRetiresWorkerSoNextCallGetsFreshProcess() {
        PluginProcessExecutor.Result timedOut = executor.run(
                classesDir, "demo.LoopTool", Map.of(), Map.of(), 1);

        assertTrue(timedOut.timedOut(), timedOut.error());
        assertTrue(executor.liveWorkerPids().isEmpty(), "超时的 worker 不能回到池里复用");

        PluginProcessExecutor.Result after = executor.run(
                classesDir, "demo.EchoTool", Map.of(), Map.of("echo", "after-timeout"), 20);
        assertTrue(after.ok(), after.error());
        assertEquals(1, executor.liveWorkerCount());
    }

    @Test
    void invalidateDropsIdleWorkers() {
        assertTrue(executor.run(classesDir, "demo.EchoTool", Map.of(), Map.of(), 20).ok());
        assertEquals(1, executor.liveWorkerCount());

        executor.invalidate();

        assertTrue(executor.liveWorkerPids().isEmpty(), "插件重传后缓存的 ClassLoader 必须整体作废");
    }

    @Test
    void chineseResultSurvivesWorkerStdout() {
        PluginProcessExecutor.Result result = executor.run(
                classesDir, "demo.UnicodeTool", Map.of(), Map.of(), 20);

        assertTrue(result.ok(), result.error());
        Map<?, ?> map = (Map<?, ?>) result.result();
        // worker stdout 必须按 UTF-8 回传，否则 Windows 控制台编码会把中文变成替换字符
        assertEquals("小雨", map.get("weather"));
        assertEquals("北风", map.get("wind"));
        assertEquals("°C", map.get("unit"));
    }

    @Test
    void endlessLoopIsKilledWithoutTakingDownMainJvm() {
        long start = System.currentTimeMillis();
        PluginProcessExecutor.Result result = executor.run(
                classesDir, "demo.LoopTool", Map.of(), Map.of(), 1);
        long elapsed = System.currentTimeMillis() - start;

        assertTrue(result.timedOut(), "死循环应以超时返回: " + result.error());
        assertTrue(elapsed < 15_000, "超时后应尽快强杀 worker，实际耗时 " + elapsed + "ms");
        // 能执行到这里就说明主 JVM 没被插件的死循环拖死
        assertTrue(Thread.currentThread().isAlive());
    }

    @Test
    void systemExitOnlyKillsWorker() {
        PluginProcessExecutor.Result result = executor.run(
                classesDir, "demo.ExitTool", Map.of(), Map.of(), 20);

        assertFalse(result.ok());
        assertTrue(result.error().contains("退出码") || result.error().contains("未返回有效结果"),
                result.error());

        PluginProcessExecutor.Result after = executor.run(
                classesDir, "demo.EchoTool", Map.of("apiKey", SECRET), Map.of("echo", "ok"), 20);
        assertTrue(after.ok(), "worker 崩溃后应能继续启动新进程: " + after.error());
    }

    @Test
    void oversizedOutputIsRejected() {
        PluginProcessExecutor.Result result = executor.run(
                classesDir, "demo.HugeTool", Map.of(), Map.of(), 20);

        assertFalse(result.ok());
        assertTrue(result.error().contains("输出超过上限"), result.error());
    }

    @Test
    void missingWorkerClasspathFailsClosed() throws Exception {
        setField("workerClasspath", tempDir.resolve("no-such-classes").toString());

        PluginProcessExecutor.Result result = executor.run(
                classesDir, "demo.EchoTool", Map.of(), Map.of(), 20);

        assertFalse(result.ok());
        assertTrue(result.error().contains("退出码") || result.error().contains("未返回有效结果"),
                result.error());
    }

    private static Path compileAll() throws IOException {
        Path classes = tempDir.resolve("classes");
        Files.createDirectories(classes.resolve("demo"));
        String classpath = System.getProperty("java.class.path");

        JavaCompiler compiler = ToolProvider.getSystemJavaCompiler();
        assertNotNull(compiler, "测试需要 JDK（而非 JRE）");

        for (String[] plugin : new String[][]{
                {"EchoTool", ECHO_SOURCE},
                {"LoopTool", LOOP_SOURCE},
                {"ExitTool", EXIT_SOURCE},
                {"HugeTool", HUGE_SOURCE},
                {"UnicodeTool", UNICODE_SOURCE}}) {
            Path source = tempDir.resolve(plugin[0] + ".java");
            Files.writeString(source, plugin[1], StandardCharsets.UTF_8);
            int exit = compiler.run(null, null, null,
                    "-encoding", "UTF-8",
                    "-classpath", classpath,
                    "-d", classes.toString(),
                    source.toString());
            assertEquals(0, exit, "测试插件编译失败: " + plugin[0]);
        }
        return classes;
    }

    private void setField(String name, Object value) throws Exception {
        Field field = PluginProcessExecutor.class.getDeclaredField(name);
        field.setAccessible(true);
        field.set(executor, value);
    }
}
