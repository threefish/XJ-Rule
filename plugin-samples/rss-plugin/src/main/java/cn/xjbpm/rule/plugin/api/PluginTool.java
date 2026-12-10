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
 * 插件工具接口 - 所有插件工具必须实现此接口。
 * <p>
 * 注意：此文件仅用于本地开发和测试，上传到规则引擎时会被移除，
 * 运行时使用宿主应用提供的同名接口。
 */
public interface PluginTool {

    /**
     * 宿主在执行前注入插件配置（来自 plugin.json 的 config 声明，值由管理员在插件管理页填写）。
     * <p>
     * 只在插件声明了 config 时才会被调用；未声明的插件可以完全不实现此方法。
     *
     * @param config 只读配置快照，只包含 schema 中声明的 key，默认值与已保存值已合并
     */
    default void configure(Map<String, Object> config) {
    }

    /**
     * 执行插件工具逻辑。
     *
     * @param args 调用参数（来自 LLM 或手动测试）
     * @return 任意返回对象（会被序列化为 JSON）
     * @throws Exception 执行异常
     */
    Object execute(Map<String, Object> args) throws Exception;
}
