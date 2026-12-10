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

package cn.xjbpm.rule.utils;

import cn.xjbpm.rule.common.utils.JsonUtils;
import cn.xjbpm.rule.node.enums.TriggerMode;

import java.util.Map;

/**
 * 连接订阅唯一标识工具。
 * <p>
 * 保持与历史运行时公式一致，迁移与新建共用同一实现。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
public final class SubscriptionKeyUtils {

    private SubscriptionKeyUtils() {
    }

    /**
     * 计算订阅唯一标识
     *
     * @param type         连接类型
     * @param credentialId 凭据ID
     * @param content      订阅参数JSON
     * @return 订阅标识，非长连接类型返回 null
     */
    public static String build(TriggerMode type, Long credentialId, String content) {
        if (type == null) {
            return null;
        }
        Map<String, Object> config = parse(content);
        String cred = credentialId == null ? "" : String.valueOf(credentialId);
        switch (type) {
            case RABBIT_MQ:
                return String.format("rabbitmq:%s:%s", cred, value(config, "queueName"));
            case KAFKA:
                return String.format("kafka:%s:%s:%s", cred, value(config, "topic"), value(config, "groupId"));
            case MQTT:
                return String.format("mqtt:%s:%s", cred, value(config, "topic"));
            case ROCKETMQ:
                return String.format("rocketmq:%s:%s:%s", cred, value(config, "topic"), value(config, "groupId"));
            case DINGTALK:
                return String.format("dingtalk:%s", cred);
            case FEISHU:
                return String.format("feishu:%s", cred);
            case WECOM_AIBOT:
                return String.format("wecom-aibot:%s", cred);
            case WECHAT:
                return String.format("wechat:%s", cred);
            default:
                return null;
        }
    }

    /**
     * 判断是否为长连接类型
     */
    public static boolean isLongConnection(TriggerMode type) {
        if (type == null) {
            return false;
        }
        switch (type) {
            case KAFKA:
            case RABBIT_MQ:
            case MQTT:
            case ROCKETMQ:
            case DINGTALK:
            case FEISHU:
            case WECOM_AIBOT:
            case WECHAT:
                return true;
            default:
                return false;
        }
    }

    private static Map<String, Object> parse(String content) {
        if (content == null || content.isBlank()) {
            return Map.of();
        }
        Map<String, Object> map = JsonUtils.json2Obj(content, Map.class);
        return map == null ? Map.of() : map;
    }

    private static String value(Map<String, Object> config, String key) {
        Object value = config.get(key);
        return value == null ? "" : String.valueOf(value);
    }
}
