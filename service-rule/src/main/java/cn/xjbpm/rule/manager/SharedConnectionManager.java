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
import com.dingtalk.open.app.api.OpenDingTalkClient;
import com.lark.oapi.ws.Client;
import com.rabbitmq.client.Channel;
import com.rabbitmq.client.Connection;
import lombok.Data;
import lombok.extern.slf4j.Slf4j;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.rocketmq.client.consumer.DefaultMQPushConsumer;
import org.eclipse.paho.client.mqttv3.MqttClient;
import org.springframework.stereotype.Component;

import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 运行时连接管理器。
 * <p>
 * 一条 {@code rule_connection} 记录对应一个共享连接对象，key 为连接ID。
 * 消息路由由 {@link cn.xjbpm.rule.dispatcher.RouteSubscriptionManager} 单独维护，
 * 更换路由不需要重建连接。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
@Component
@Slf4j
public class SharedConnectionManager {

    /**
     * 连接ID -> 共享连接对象
     */
    private final Map<Long, SharedConnection> sharedConnections = new ConcurrentHashMap<>();

    /**
     * 注册连接占位对象。
     *
     * @return true 表示本次新建，调用方需要真正建立连接；false 表示已存在
     */
    public boolean createIfAbsent(Long connectionId, ResourceCacheManager.ResourceType type) {
        if (connectionId == null) {
            return false;
        }
        SharedConnection created = new SharedConnection();
        created.setConnectionId(connectionId);
        created.setConnectionKey("c" + connectionId);
        created.setType(type);
        created.setCreateTime(System.currentTimeMillis());
        SharedConnection existing = sharedConnections.putIfAbsent(connectionId, created);
        if (existing == null) {
            log.info("创建新的共享连接对象: connectionId={}, type={}", connectionId, type);
            return true;
        }
        return false;
    }

    public boolean hasConnection(Long connectionId) {
        return connectionId != null && sharedConnections.containsKey(connectionId);
    }

    /**
     * 资源槽位之外再问一次真实链路：长连接客户端可能仍在槽位里，但socket已经掉了。
     * 目前只有企微机器人会自己报告，其余类型维持槽位语义，避免动到 reconcile 的重连判断。
     *
     * @param connectionId 连接ID
     * @return 运行状态展示用，true 表示当前确实可用
     */
    public boolean isLive(Long connectionId) {
        SharedConnection sharedConnection = getSharedConnection(connectionId);
        if (sharedConnection == null) {
            return false;
        }
        if (ResourceCacheManager.ResourceType.WECOM_AIBOT == sharedConnection.getType()) {
            // 建连是异步的：槽位先占上、客户端还没放进来的这段时间同样不算已连接
            WeComAiBotClient wecomAiBotClient = sharedConnection.getWecomAiBotClient();
            return wecomAiBotClient != null && !wecomAiBotClient.isStopped();
        }
        if (ResourceCacheManager.ResourceType.WECHAT == sharedConnection.getType()) {
            WeChatILinkClient weChatClient = sharedConnection.getWeChatClient();
            return weChatClient != null && weChatClient.isRunning();
        }
        return true;
    }

    public SharedConnection getSharedConnection(Long connectionId) {
        return connectionId == null ? null : sharedConnections.get(connectionId);
    }

    /**
     * 企微机器人运行状态。槽位不存在或不是企微连接时返回 null，由调用方按业务语义兜底。
     *
     * @param connectionId 连接ID
     * @return 运行状态，可能为 null
     */
    public WeComAiBotStatus statusOf(Long connectionId) {
        SharedConnection sharedConnection = getSharedConnection(connectionId);
        if (sharedConnection == null
                || ResourceCacheManager.ResourceType.WECOM_AIBOT != sharedConnection.getType()) {
            return null;
        }
        WeComAiBotClient client = sharedConnection.getWecomAiBotClient();
        return client == null ? WeComAiBotStatus.notStarted() : client.status();
    }

    /**
     * 微信运行状态。槽位不存在或不是微信连接时返回 null。
     *
     * @param connectionId 连接ID
     * @return 运行状态，可能为 null
     */
    public WeChatBotStatus weChatBotStatus(Long connectionId) {
        SharedConnection sharedConnection = getSharedConnection(connectionId);
        if (sharedConnection == null
                || ResourceCacheManager.ResourceType.WECHAT != sharedConnection.getType()) {
            return null;
        }
        WeChatILinkClient client = sharedConnection.getWeChatClient();
        return client == null ? WeChatBotStatus.notStarted() : client.status();
    }

    public Set<Long> getAllConnectionIds() {
        return Set.copyOf(sharedConnections.keySet());
    }

    public int getConnectionCount() {
        return sharedConnections.size();
    }

