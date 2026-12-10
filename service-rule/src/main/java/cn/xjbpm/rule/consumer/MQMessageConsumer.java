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

package cn.xjbpm.rule.consumer;

import cn.hutool.core.util.IdUtil;
import cn.xjbpm.rule.channel.ChannelInboundRouter;
import cn.xjbpm.rule.channel.ChannelMessageLogService;
import cn.xjbpm.rule.channel.dingtalk.DingTalkMediaResolver;
import cn.xjbpm.rule.channel.wechat.WeChatILinkApi;
import cn.xjbpm.rule.channel.wechat.WeChatILinkClient;
import cn.xjbpm.rule.channel.wechat.WeChatMediaUploader;
import cn.xjbpm.rule.channel.wecom.WeComAiBotClient;
import cn.xjbpm.rule.common.utils.JsonUtils;
import cn.xjbpm.rule.dispatcher.MessageDispatcher;
import cn.xjbpm.rule.engine.runtime.model.credentials.*;
import cn.xjbpm.rule.manager.ResourceCacheManager;
import cn.xjbpm.rule.manager.SharedConnectionManager;
import cn.xjbpm.rule.properties.WeChatProperties;
import cn.xjbpm.rule.properties.WeComAiBotProperties;
import cn.xjbpm.rule.repository.entity.ConnectionEntity;
import cn.xjbpm.rule.security.EgressPolicy;
import cn.xjbpm.rule.service.ConnectionStateService;
import com.dingtalk.open.app.api.OpenDingTalkClient;
import com.dingtalk.open.app.api.OpenDingTalkStreamClientBuilder;
import com.dingtalk.open.app.api.security.AuthClientCredential;
import com.google.common.util.concurrent.ThreadFactoryBuilder;
import com.lark.oapi.event.EventDispatcher;
import com.lark.oapi.service.im.ImService;
import com.lark.oapi.service.im.v1.model.EventMessage;
import com.lark.oapi.service.im.v1.model.EventSender;
import com.lark.oapi.service.im.v1.model.P2MessageReceiveV1;
import com.rabbitmq.client.Channel;
import com.rabbitmq.client.Connection;
import com.rabbitmq.client.ConnectionFactory;
import com.rabbitmq.client.DeliverCallback;
import lombok.AllArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.ConsumerRecords;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.apache.rocketmq.acl.common.AclClientRPCHook;
import org.apache.rocketmq.acl.common.SessionCredentials;
import org.apache.rocketmq.client.consumer.DefaultMQPushConsumer;
import org.apache.rocketmq.client.consumer.listener.ConsumeConcurrentlyStatus;
import org.apache.rocketmq.client.consumer.listener.MessageListenerConcurrently;
import org.apache.rocketmq.common.consumer.ConsumeFromWhere;
import org.apache.rocketmq.common.message.MessageExt;
import org.apache.rocketmq.remoting.protocol.heartbeat.MessageModel;
import org.eclipse.paho.client.mqttv3.*;
import org.eclipse.paho.client.mqttv3.persist.MemoryPersistence;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;

/**
 * 消息消费者
 * 一条连接记录建立一个真实消费者，消息到达后交由 MessageDispatcher 按路由分发
 *
 * @author 黄川 huchuc@vip.qq.com
 */
@Component
@Slf4j
@AllArgsConstructor
@SuppressWarnings("all")
public class MQMessageConsumer {

    private final SharedConnectionManager sharedConnectionManager;
    private final MessageDispatcher messageDispatcher;
    private final ChannelInboundRouter channelInboundRouter;
    private final ChannelMessageLogService channelMessageLogService;
    private final WeComAiBotProperties weComAiBotProperties;
    private final WeChatProperties weChatProperties;
    private final WeChatILinkApi weChatILinkApi;
    private final WeChatMediaUploader weChatMediaUploader;
    private final ConnectionStateService connectionStateService;
    private final EgressPolicy egressPolicy;
    private final DingTalkMediaResolver dingTalkMediaResolver;

    private final ExecutorService executorService = new ThreadPoolExecutor(
            10, 50, 60L, TimeUnit.SECONDS,
            new LinkedBlockingQueue<>(100),
            new ThreadFactoryBuilder().setNameFormat("mq-consumer-%d").build(),
            new ThreadPoolExecutor.AbortPolicy()
    );

