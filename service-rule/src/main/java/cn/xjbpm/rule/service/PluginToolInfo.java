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
package cn.xjbpm.rule.service;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.List;
import java.util.Map;

/**
 * 插件工具信息 DTO
 *
 * @author 黄川 huchuc@vip.qq.com
 */
@Data
@NoArgsConstructor
@AllArgsConstructor
public class PluginToolInfo {
    /** 完整工具名 (plugin_{pluginKey}_{toolName}) */
    private String fullName;
    /** 插件标识 */
    private String pluginKey;
    /** 插件名称（用于工具清单按插件分组展示） */
    private String pluginName;
    /** 原始工具名 */
    private String toolName;
    /** 描述 */
    private String description;
    /** 参数定义 */
    private Map<String, Object> properties;
    /** 必填参数 */
    private List<String> required;
    /** 是否只读工具；缺省按写工具处理 */
    private boolean readOnly;
}
