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

package cn.xjbpm.rule.plugin.template;

import cn.xjbpm.rule.plugin.api.PluginTool;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 最小可用工具：不依赖配置，用于验证插件上传、编译和参数传递。
 */
public class EchoTool implements PluginTool {

    @Override
    public Object execute(Map<String, Object> args) throws Exception {
        Object raw = args.get("message");
        if (raw == null || raw.toString().trim().isEmpty()) {
            throw new IllegalArgumentException("message 不能为空");
        }
        String message = raw.toString();
        boolean uppercase = Boolean.parseBoolean(String.valueOf(args.getOrDefault("uppercase", false)));

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("message", uppercase ? message.toUpperCase() : message);
        result.put("length", message.length());
        result.put("timestamp", Instant.now().toString());
        return result;
    }
}
