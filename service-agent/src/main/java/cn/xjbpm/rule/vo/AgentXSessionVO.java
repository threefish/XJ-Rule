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

import cn.xjbpm.rule.agentx.permission.AgentXPermissionPolicy;
import cn.xjbpm.rule.repository.entity.AgentXSessionEntity;
import lombok.Data;

import java.time.LocalDateTime;
import java.util.List;

/**
 * 智能助手会话视图与请求。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
public class AgentXSessionVO {

    @Data
    public static class SessionItem {

        private String sessionId;

        private String title;

        private String model;

        private Long providerId;

        /** 会话选择的主智能体；null=使用默认主智能体 */
        private Long mainAgentId;

        private String status;

        private boolean planMode;

        private String permissionMode;

        /** null=默认全部写工具，"[]"=仅 DDL（由 DDL 强制审批兜底） */
        private List<String> permissionTools;

        private LocalDateTime createTime;

        private LocalDateTime updateTime;

        public static SessionItem from(AgentXSessionEntity entity) {
            AgentXPermissionPolicy policy = AgentXPermissionPolicy.resolve(null,
                    entity.getPermissionMode(), entity.getPermissionToolsJson());
            SessionItem item = new SessionItem();
            item.setSessionId(entity.getSessionId());
            item.setTitle(entity.getTitle());
            item.setModel(entity.getModel());
            item.setProviderId(entity.getProviderId());
            item.setMainAgentId(entity.getMainAgentId());
            item.setStatus(entity.getStatus());
            item.setPlanMode(Boolean.TRUE.equals(entity.getPlanMode()));
            item.setPermissionMode(policy.mode().name());
            item.setPermissionTools(policy.approvalTools());
            item.setCreateTime(entity.getCreateTime());
            item.setUpdateTime(entity.getUpdateTime());
            return item;
        }
    }

    @Data
    public static class CreateRequest {

        private String title;

        private String model;

        private Long providerId;

        private Long mainAgentId;
    }

    @Data
    public static class MainAgentRequest {

        private String sessionId;

        private Long mainAgentId;
    }

    @Data
    public static class RenameRequest {

        private String sessionId;

        private String title;
    }

    @Data
    public static class SessionRequest {

        private String sessionId;
    }

    @Data
    public static class PlanModeRequest {

        private String sessionId;

        private boolean planMode;
    }

    @Data
    public static class PermissionRequest {

        private String sessionId;

        private String permissionMode;

        private List<String> permissionTools;
    }
}
