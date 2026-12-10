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

import cn.xjbpm.rule.node.enums.TriggerMode;
import cn.xjbpm.rule.node.enums.TriggerStatus;
import cn.xjbpm.rule.repository.entity.ConnectionEntity;
import cn.xjbpm.rule.constant.TimeFormats;
import com.fasterxml.jackson.annotation.JsonFormat;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 连接视图对象
 *
 * @author 黄川 huchuc@vip.qq.com
 */
@Data
public class ConnectionVO {

    @JsonFormat(shape = JsonFormat.Shape.STRING)
    private Long id;

    @NotBlank
    private String name;

    @NotNull
    private TriggerMode type;

    @NotNull
    private Long credentialId;

    /**
     * 凭据名称（展示用）
     */
    private String credentialName;

    /**
     * 订阅唯一标识（只读，由类型 + 凭据 + 订阅参数计算）
     */
    private String subscriptionKey;

    /**
     * 订阅参数（JSON字符串）
     */
    @NotBlank
    private String content;

    private TriggerStatus status = TriggerStatus.ENABLED;

    /**
     * 运行时是否已建立连接
     */
    private boolean connected;

    /**
     * 运行状态原因（企微机器人通道给出可诊断原因，其他通道为空）
     */
    private String reason;

    /**
     * 运行状态详情：最近一次错误或重连倒计时，可空
     */
    private String detail;

    /**
     * 该连接下的路由数量
     */
    private long routeCount;

    @JsonFormat(pattern = TimeFormats.DATE_TIME_PATTERN, timezone = TimeFormats.ZONE_GMT8)
    private LocalDateTime createTime;

    @JsonFormat(pattern = TimeFormats.DATE_TIME_PATTERN, timezone = TimeFormats.ZONE_GMT8)
    private LocalDateTime updateTime;

    public static ConnectionVO create(ConnectionEntity entity) {
        if (entity == null) {
            return null;
        }
        ConnectionVO vo = new ConnectionVO();
        vo.setId(entity.getId());
        vo.setName(entity.getName());
        vo.setType(entity.getType());
        vo.setCredentialId(entity.getCredentialId());
        vo.setSubscriptionKey(entity.getSubscriptionKey());
        vo.setContent(entity.getContent());
        vo.setStatus(entity.getStatus());
        vo.setCreateTime(entity.getCreateTime());
        vo.setUpdateTime(entity.getUpdateTime());
        return vo;
    }

    @Data
    public static class PageQuery {
        private String name;
        private TriggerMode type;
        private TriggerStatus status;
    }

    @Data
    public static class Option {
        private Long id;
        private String name;
        private TriggerMode type;
        private TriggerStatus status;

        public static Option of(ConnectionEntity entity) {
            Option option = new Option();
            option.setId(entity.getId());
            option.setName(entity.getName());
            option.setType(entity.getType());
            option.setStatus(entity.getStatus());
            return option;
        }
    }
}
