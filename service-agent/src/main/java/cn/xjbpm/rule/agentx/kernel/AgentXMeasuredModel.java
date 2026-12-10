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
package cn.xjbpm.rule.agentx.kernel;

import io.agentscope.core.message.Msg;
import io.agentscope.core.model.ChatResponse;
import io.agentscope.core.model.GenerateOptions;
import io.agentscope.core.model.Model;
import io.agentscope.core.model.ToolSchema;
import lombok.extern.slf4j.Slf4j;
import reactor.core.publisher.Flux;

import java.util.List;
import java.util.function.Consumer;

/**
 * 模型调用前的上下文分项采样。
 * <p>
 * {@link Model#stream} 拿到的就是框架最终组装好的 messages 与 tools，是获取真实请求组成的
 * 唯一入口；这里只在发请求前算一次估算，不改变调用链路与返回流。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
@Slf4j
public class AgentXMeasuredModel implements Model {

    private final Model delegate;
    private final Consumer<AgentXContextBreakdown.Estimate> sink;

    public AgentXMeasuredModel(Model delegate, Consumer<AgentXContextBreakdown.Estimate> sink) {
        this.delegate = delegate;
        this.sink = sink;
    }

    @Override
    public Flux<ChatResponse> stream(List<Msg> messages, List<ToolSchema> tools, GenerateOptions options) {
        try {
            sink.accept(AgentXContextBreakdown.analyze(messages, tools));
        } catch (Exception e) {
            log.debug("AgentX 上下文分项估算失败，跳过本次采样: {}", e.getMessage());
        }
        return delegate.stream(messages, tools, options);
    }

    @Override
    public String getModelName() {
        return delegate.getModelName();
    }

    @Override
    public boolean supportsNativeStructuredOutput() {
        return delegate.supportsNativeStructuredOutput();
    }

    @Override
    public boolean supportsNativeStructuredOutputWithTools() {
        return delegate.supportsNativeStructuredOutputWithTools();
    }

    @Override
    public int getContextWindowSize() {
        return delegate.getContextWindowSize();
    }
}
