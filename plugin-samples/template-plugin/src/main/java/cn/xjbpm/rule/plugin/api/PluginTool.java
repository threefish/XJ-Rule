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
package cn.xjbpm.rule.plugin.api;

import java.util.Map;

/**
 * 插件工具接口 — 所有插件工具必须实现此接口。
 * <p>
 * 实现类的类名（不含包名）将按以下规则映射到工具名：
 * 首字母小写 + 在大写字母前插入下划线。
 * 例如：{@code BaiduSearchTool} → {@code baidu_search_tool}
 * <p>
 * 如果工具定义 JSON 中的 name 与自动映射不一致，
 * 可在 plugin.json 的 tools 数组中显式声明映射关系。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
public interface PluginTool {

    /**
     * 接收插件配置（来自 plugin.json 的 config 声明与管理员填写的值）。
     * <p>
     * 宿主在每次执行前创建新实例并调用此方法，随后再调用 {@link #execute(Map)}。
     * 默认空实现，无配置的插件无需重写。
     *
     * @param config 只读配置快照，key 与 plugin.json 的 config.properties 对应；可能为空 Map
     */
    default void configure(Map<String, Object> config) {
    }

    /**
     * 执行工具逻辑
     *
     * @param args 参数 Map，key 与工具定义 JSON 中的 properties 对应
     * @return 任意可序列化为 JSON 的对象 (Map, List, String, 自定义 POJO 等)
     * @throws Exception 执行过程中的任何异常
     */
    Object execute(Map<String, Object> args) throws Exception;
}
