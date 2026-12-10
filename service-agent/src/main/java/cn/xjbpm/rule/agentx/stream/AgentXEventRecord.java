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

import java.time.LocalDateTime;

/**
 * 一条待推送/已落库的事件。
 * <p>
 * {@code seq} 为 null 表示尚未落库的增量事件，前端不能用于重连游标。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
public record AgentXEventRecord(Long seq, String sessionId, String turnId, String type, String payloadJson,
                                LocalDateTime createTime) {

    public AgentXEventRecord withSeq(Long newSeq) {
        return new AgentXEventRecord(newSeq, sessionId, turnId, type, payloadJson, createTime);
    }
}