    /**
     * 启动RabbitMQ消费者
     *
     * @param entity     连接配置
     * @param credential RabbitMQ凭据
     */
    public void startRabbitMQConsumer(ConnectionEntity entity, RabbitMQCredential credential) {
        Long connectionId = entity.getId();
        if (!sharedConnectionManager.createIfAbsent(connectionId, ResourceCacheManager.ResourceType.RABBITMQ)) {
            log.info("RabbitMQ连接已存在，跳过创建: connectionId={}", connectionId);
            return;
        }

        Map<String, Object> config = parseConfig(entity.getContent());
        String queueName = str(config, "queueName", null);
        if (queueName == null || queueName.isEmpty()) {
            log.error("RabbitMQ连接缺少队列配置: connectionId={}", connectionId);
            sharedConnectionManager.removeConnection(connectionId);
            return;
        }
        boolean autoAck = boolVal(config, "autoAck", false);
        int prefetchCount = intVal(config, "prefetchCount", 1);

        executorService.submit(() -> {
            Connection connection = null;
            Channel channel = null;
            try {
                ConnectionFactory factory = createRabbitMQConnectionFactory(credential);
                connection = factory.newConnection();
                channel = connection.createChannel();

                channel.basicQos(prefetchCount);
                channel.queueDeclare(queueName, true, false, false, null);

                String consumerTag = "rule-flow-consumer-" + connectionId + "-" + IdUtil.getSnowflakeNextIdStr();

                DeliverCallback deliverCallback = (tag, delivery) -> {
                    String message = new String(delivery.getBody(), StandardCharsets.UTF_8);
                    log.info("RabbitMQ收到消息: connectionId={}, queue={}, message={}", connectionId, queueName, message);
                    messageDispatcher.dispatch(connectionId, message);
                };

                channel.basicConsume(queueName, autoAck, consumerTag, deliverCallback,
                        tag -> log.info("RabbitMQ消费者被取消: connectionId={}, consumerTag={}", connectionId, tag));

                sharedConnectionManager.setRabbitMQConnection(connectionId, connection, channel, consumerTag);
                log.info("RabbitMQ消费者启动成功: connectionId={}, queue={}", connectionId, queueName);

            } catch (IOException | TimeoutException e) {
                log.error("RabbitMQ消费者启动失败: connectionId={}, error={}", connectionId, e.getMessage(), e);
                closeResource(channel, connection);
                sharedConnectionManager.removeConnection(connectionId);
            }
        });
    }

    /**
     * 启动Kafka消费者
     *
     * @param entity     连接配置
     * @param credential Kafka凭据
     */
    public void startKafkaConsumer(ConnectionEntity entity, KafkaCredential credential) {
        Long connectionId = entity.getId();
        if (!sharedConnectionManager.createIfAbsent(connectionId, ResourceCacheManager.ResourceType.KAFKA)) {
            log.info("Kafka连接已存在，跳过创建: connectionId={}", connectionId);
            return;
        }

        Map<String, Object> config = parseConfig(entity.getContent());
        String topic = str(config, "topic", null);
        String groupId = str(config, "groupId", null);
        if (topic == null || topic.isEmpty() || groupId == null || groupId.isEmpty()) {
            log.error("Kafka连接缺少topic或groupId配置: connectionId={}", connectionId);
            sharedConnectionManager.removeConnection(connectionId);
            return;
        }
        String offsetReset = str(config, "offsetReset", "EARLIEST");
        boolean autoCommit = boolVal(config, "autoCommit", true);
        long timeout = Long.parseLong(str(config, "timeout", "1"));
        int maxPollRecords = intVal(config, "maxPollRecords", 10);

        executorService.submit(() -> {
            KafkaConsumer<String, String> consumer = null;
            try {
                Properties props = createKafkaConsumerProperties(credential, groupId, offsetReset, autoCommit, maxPollRecords);
                consumer = new KafkaConsumer<>(props);
                consumer.subscribe(Collections.singletonList(topic));

                sharedConnectionManager.setKafkaConnection(connectionId, consumer);
                log.info("Kafka消费者启动成功: connectionId={}, topic={}, groupId={}", connectionId, topic, groupId);

                while (sharedConnectionManager.hasConnection(connectionId)) {
                    try {
                        ConsumerRecords<String, String> records = consumer.poll(Duration.ofSeconds(timeout));
                        for (ConsumerRecord<String, String> record : records) {
                            String message = record.value();
                            log.info("Kafka收到消息: connectionId={}, topic={}, partition={}, offset={}",
                                    connectionId, topic, record.partition(), record.offset());
                            messageDispatcher.dispatch(connectionId, message);
                        }
                    } catch (org.apache.kafka.common.errors.WakeupException e) {
                        log.info("Kafka消费者收到唤醒信号，准备退出: connectionId={}", connectionId);
                        break;
                    } catch (Exception e) {
                        log.error("Kafka消费异常: connectionId={}, error={}", connectionId, e.getMessage());
                    }
                }

            } catch (Exception e) {
                log.error("Kafka消费者启动失败: connectionId={}, error={}", connectionId, e.getMessage(), e);
                closeResource(consumer);
                sharedConnectionManager.removeConnection(connectionId);
            }
        });
    }

