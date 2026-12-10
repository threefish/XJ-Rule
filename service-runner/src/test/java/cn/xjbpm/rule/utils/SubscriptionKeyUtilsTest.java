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

import cn.xjbpm.rule.node.enums.TriggerMode;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 订阅标识与长连接判定：新类型漏一处，保存连接时就会报「仅支持长连接类型」。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
class SubscriptionKeyUtilsTest {

    @Test
    void weComAiBotIsALongConnection() {
        assertThat(SubscriptionKeyUtils.isLongConnection(TriggerMode.WECOM_AIBOT)).isTrue();
    }

    @Test
    void weComAiBotKeyIsAddressedByCredentialAlone() {
        // 机器人只有 BotID/Secret 一个订阅点，没有 topic 或队列名可拼
        assertThat(SubscriptionKeyUtils.build(TriggerMode.WECOM_AIBOT, 7L, "{}")).isEqualTo("wecom-aibot:7");
        assertThat(SubscriptionKeyUtils.build(TriggerMode.WECOM_AIBOT, null, null)).isEqualTo("wecom-aibot:");
    }

    @Test
    void weChatIsALongConnectionAddressedByCredentialAlone() {
        // 扫码登录后没有 topic/队列名可拼，一个凭据只对应一个连接
        assertThat(SubscriptionKeyUtils.isLongConnection(TriggerMode.WECHAT)).isTrue();
        assertThat(SubscriptionKeyUtils.build(TriggerMode.WECHAT, 7L, "{\"credentialId\":7}"))
                .isEqualTo("wechat:7");
    }

    @Test
    void anExistingConnectionKeepsItsHistoricalKey() {
        // 运行时按标识比对是否顶替旧客户端，公式一变会让存量连接重新注册一份
        assertThat(SubscriptionKeyUtils.build(TriggerMode.KAFKA, 3L, "{\"topic\":\"t\",\"groupId\":\"g\"}"))
                .isEqualTo("kafka:3:t:g");
        assertThat(SubscriptionKeyUtils.build(TriggerMode.RABBIT_MQ, 3L, "{\"queueName\":\"q\"}"))
                .isEqualTo("rabbitmq:3:q");
        assertThat(SubscriptionKeyUtils.build(TriggerMode.MQTT, 3L, "{\"topic\":\"t\"}")).isEqualTo("mqtt:3:t");
        assertThat(SubscriptionKeyUtils.build(TriggerMode.ROCKETMQ, 3L, "{\"topic\":\"t\",\"groupId\":\"g\"}"))
                .isEqualTo("rocketmq:3:t:g");
        assertThat(SubscriptionKeyUtils.build(TriggerMode.DINGTALK, 3L, "{}")).isEqualTo("dingtalk:3");
        assertThat(SubscriptionKeyUtils.build(TriggerMode.FEISHU, 3L, "{}")).isEqualTo("feishu:3");
    }

    @Test
    void missingSubscriptionParametersBecomeEmptySegments() {
        assertThat(SubscriptionKeyUtils.build(TriggerMode.KAFKA, 3L, null)).isEqualTo("kafka:3::");
        assertThat(SubscriptionKeyUtils.build(TriggerMode.KAFKA, 3L, "{\"topic\":\"t\"}")).isEqualTo("kafka:3:t:");
    }

    @Test
    void nonLongConnectionTypesHaveNoSubscriptionKey() {
        assertThat(SubscriptionKeyUtils.build(TriggerMode.SCHEDULED, 1L, "{}")).isNull();
        assertThat(SubscriptionKeyUtils.build(TriggerMode.MANUAL, 1L, "{}")).isNull();
        assertThat(SubscriptionKeyUtils.build(null, 1L, "{}")).isNull();
        assertThat(SubscriptionKeyUtils.isLongConnection(TriggerMode.SCHEDULED)).isFalse();
        assertThat(SubscriptionKeyUtils.isLongConnection(null)).isFalse();
    }
}
