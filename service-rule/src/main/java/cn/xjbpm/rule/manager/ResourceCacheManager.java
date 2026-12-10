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

package cn.xjbpm.rule.manager;

import cn.xjbpm.rule.channel.wechat.WeChatBotStatus;
import cn.xjbpm.rule.channel.wechat.WeChatILinkClient;
import cn.xjbpm.rule.channel.wecom.WeComAiBotClient;
import cn.xjbpm.rule.channel.wecom.WeComAiBotStatus;
import cn.xjbpm.rule.dispatcher.RouteSubscriptionManager;
import cn.xjbpm.rule.utils.ReflectUtil;
import com.dingtalk.open.app.api.OpenDingTalkClient;
import com.lark.oapi.okhttp.OkHttpClient;
import com.lark.oapi.ws.Client;
import com.rabbitmq.client.Channel;
import com.rabbitmq.client.Connection;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.rocketmq.client.consumer.DefaultMQPushConsumer;
import org.eclipse.paho.client.mqttv3.MqttClient;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.util.concurrent.ExecutorService;

/**
 * 负责管理所有缓存资源的连接、断开和刷新
 * 一条连接记录对应一个运行时消费者
 *
 * @author 黄川 huchuc@vip.qq.com
 */
@Component
@Slf4j
@RequiredArgsConstructor
public class ResourceCacheManager {

    private final SharedConnectionManager sharedConnectionManager;
    private final RouteSubscriptionManager routeSubscriptionManager;

    /**
     * 检查是否占着这个连接的资源槽位（不代表链路当前可用）
     *
     * @param connectionId 连接ID
     * @return 是否存在
     */
    public boolean hasConnection(Long connectionId) {
        return connectionId != null && sharedConnectionManager.hasConnection(connectionId);
    }

    /**
     * 运行状态展示用：槽位在且链路自己报告还活着才算已连接
     *
     * @param connectionId 连接ID
     * @return 是否确实可用
     */
    public boolean isLive(Long connectionId) {
        return connectionId != null && sharedConnectionManager.isLive(connectionId);
    }

    /**
     * 企微机器人运行状态，非企微连接或槽位不存在时返回 null。
     *
     * @param connectionId 连接ID
     * @return 运行状态
     */
    public WeComAiBotStatus wecomAiBotStatus(Long connectionId) {
        return connectionId == null ? null : sharedConnectionManager.statusOf(connectionId);
    }

    /**
     * 微信运行状态，非微信连接或槽位不存在时返回 null。
     *
     * @param connectionId 连接ID
     * @return 运行状态
     */
    public WeChatBotStatus weChatBotStatus(Long connectionId) {
        return connectionId == null ? null : sharedConnectionManager.weChatBotStatus(connectionId);
    }

    /**
     * 断开并移除指定连接
     *
     * @param connectionId 连接ID
     */
    public void disconnectConnection(Long connectionId) {
        if (connectionId == null) {
            return;
        }
        SharedConnectionManager.SharedConnection sharedConnection = sharedConnectionManager.getSharedConnection(connectionId);
        if (sharedConnection != null) {
            closeConnection(sharedConnection);
            sharedConnectionManager.removeConnection(connectionId);
        } else {
            log.debug("未找到需要断开的资源连接: connectionId={}", connectionId);
        }
        routeSubscriptionManager.remove(connectionId);
    }

    /**
     * 根据连接类型关闭连接
     *
     * @param wrapper 共享连接对象
     */
    private void closeConnection(SharedConnectionManager.SharedConnection wrapper) {
        try {
            switch (wrapper.getType()) {
                case RABBITMQ:
                    closeRabbitMQConnection(wrapper);
                    break;
                case KAFKA:
                    closeKafkaConnection(wrapper);
                    break;
                case MQTT:
                    closeMQTTConnection(wrapper);
                    break;
                case DINGTALK:
                    closeDingtalkConnection(wrapper);
                    break;
                case FEISHU:
                    closeFeishuConnection(wrapper);
                    break;
                case ROCKETMQ:
                    closeRocketMQConnection(wrapper);
                    break;
                case WECOM_AIBOT:
                    closeWecomAiBotConnection(wrapper);
                    break;
                case WECHAT:
                    closeWeChatConnection(wrapper);
                    break;
                default:
                    // 新增类型漏在这里登记时，map 条目会被移除但真实连接不会关闭，
                    // 下一次 reconcile 又建一个，同一个 connectionId 上就有两个客户端。
                    log.warn("连接类型未实现关闭逻辑，可能泄漏真实连接: connectionId={}, type={}",
                            wrapper.getConnectionId(), wrapper.getType());
            }
        } catch (Exception e) {
            log.error("关闭连接异常: {}", e.getMessage(), e);
        }
    }

    /**
     * 关闭RabbitMQ连接
     *
     * @param wrapper 共享连接对象
     */
    private void closeRabbitMQConnection(SharedConnectionManager.SharedConnection wrapper) throws IOException {
        Channel channel = wrapper.getRabbitMQChannel();
        Connection connection = wrapper.getRabbitMQConnection();

        if (channel != null && channel.isOpen()) {
            try {
                String consumerTag = wrapper.getRabbitMQConsumerTag();
                if (consumerTag != null) {
                    channel.basicCancel(consumerTag);
                    log.info("RabbitMQ消费者已取消: connectionKey={}, consumerTag={}", wrapper.getConnectionKey(), consumerTag);
                }
                channel.close();
            } catch (Exception e) {
                log.warn("关闭RabbitMQ通道异常: {}", e.getMessage());
            }
        }

        if (connection != null && connection.isOpen()) {
            try {
                connection.close();
                log.info("RabbitMQ连接已断开: connectionKey={}", wrapper.getConnectionKey());
            } catch (Exception e) {
                log.warn("关闭RabbitMQ连接异常: {}", e.getMessage());
            }
        }
    }

