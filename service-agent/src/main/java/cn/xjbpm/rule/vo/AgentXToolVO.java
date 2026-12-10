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

import com.fasterxml.jackson.annotation.JsonInclude;
import lombok.Data;

import java.util.List;
import java.util.Map;

/**
 * 智能助手工具清单（选择性审批面板数据）。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
public class AgentXToolVO {

    @Data
    public static class Catalog {

        private List<Group> groups;

        private List<String> defaultApprovalTools;

        private Map<String, String> labels;
    }

    @Data
    public static class Group {

        private String group;

        private String label;

        private List<ToolItem> tools;
    }

    /** 普通工具不输出插件字段，保持原清单的键集合。 */
    @Data
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public static class ToolItem {

        private String name;

        private String label;

        private String description;

        private boolean readOnly;

        private boolean alwaysApproval;

        private String pluginKey;

        private String pluginName;
    }
}
