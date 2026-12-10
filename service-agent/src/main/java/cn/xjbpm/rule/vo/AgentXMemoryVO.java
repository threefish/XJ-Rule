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

/**
 * 智能助手记忆请求。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
public class AgentXMemoryVO {

    @Data
    public static class ListRequest {

        private String scope;

        private String keyword;

        private int limit = 50;
    }

    @Data
    public static class SaveRequest {

        private String scope;

        private String key;

        private String content;

        private String category;

        private String importance;
    }

    @Data
    public static class DeleteRequest {

        private Long id;
    }
}
