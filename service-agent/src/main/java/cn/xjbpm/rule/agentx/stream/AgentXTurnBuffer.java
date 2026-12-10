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
package cn.xjbpm.rule.agentx.stream;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 单轮的内存 ring buffer：保存当前块的完整文本，供重连补齐与 checkpoint 落库。
 * <p>
 * 只在运行线程内读写，不做并发控制；checkpoint 采用「时间或字节阈值」的混合触发，
 * 避免每个 delta 都写库。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
public class AgentXTurnBuffer {

    private final long checkpointIntervalMs;
    private final int checkpointBytes;

    private final StringBuilder text = new StringBuilder();
    private final StringBuilder thinking = new StringBuilder();
    private final Map<String, StringBuilder> toolResults = new LinkedHashMap<>();
    private final Map<String, StringBuilder> toolArgs = new LinkedHashMap<>();

    private long lastCheckpointAt = System.currentTimeMillis();
    private int bytesSinceCheckpoint = 0;
    private int checkpointedLength = 0;

    public AgentXTurnBuffer(long checkpointIntervalMs, int checkpointBytes) {
        this.checkpointIntervalMs = checkpointIntervalMs;
        this.checkpointBytes = checkpointBytes;
    }

    public void appendText(String delta) {
        text.append(delta);
        markDelta(delta);
    }

    public void appendThinking(String delta) {
        thinking.append(delta);
    }

    public void appendToolResult(String toolCallId, String delta) {
        toolResults.computeIfAbsent(toolCallId, key -> new StringBuilder()).append(delta);
    }

    /** 工具入参在流式事件里以 JSON 片段到达，按 toolCallId 累积到结束再解析。 */
    public void appendToolArg(String toolCallId, String delta) {
        if (toolCallId == null || delta == null || delta.isEmpty()) {
            return;
        }
        toolArgs.computeIfAbsent(toolCallId, key -> new StringBuilder()).append(delta);
    }

    private void markDelta(String delta) {
        bytesSinceCheckpoint += delta == null ? 0 : delta.getBytes(java.nio.charset.StandardCharsets.UTF_8).length;
    }

    /** 是否满足落 checkpoint 的阈值；命中后重置计数。 */
    public boolean shouldCheckpoint() {
        long now = System.currentTimeMillis();
        boolean byTime = now - lastCheckpointAt >= checkpointIntervalMs;
        boolean byBytes = bytesSinceCheckpoint >= checkpointBytes;
        if (byTime || byBytes) {
            lastCheckpointAt = now;
            bytesSinceCheckpoint = 0;
            return true;
        }
        return false;
    }

    /** 完整正文（checkpoint 与结束时写消息都用它）。 */
    public String text() {
        return text.toString();
    }

    public String thinking() {
        return thinking.toString();
    }

    /** 自上次 checkpoint 以来是否新增了正文，避免重复落相同内容。 */
    public boolean hasUncheckpointedText() {
        return text.length() > checkpointedLength;
    }

    public void markCheckpointed() {
        checkpointedLength = text.length();
    }

    public String toolResult(String toolCallId) {
        StringBuilder builder = toolResults.get(toolCallId);
        return builder == null ? "" : builder.toString();
    }

    public String toolArgs(String toolCallId) {
        StringBuilder builder = toolArgs.get(toolCallId);
        return builder == null ? "" : builder.toString();
    }

    public void clearToolArgs(String toolCallId) {
        toolArgs.remove(toolCallId);
    }
}