    /**
     * 启动MQTT消费者
     *
     * @param entity     连接配置
     * @param credential MQTT凭据
     */
    public void startMQTTConsumer(ConnectionEntity entity, MQTTCredential credential) {
        Long connectionId = entity.getId();
        if (!sharedConnectionManager.createIfAbsent(connectionId, ResourceCacheManager.ResourceType.MQTT)) {
            log.info("MQTT连接已存在，跳过创建: connectionId={}", connectionId);
            return;
        }

        Map<String, Object> config = parseConfig(entity.getContent());
        String topic = str(config, "topic", null);
        if (topic == null || topic.isEmpty()) {
            log.error("MQTT连接缺少topic配置: connectionId={}", connectionId);
            sharedConnectionManager.removeConnection(connectionId);
            return;
        }
        int qos = intVal(config, "qos", 1);
        boolean cleanSession = boolVal(config, "cleanSession", true);
        String clientId = str(config, "clientId", null);
        if (clientId == null || clientId.isEmpty()) {
            clientId = "rule-flow-mqtt-" + connectionId + "-" + IdUtil.getSnowflakeNextIdStr();
        }

        String finalClientId = clientId;
        executorService.submit(() -> {
            try {
                String protocol = credential.isSsl() ? "ssl" : "tcp";
                String brokerUrl = String.format("%s://%s:%d", protocol, credential.getHost(), credential.getPort());
                MqttClient mqttClient = new MqttClient(brokerUrl, finalClientId, new MemoryPersistence());

                MqttConnectOptions options = createMQTTConnectOptions(credential, cleanSession);
                mqttClient.connect(options);

                mqttClient.setCallback(new MqttCallback() {
                    @Override
                    public void connectionLost(Throwable cause) {
                        log.warn("MQTT连接丢失: connectionId={}, error={}", connectionId, cause.getMessage());
                        handleMQTTReconnect(connectionId, mqttClient, options);
                    }

                    @Override
                    public void messageArrived(String arrivedTopic, MqttMessage message) {
                        String payload = new String(message.getPayload(), StandardCharsets.UTF_8);
                        log.info("MQTT收到消息: connectionId={}, topic={}, message={}", connectionId, arrivedTopic, payload);
                        messageDispatcher.dispatch(connectionId, payload);
                    }

                    @Override
                    public void deliveryComplete(IMqttDeliveryToken token) {
                    }
                });

                mqttClient.subscribe(topic, qos);
                sharedConnectionManager.setMQTTConnection(connectionId, mqttClient);
                log.info("MQTT消费者启动成功: connectionId={}, topic={}, clientId={}", connectionId, topic, finalClientId);

            } catch (MqttException e) {
                log.error("MQTT消费者启动失败: connectionId={}, error={}", connectionId, e.getMessage(), e);
                sharedConnectionManager.removeConnection(connectionId);
            }
        });
    }

    /**
     * 启动钉钉消费者
     *
     * @param entity     连接配置
     * @param credential 钉钉凭据
     */
    public void startDingtalkConsumer(ConnectionEntity entity, DingtalkCredential credential) {
        Long connectionId = entity.getId();
        if (!sharedConnectionManager.createIfAbsent(connectionId, ResourceCacheManager.ResourceType.DINGTALK)) {
            log.info("钉钉连接已存在，跳过创建: connectionId={}", connectionId);
            return;
        }

        executorService.submit(() -> {
            try {
                DingtalkMsgCallbackConsumer callbackConsumer = new DingtalkMsgCallbackConsumer(
                        connectionId, channelInboundRouter, credential.getClientId(),
                        credential.getClientSecret(), dingTalkMediaResolver);
                OpenDingTalkClient client = OpenDingTalkStreamClientBuilder
                        .custom()
                        .credential(new AuthClientCredential(credential.getClientId(), credential.getClientSecret()))
                        .registerCallbackListener("/v1.0/im/bot/messages/get", callbackConsumer)
                        .build();
                client.start();
                sharedConnectionManager.setDingtalkConnection(connectionId, client);
                log.info("钉钉消费者启动成功: connectionId={}, clientId={}", connectionId, credential.getClientId());
            } catch (Exception e) {
                log.error("钉钉消费者启动失败: connectionId={}, error={}", connectionId, e.getMessage(), e);
                sharedConnectionManager.removeConnection(connectionId);
            }
        });
    }