    public void removeConnection(Long connectionId) {
        if (connectionId == null) {
            return;
        }
        sharedConnections.remove(connectionId);
        log.info("移除共享连接: connectionId={}", connectionId);
    }

    public void clear() {
        sharedConnections.clear();
        log.info("已清理所有共享连接");
    }

    public void setRabbitMQConnection(Long connectionId, Connection connection, Channel channel, String consumerTag) {
        SharedConnection sharedConnection = sharedConnections.get(connectionId);
        if (sharedConnection != null) {
            sharedConnection.setRabbitMQConnection(connection);
            sharedConnection.setRabbitMQChannel(channel);
            sharedConnection.setRabbitMQConsumerTag(consumerTag);
            sharedConnection.setConnection(connection);
            log.info("设置RabbitMQ连接: connectionId={}", connectionId);
        }
    }

    public void setKafkaConnection(Long connectionId, KafkaConsumer<String, String> consumer) {
        SharedConnection sharedConnection = sharedConnections.get(connectionId);
        if (sharedConnection != null) {
            sharedConnection.setKafkaConsumer(consumer);
            sharedConnection.setConnection(consumer);
            log.info("设置Kafka连接: connectionId={}", connectionId);
        }
    }

    public void setMQTTConnection(Long connectionId, MqttClient mqttClient) {
        SharedConnection sharedConnection = sharedConnections.get(connectionId);
        if (sharedConnection != null) {
            sharedConnection.setMqttClient(mqttClient);
            sharedConnection.setConnection(mqttClient);
            log.info("设置MQTT连接: connectionId={}", connectionId);
        }
    }

    public void setRocketMQConnection(Long connectionId, DefaultMQPushConsumer consumer) {
        SharedConnection sharedConnection = sharedConnections.get(connectionId);
        if (sharedConnection != null) {
            sharedConnection.setRocketMQConsumer(consumer);
            sharedConnection.setConnection(consumer);
            log.info("设置RocketMQ连接: connectionId={}", connectionId);
        }
    }

    public void setDingtalkConnection(Long connectionId, OpenDingTalkClient client) {
        SharedConnection sharedConnection = sharedConnections.get(connectionId);
        if (sharedConnection != null) {
            sharedConnection.setDingtalkClient(client);
            sharedConnection.setConnection(client);
            log.info("设置钉钉连接: connectionId={}", connectionId);
        }
    }

    public void setFeishuConnection(Long connectionId, Client wsClient) {
        SharedConnection sharedConnection = sharedConnections.get(connectionId);
        if (sharedConnection != null) {
            sharedConnection.setFeishuClient(wsClient);
            sharedConnection.setConnection(wsClient);
            log.info("设置飞书连接: connectionId={}", connectionId);
        }
    }

    public void setWecomAiBotConnection(Long connectionId, WeComAiBotClient client) {
        SharedConnection sharedConnection = sharedConnections.get(connectionId);
        if (sharedConnection != null) {
            sharedConnection.setWecomAiBotClient(client);
            sharedConnection.setConnection(client);
            log.info("设置企微机器人连接: connectionId={}", connectionId);
        }
    }

    public void setWeChatConnection(Long connectionId, WeChatILinkClient client) {
        SharedConnection sharedConnection = sharedConnections.get(connectionId);
        if (sharedConnection != null) {
            sharedConnection.setWeChatClient(client);
            sharedConnection.setConnection(client);
            log.info("设置微信连接: connectionId={}", connectionId);
        }
    }

    /**
     * 回复出口按连接ID取微信客户端；槽位类型不符时返回 null。
     */
    public WeChatILinkClient getWeChatClient(Long connectionId) {
        SharedConnection sharedConnection = getSharedConnection(connectionId);
        if (sharedConnection == null
                || ResourceCacheManager.ResourceType.WECHAT != sharedConnection.getType()) {
            return null;
        }
        return sharedConnection.getWeChatClient();
    }

    /**
     * 共享连接对象
     */
    @Data
    public static class SharedConnection {

        private Long connectionId;

        /**
         * 日志用连接标识
         */
        private String connectionKey;

        private ResourceCacheManager.ResourceType type;

        private Object connection;

        private long createTime;

        private Connection rabbitMQConnection;

        private Channel rabbitMQChannel;

        private String rabbitMQConsumerTag;

        private KafkaConsumer<String, String> kafkaConsumer;

        private MqttClient mqttClient;

        private OpenDingTalkClient dingtalkClient;

        private Client feishuClient;

        private DefaultMQPushConsumer rocketMQConsumer;

        private WeComAiBotClient wecomAiBotClient;

        private WeChatILinkClient weChatClient;
    }
}
