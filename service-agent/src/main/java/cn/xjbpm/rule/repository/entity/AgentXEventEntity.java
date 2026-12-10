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
package cn.xjbpm.rule.repository.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.Lob;
import jakarta.persistence.Table;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.LocalDateTime;

/**
 * 持久事件流。
 * <p>
 * 只落语义事件（轮次起止、工具调用/结果、审批、待办、产出等），逐字增量不落库；
 * 前端断线重连按 {@code seq > after} 重放，seq 由数据库自增保证单库单调。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
@Entity
@Table(name = "agentx_event", indexes = {
        @Index(name = "idx_agentx_event_session", columnList = "session_id,seq")
})
@Data
@NoArgsConstructor
public class AgentXEventEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "seq")
    private Long seq;

    @Column(name = "session_id", nullable = false, length = 36)
    private String sessionId;

    @Column(name = "turn_id", length = 36)
    private String turnId;

    @Column(name = "type", nullable = false, length = 64)
    private String type;

    @Lob
    @Column(name = "payload", columnDefinition = "LONGTEXT")
    private String payload;

    @Column(name = "create_time", nullable = false)
    private LocalDateTime createTime;
}
