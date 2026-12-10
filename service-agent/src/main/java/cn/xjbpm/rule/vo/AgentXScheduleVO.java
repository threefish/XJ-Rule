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

import cn.xjbpm.rule.agentx.schedule.AgentXScheduleService;
import cn.xjbpm.rule.repository.entity.AgentXJobEntity;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 智能助手定时任务请求与面板视图。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
public class AgentXScheduleVO {

    @Data
    public static class SessionRequest {

        private String sessionId;
    }

    @Data
    public static class CancelRequest {

        private String jobId;

        private String reason;
    }

    /** 与 {@link AgentXScheduleService#scheduleViews} 同构的强类型视图。 */
    @Data
    public static class ListItem {

        private String jobId;

        private String turnId;

        private String kind;

        private String status;

        private String summary;

        private String reason;

        private LocalDateTime scheduleAt;

        private LocalDateTime nextCheckAt;

        private LocalDateTime deadlineAt;

        private String lastError;

        private String taskPrompt;

        private LocalDateTime createTime;

        public static ListItem from(AgentXJobEntity job) {
            ListItem view = new ListItem();
            view.setJobId(job.getJobId());
            view.setTurnId(job.getTurnId());
            view.setKind(job.getKind());
            view.setStatus(job.getStatus());
            view.setSummary(AgentXScheduleService.summaryOf(job));
            view.setReason(job.getReason());
            view.setScheduleAt(job.getScheduleAt());
            view.setNextCheckAt(job.getNextCheckAt());
            view.setDeadlineAt(job.getDeadlineAt());
            view.setLastError(job.getLastError());
            view.setTaskPrompt(job.getTaskPrompt());
            view.setCreateTime(job.getCreateTime());
            return view;
        }
    }

    /** 取消结果：原样保留任务负载，附加面向用户的结果说明。 */
    @Data
    public static class CancelResult {

        private String jobId;

        private String turnId;

        private String kind;

        private String status;

        private String summary;

        private String reason;

        private LocalDateTime scheduleAt;

        private LocalDateTime nextCheckAt;

        private LocalDateTime deadlineAt;

        private String lastError;

        private String message;

        public static CancelResult from(AgentXJobEntity job, String message) {
            CancelResult view = new CancelResult();
            view.setJobId(job.getJobId());
            view.setTurnId(job.getTurnId());
            view.setKind(job.getKind());
            view.setStatus(job.getStatus());
            view.setSummary(AgentXScheduleService.summaryOf(job));
            view.setReason(job.getReason());
            view.setScheduleAt(job.getScheduleAt());
            view.setNextCheckAt(job.getNextCheckAt());
            view.setDeadlineAt(job.getDeadlineAt());
            view.setLastError(job.getLastError());
            view.setMessage(message);
            return view;
        }
    }
}
