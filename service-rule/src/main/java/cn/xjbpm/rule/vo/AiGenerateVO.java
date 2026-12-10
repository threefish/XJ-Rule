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

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import lombok.Data;

import java.util.List;

/**
 * 页面内 AI 生成请求/结果契约。
 * <p>
 * 格式规范（spec）由前端目标描述符提供，服务端只做通用编排，新增页面无需改动后端。
 */
public class AiGenerateVO {

    @Data
    public static class Request {

        /** 生成目标标识，仅用于日志与用量归因 */
        @NotBlank
        private String targetId;

        /** 页面格式要求，作为可信格式说明注入 system prompt */
        @NotBlank
        private String spec;

        @NotBlank
        private String model;

        private Long providerId;

        /** 当前已应用的数据，作为不可信上下文注入 */
        private Object context;

        /** 对话历史，最后一条为本次用户指令 */
        @NotEmpty
        private List<Turn> messages;

        private Integer maxTokens;
    }

    @Data
    public static class Turn {
        @NotBlank
        private String role;
        private String content;
    }

    @Data
    public static class Result {
        /** 结构化结果，由前端目标描述符校验与落地 */
        private Object payload;
        private String note;
        /** 模型的自然语言说明，失败时保留已接收正文 */
        private String reply;
    }
}
