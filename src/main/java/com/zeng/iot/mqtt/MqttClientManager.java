package com.zeng.iot.mqtt;

import com.zeng.iot.config.MqttProperties;
import jakarta.annotation.PreDestroy;
import org.eclipse.paho.client.mqttv3.IMqttDeliveryToken;
import org.eclipse.paho.client.mqttv3.MqttAsyncClient;
import org.eclipse.paho.client.mqttv3.MqttCallbackExtended;
import org.eclipse.paho.client.mqttv3.MqttConnectOptions;
import org.eclipse.paho.client.mqttv3.MqttMessage;
import org.eclipse.paho.client.mqttv3.persist.MemoryPersistence;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.event.EventListener;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;

/**
 * MQTT 客户端：只负责连接、订阅、发布，把收到的消息转成 Spring 事件。
 *
 * EMQX 开了认证之后，平台自己也是一个普通账号（mqtt.username），
 * 所以连接失败不能只打一行日志了事——加了个定时兜底，配置对上了能自动连回来。
 */
@Component
public class MqttClientManager {

    private static final Logger log = LoggerFactory.getLogger(MqttClientManager.class);

    private final MqttProperties props;
    private final ApplicationEventPublisher events;
    private MqttAsyncClient client;

    public MqttClientManager(MqttProperties props, ApplicationEventPublisher events) {
        this.props = props;
        this.events = events;
    }

    @EventListener(ApplicationReadyEvent.class)
    public void start() {
        if (client != null) {
            return;
        }
        try {
            client = new MqttAsyncClient(props.getBrokerUrl(), props.getClientId(), new MemoryPersistence());
            client.setCallback(new MqttCallbackExtended() {
                @Override
                public void connectComplete(boolean reconnect, String serverURI) {
                    log.info("MQTT 已连接 {} (重连={})", serverURI, reconnect);
                    subscribe(props.getStateTopic());
                    subscribe(props.getStatusTopic());
                }

                @Override
                public void messageArrived(String topic, MqttMessage message) {
                    String payload = new String(message.getPayload(), StandardCharsets.UTF_8);
                    log.info("收到 {} -> {}", topic, payload);
                    events.publishEvent(new DeviceMessageEvent(topic, payload));
                }

                @Override
                public void deliveryComplete(IMqttDeliveryToken token) {
                    // QoS1 消息投递完成，暂不处理
                }

                @Override
                public void connectionLost(Throwable cause) {
                    log.warn("MQTT 连接断开: {}", cause == null ? "未知原因" : cause.getMessage());
                }
            });
            connectNow();
        } catch (Exception e) {
            log.error("MQTT 客户端初始化失败: {}", e.getMessage());
        }
    }

    /**
     * 启动顺序不对（先起平台后起 EMQX）、或 EMQX 改了认证配置时，
     * Paho 的自动重连只在"连上过"之后生效，所以这里补一个兜底。
     */
    @Scheduled(fixedDelay = 15_000)
    public void ensureConnected() {
        if (client == null) {
            start();
            return;
        }
        if (!client.isConnected()) {
            connectNow();
        }
    }

    private void connectNow() {
        MqttConnectOptions options = new MqttConnectOptions();
        options.setAutomaticReconnect(true);
        options.setCleanSession(true);
        options.setConnectionTimeout(10);
        options.setKeepAliveInterval(30);
        if (props.getUsername() != null && !props.getUsername().isBlank()) {
            options.setUserName(props.getUsername());
            options.setPassword(props.getPassword().toCharArray());
        }
        try {
            client.connect(options).waitForCompletion(10_000);
        } catch (Exception e) {
            // EMQX 认证未放行时这里会失败，等下一轮再试，不打堆栈刷屏
            log.warn("MQTT 连接失败: {}（账号 {}），15 秒后重试",
                    e.getMessage(), props.getUsername());
        }
    }

    private void subscribe(String topic) {
        try {
            client.subscribe(topic, 1);
            log.info("已订阅 {}", topic);
        } catch (Exception e) {
            log.error("订阅 {} 失败: {}", topic, e.getMessage());
        }
    }

    /**
     * 向设备下发指令，返回是否成功投递到 broker。
     */
    public boolean publish(String topic, String payload) {
        try {
            if (client == null || !client.isConnected()) {
                log.warn("MQTT 未连接，指令丢弃: {}", topic);
                return false;
            }
            MqttMessage message = new MqttMessage(payload.getBytes(StandardCharsets.UTF_8));
            message.setQos(1);
            client.publish(topic, message);
            log.info("下发 {} -> {}", topic, payload);
            return true;
        } catch (Exception e) {
            log.error("下发 {} 失败: {}", topic, e.getMessage());
            return false;
        }
    }

    @PreDestroy
    public void stop() {
        try {
            if (client != null && client.isConnected()) {
                client.disconnect();
            }
        } catch (Exception ignored) {
            // 关闭阶段忽略异常
        }
    }
}