    /**
     * 启动飞书消费者
     *
     * @param entity     连接配置
     * @param credential 飞书凭据
     */
    public void startFeishuConsumer(ConnectionEntity entity, FeishuCredential credential) {
        Long connectionId = entity.getId();
        if (!sharedConnectionManager.createIfAbsent(connectionId, ResourceCacheManager.ResourceType.FEISHU)) {
            log.info("飞书连接已存在，跳过创建: connectionId={}", connectionId);
            return;
        }

        executorService.submit(() -> {
            try {
                FeishuMsgCallbackConsumer feishuMsgCallbackConsumer = new FeishuMsgCallbackConsumer(connectionId, messageDispatcher);
                EventDispatcher eventDispatcher = EventDispatcher.newBuilder("", "")
                        .onP2MessageReceiveV1(new ImService.P2MessageReceiveV1Handler() {
                            @Override
                            public void handle(P2MessageReceiveV1 event) throws Exception {
                                EventSender sender = event.getEvent().getSender();
                                EventMessage message = event.getEvent().getMessage();
                                Map<String, Object> data = new HashMap<>();
                                data.put("sender", sender);
                                data.put("message", message);
                                feishuMsgCallbackConsumer.handleCallback(data);
                            }
                        })
                        .build();
                com.lark.oapi.ws.Client wsClient = new com.lark.oapi.ws.Client.Builder(credential.getAppId(), credential.getAppSecret())
                        .eventHandler(eventDispatcher).build();
                wsClient.start();
                sharedConnectionManager.setFeishuConnection(connectionId, wsClient);
                log.info("飞书消费者启动成功: connectionId={}, appId={}", connectionId, credential.getAppId());
            } catch (Exception e) {
                log.error("飞书消费者启动失败: connectionId={}, error={}", connectionId, e.getMessage(), e);
                sharedConnectionManager.removeConnection(connectionId);
            }
        });
    }

    /**
     * 启动RocketMQ消费者
     *
     * @param entity     连接配置
     * @param credential RocketMQ凭据
     */
    public void startRocketMQConsumer(ConnectionEntity entity, RocketMQCredential credential) {
        Long connectionId = entity.getId();
        if (!sharedConnectionManager.createIfAbsent(connectionId, ResourceCacheManager.ResourceType.ROCKETMQ)) {
            log.info("RocketMQ连接已存在，跳过创建: connectionId={}", connectionId);
            return;
        }

        Map<String, Object> config = parseConfig(entity.getContent());
        String topic = str(config, "topic", null);
        String groupId = str(config, "groupId", null);
        if (topic == null || topic.isEmpty() || groupId == null || groupId.isEmpty()) {
            log.error("RocketMQ连接缺少topic或groupId配置: connectionId={}", connectionId);
            sharedConnectionManager.removeConnection(connectionId);
            return;
        }
        String consumeMode = str(config, "consumeMode", "CLUSTERING");
        int consumeThread = intVal(config, "consumeThread", 20);

        executorService.submit(() -> {
            try {
                DefaultMQPushConsumer consumer = createRocketMQConsumer(credential, groupId, consumeMode, consumeThread);
                consumer.subscribe(topic, "*");
                consumer.registerMessageListener((MessageListenerConcurrently) (msgs, context) -> {
                    for (MessageExt msg : msgs) {
                        String message = new String(msg.getBody(), StandardCharsets.UTF_8);
                        log.info("RocketMQ收到消息: connectionId={}, topic={}, tags={}, keys={}",
                                connectionId, msg.getTopic(), msg.getTags(), msg.getKeys());
                        messageDispatcher.dispatch(connectionId, message);
                    }
                    return ConsumeConcurrentlyStatus.CONSUME_SUCCESS;
                });

                consumer.start();
                sharedConnectionManager.setRocketMQConnection(connectionId, consumer);
                log.info("RocketMQ消费者启动成功: connectionId={}, topic={}, groupId={}", connectionId, topic, groupId);

            } catch (Exception e) {
                log.error("RocketMQ消费者启动失败: connectionId={}, error={}", connectionId, e.getMessage(), e);
                sharedConnectionManager.removeConnection(connectionId);
            }
        });
    }

