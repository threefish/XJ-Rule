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
package cn.xjbpm.rule.vo;

import lombok.Data;

import java.time.LocalDateTime;
import java.util.Map;

/**
 * 智能助手运行指标请求与汇总。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
public class AgentXMetricsVO {

    @Data
    public static class SummaryRequest {

        private Integer days;
    }

    @Data
    public static class Summary {

        private int days;

        private LocalDateTime since;

        private long totalTurns;

        private boolean truncated;

        private Map<String, Long> byStatus;

        private long terminalTurns;

        private double successRate;

        private long avgDurationMs;

        private long tokensIn;

        private long tokensOut;

        private long toolCalls;

        private long toolErrors;

        private long toolDenied;

        private double toolErrorRate;
    }
}