    /**
     * 关闭Kafka连接
     *
     * @param wrapper 共享连接对象
     */
    private void closeKafkaConnection(SharedConnectionManager.SharedConnection wrapper) {
        KafkaConsumer<String, String> consumer = wrapper.getKafkaConsumer();
        if (consumer != null) {
            try {
                consumer.wakeup();
                consumer.close();
                log.info("Kafka消费者已关闭: connectionKey={}", wrapper.getConnectionKey());
            } catch (Exception e) {
                log.warn("关闭Kafka消费者异常: {}", e.getMessage());
            }
        }
    }

    /**
     * 关闭MQTT连接
     *
     * @param wrapper 共享连接对象
     */
    private void closeMQTTConnection(SharedConnectionManager.SharedConnection wrapper) {
        MqttClient mqttClient = wrapper.getMqttClient();
        if (mqttClient != null) {
            try {
                if (mqttClient.isConnected()) {
                    mqttClient.disconnect();
                }
                mqttClient.close();
                log.info("MQTT客户端已断开: connectionKey={}", wrapper.getConnectionKey());
            } catch (Exception e) {
                log.warn("关闭MQTT客户端异常: {}", e.getMessage());
            }
        }
    }

    /**
     * 关闭钉钉连接
     *
     * @param wrapper 共享连接对象
     */
    private void closeDingtalkConnection(SharedConnectionManager.SharedConnection wrapper) {
        OpenDingTalkClient dingtalkClient = wrapper.getDingtalkClient();
        if (dingtalkClient != null) {
            try {
                dingtalkClient.stop();
                log.info("钉钉客户端已停止: connectionKey={}", wrapper.getConnectionKey());
            } catch (Exception e) {
                log.warn("关闭钉钉客户端异常: {}", e.getMessage());
            }
        }
    }

    /**
     * 关闭飞书连接
     *
     * @param wrapper 共享连接对象
     */
    private void closeFeishuConnection(SharedConnectionManager.SharedConnection wrapper) {
        Client feishuClient = wrapper.getFeishuClient();
        if (feishuClient != null) {
            try {
                log.info("开始停止飞书客户端实例: connectionKey={}", wrapper.getConnectionKey());
                ReflectUtil.reflectSetField(feishuClient, "autoReconnect", false);
                ExecutorService executor = (ExecutorService) ReflectUtil.reflectGetField(feishuClient, "executor");
                if (executor != null) {
                    executor.shutdownNow();
                    log.debug("已强制关闭 Client 线程池: connectionKey={}", wrapper.getConnectionKey());
                }
                ReflectUtil.reflectInvokeMethod(feishuClient, "disconnect");
                log.info("已通过反射执行 disconnect() 方法: connectionKey={}", wrapper.getConnectionKey());
                OkHttpClient httpClient = (OkHttpClient) ReflectUtil.reflectGetField(feishuClient, "httpClient");
                if (httpClient != null) {
                    httpClient.dispatcher().executorService().shutdown();
                    httpClient.connectionPool().evictAll();
                }
                log.info("飞书客户端实例已安全停止: connectionKey={}", wrapper.getConnectionKey());
            } catch (Exception e) {
                log.error("反射停止飞书客户端失败, connectionKey={}: {}", wrapper.getConnectionKey(), e.getMessage(), e);
            }
        }
    }

    /**
     * 关闭RocketMQ连接
     *
     * @param wrapper 共享连接对象
     */
    private void closeRocketMQConnection(SharedConnectionManager.SharedConnection wrapper) {
        DefaultMQPushConsumer consumer = wrapper.getRocketMQConsumer();
        if (consumer != null) {
            try {
                consumer.shutdown();
                log.info("RocketMQ消费者已关闭: connectionKey={}", wrapper.getConnectionKey());
            } catch (Exception e) {
                log.warn("关闭RocketMQ消费者异常: {}", e.getMessage());
            }
        }
    }

    /**
     * 关闭企业微信智能机器人长连接
     *
     * @param wrapper 共享连接对象
     */
    private void closeWecomAiBotConnection(SharedConnectionManager.SharedConnection wrapper) {
        WeComAiBotClient client = wrapper.getWecomAiBotClient();
        if (client != null) {
            try {
                client.stop();
                log.info("企微机器人长连接已断开: connectionKey={}", wrapper.getConnectionKey());
            } catch (Exception e) {
                log.warn("关闭企微机器人长连接异常: {}", e.getMessage());
            }
        }
    }

    /**
     * 关闭微信长轮询
     *
     * @param wrapper 共享连接对象
     */
    private void closeWeChatConnection(SharedConnectionManager.SharedConnection wrapper) {
        WeChatILinkClient client = wrapper.getWeChatClient();
        if (client != null) {
            try {
                client.stop();
                log.info("微信长轮询已停止: connectionKey={}", wrapper.getConnectionKey());
            } catch (Exception e) {
                log.warn("关闭微信长轮询异常: {}", e.getMessage());
            }
        }
    }

    /**
     * 断开所有资源连接
     */
    public void disconnectAll() {
        log.info("开始断开所有资源连接, 当前连接数: {}", sharedConnectionManager.getConnectionCount());
        sharedConnectionManager.getAllConnectionIds().forEach(this::disconnectConnection);
        sharedConnectionManager.clear();
        routeSubscriptionManager.clear();
        log.info("所有资源连接已断开");
    }

    /**
     * 资源类型枚举
     */
    public enum ResourceType {
        RABBITMQ,
        KAFKA,
        MQTT,
        DINGTALK,
        FEISHU,
        ROCKETMQ,
        WECOM_AIBOT,
        WECHAT,
    }
}