    /**
     * 启动企业微信智能机器人长连接消费者
     *
     * @param entity     连接配置
     * @param credential 企微机器人凭据（botId + secret）
     */
    public void startWecomAiBotConsumer(ConnectionEntity entity, WecomAiBotCredential credential) {
        Long connectionId = entity.getId();
        if (!sharedConnectionManager.createIfAbsent(connectionId, ResourceCacheManager.ResourceType.WECOM_AIBOT)) {
            log.info("企微机器人连接已存在，跳过创建: connectionId={}", connectionId);
            return;
        }

        executorService.submit(() -> {
            try {
                WeComAiBotMsgCallbackConsumer callbackConsumer =
                        new WeComAiBotMsgCallbackConsumer(connectionId, channelInboundRouter);
                WeComAiBotClient client = new WeComAiBotClient(connectionId, credential.getBotId(), credential.getSecret(),
                        weComAiBotProperties, egressPolicy, callbackConsumer::onFrame);
                client.start();
                sharedConnectionManager.setWecomAiBotConnection(connectionId, client);
                log.info("企微机器人消费者启动成功: connectionId={}, botId={}", connectionId, credential.getBotId());
            } catch (Exception e) {
                log.error("企微机器人消费者启动失败: connectionId={}, error={}", connectionId, e.getMessage(), e);
                sharedConnectionManager.removeConnection(connectionId);
            }
        });
    }

    /**
     * 启动个人微信长轮询消费者
     *
     * @param entity     连接配置
     * @param credential 微信机器人凭据（扫码获得）
     */
    public void startWeChatConsumer(ConnectionEntity entity, WeChatBotCredential credential) {
        Long connectionId = entity.getId();
        if (!sharedConnectionManager.createIfAbsent(connectionId, ResourceCacheManager.ResourceType.WECHAT)) {
            log.info("微信连接已存在，跳过创建: connectionId={}", connectionId);
            return;
        }

        executorService.submit(() -> {
            try {
                WeChatILinkClient client = new WeChatILinkClient(connectionId, credential, weChatProperties,
                        weChatILinkApi, weChatMediaUploader, channelInboundRouter, channelMessageLogService,
                        connectionStateService);
                client.start();
                // 启动失败（凭据缺失/出站拒绝）也放进槽位：管理端需要看到失败原因
                sharedConnectionManager.setWeChatConnection(connectionId, client);
                log.info("微信消费者已启动: connectionId={}, botId={}", connectionId, credential.getIlinkBotId());
            } catch (Exception e) {
                log.error("微信消费者启动失败: connectionId={}, error={}", connectionId, e.getMessage(), e);
                sharedConnectionManager.removeConnection(connectionId);
            }
        });
    }

    private Map<String, Object> parseConfig(String content) {
        if (content == null || content.isBlank()) {
            return Collections.emptyMap();
        }
        Map<String, Object> config = JsonUtils.json2Obj(content, Map.class);
        return config == null ? Collections.emptyMap() : config;
    }

    private String str(Map<String, Object> config, String key, String defaultValue) {
        Object value = config.get(key);
        return value == null ? defaultValue : String.valueOf(value);
    }

    private int intVal(Map<String, Object> config, String key, int defaultValue) {
        String value = str(config, key, null);
        return value == null || value.isBlank() ? defaultValue : Integer.parseInt(value.trim());
    }

    private boolean boolVal(Map<String, Object> config, String key, boolean defaultValue) {
        String value = str(config, key, null);
        return value == null || value.isBlank() ? defaultValue : Boolean.parseBoolean(value.trim());
    }

    /**
     * 创建RocketMQ消费者
     */
    private DefaultMQPushConsumer createRocketMQConsumer(RocketMQCredential credential, String groupId, String consumeMode, int consumeThread) throws Exception {
        DefaultMQPushConsumer consumer;
        if (org.apache.commons.lang3.StringUtils.isNotBlank(credential.getAccessKey()) && org.apache.commons.lang3.StringUtils.isNotBlank(credential.getSecretKey())) {
            SessionCredentials sessionCredentials = new SessionCredentials(credential.getAccessKey(), credential.getSecretKey());
            AclClientRPCHook aclClientRPCHook = new AclClientRPCHook(sessionCredentials);
            consumer = new DefaultMQPushConsumer(aclClientRPCHook);
            consumer.setConsumerGroup(groupId);
        } else {
            consumer = new DefaultMQPushConsumer(groupId);
        }
        consumer.setNamesrvAddr(credential.getNameServer());
        consumer.setConsumeFromWhere(ConsumeFromWhere.CONSUME_FROM_LAST_OFFSET);
        consumer.setConsumeThreadMin(consumeThread);
        consumer.setConsumeThreadMax(consumeThread);
        if (MessageModel.BROADCASTING.name().equalsIgnoreCase(consumeMode)) {
            consumer.setMessageModel(MessageModel.BROADCASTING);
        } else {
            consumer.setMessageModel(MessageModel.CLUSTERING);
        }
        return consumer;
    }

