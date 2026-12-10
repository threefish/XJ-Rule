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

import java.util.List;

/**
 * 智能助手上下文选择器目录。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
public class AgentXCatalogVO {

    @Data
    public static class Catalog {

        private boolean admin;

        private List<SkillItem> skills;

        private List<SiteItem> sites;

        private List<PluginItem> plugins;

        private List<McpItem> mcpServers;
    }

    @Data
    public static class SkillItem {

        private String name;

        private String displayName;

        private String description;

        private String scope;

        private Boolean builtin;
    }

    @Data
    public static class SiteItem {

        private String siteKey;

        private String name;
    }

    @Data
    public static class PluginItem {

        private String pluginKey;

        private String name;

        private String description;

        private Boolean enabled;
    }

    @Data
    public static class McpItem {

        private String serverKey;

        private String name;

        private Boolean enabled;

        private Integer toolCount;
    }
}