    /**
     * 处理MQTT重连
     */
    private void handleMQTTReconnect(Long connectionId, MqttClient mqttClient, MqttConnectOptions options) {
        int retryCount = 0;
        int maxRetries = 5;
        while (retryCount < maxRetries && sharedConnectionManager.hasConnection(connectionId)) {
            try {
                Thread.sleep(5000);
                if (!mqttClient.isConnected()) {
                    mqttClient.connect(options);
                    log.info("MQTT重连成功: connectionId={}", connectionId);
                    return;
                }
            } catch (Exception e) {
                retryCount++;
                log.warn("MQTT重连失败: connectionId={}, retry={}/{}, error={}", connectionId, retryCount, maxRetries, e.getMessage());
            }
        }
        if (retryCount >= maxRetries) {
            log.error("MQTT重连失败，已达到最大重试次数: connectionId={}", connectionId);
        }
    }

    /**
     * 创建RabbitMQ连接工厂
     */
    private ConnectionFactory createRabbitMQConnectionFactory(RabbitMQCredential credential) {
        ConnectionFactory factory = new ConnectionFactory();
        factory.setHost(credential.getHost());
        factory.setPort(credential.getPort());
        factory.setUsername(credential.getUsername());
        factory.setPassword(credential.getPassword());
        factory.setVirtualHost(credential.getVirtualHost());
        factory.setAutomaticRecoveryEnabled(true);
        factory.setNetworkRecoveryInterval(5000);
        return factory;
    }

    /**
     * 创建Kafka消费者配置
     */
    private Properties createKafkaConsumerProperties(KafkaCredential credential, String groupId, String offsetReset, boolean autoCommit, int maxPollRecords) {
        Properties props = new Properties();
        props.put(ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG, credential.getBootstrapServers());
        props.put(ConsumerConfig.GROUP_ID_CONFIG, groupId);
        props.put(ConsumerConfig.KEY_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class.getName());
        props.put(ConsumerConfig.VALUE_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class.getName());
        props.put(ConsumerConfig.ENABLE_AUTO_COMMIT_CONFIG, autoCommit);
        props.put(ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, offsetReset.toLowerCase());
        props.put(ConsumerConfig.MAX_POLL_RECORDS_CONFIG, maxPollRecords);

        String securityProtocol = credential.getSecurityProtocol();
        if (securityProtocol != null && !"PLAINTEXT".equals(securityProtocol)) {
            props.put("security.protocol", securityProtocol);
            if (credential.getSaslMechanism() != null) {
                props.put("sasl.mechanism", credential.getSaslMechanism());
            }
            if (credential.getUsername() != null && credential.getPassword() != null) {
                String jaasConfig = String.format("org.apache.kafka.common.security.plain.PlainLoginModule required username=\"%s\" password=\"%s\";", credential.getUsername(), credential.getPassword());
                props.put("sasl.jaas.config", jaasConfig);
            }
        }
        return props;
    }

    /**
     * 创建MQTT连接选项
     */
    private MqttConnectOptions createMQTTConnectOptions(MQTTCredential credential, boolean cleanSession) {
        MqttConnectOptions options = new MqttConnectOptions();
        options.setCleanSession(cleanSession);
        options.setAutomaticReconnect(true);
        options.setConnectionTimeout(30);
        options.setKeepAliveInterval(60);

        if (credential.getUsername() != null && !credential.getUsername().isEmpty()) {
            options.setUserName(credential.getUsername());
        }
        if (credential.getPassword() != null && !credential.getPassword().isEmpty()) {
            options.setPassword(credential.getPassword().toCharArray());
        }
        return options;
    }

    private void closeResource(AutoCloseable... resources) {
        for (AutoCloseable res : resources) {
            if (res != null) {
                try {
                    res.close();
                } catch (Exception ignored) {
                }
            }
        }
    }
}
